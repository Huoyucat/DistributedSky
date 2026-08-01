import fs from 'node:fs';
import path from 'node:path';
import { LogTail, parseCentralEventLine, parseWorkerFrameLine, parseWorkerLine, parseLogTimestamp } from './log-tail.mjs';
import { RingBuffer, ratePerSecond, cpuPercent, rssBytes, parseProcStat, accumulateFrames, average } from './metrics.mjs';
import { WORKER_IDS, SHARD_OF, WORKER_OF } from './security.mjs';

export const NO_DATA = '暂无数据';

// Parse central-state.json into a flat shard table keyed by shardId.
export function parseCentralState(text) {
  if (typeof text !== 'string' || text.length === 0) return null;
  let o;
  try { o = JSON.parse(text); } catch { return null; }
  if (!o || typeof o !== 'object') return null;
  if (!Array.isArray(o.shards)) return null;
  const shards = {};
    for (const s of o.shards) {
      if (!s || !s.shard) continue;
      const def = s.shard;
      shards[def.shardId] = {
        shardId: def.shardId,
        workerId: def.workerId,
        state: s.state || 'UNKNOWN',
        stateRevision: Number(s.stateRevision) || 0,
        committedTick: Number(s.committedTick) || 0,
        fenceEpoch: Number(s.fenceEpoch) || 0,
        headFrameHash: s.headFrameHash || '',
        currentSnapshotId: s.currentSnapshotId || null,
        snapshotGeneration: Number(s.snapshotGeneration) || 0,
        framesSinceSnapshot: Number(s.framesSinceSnapshot) || 0,
        deltaBytesSinceSnapshot: Number(s.deltaBytesSinceSnapshot) || 0,
        lastError: s.lastError || null,
        updatedAt: s.updatedAt || null,
      };
    }
  return {
    protocolVersion: Number(o.protocolVersion) || 0,
    worldId: o.worldId || NO_DATA,
    registryRevision: Number(o.registryRevision) || 0,
    shards,
    updatedAt: o.updatedAt || null,
  };
}

// Pick the durable HEAD with the greatest snapshotGeneration. Ties broken by
// stateRevision then committedTick. Returns null if list is empty.
export function findDurableHead(heads) {
  if (!Array.isArray(heads) || heads.length === 0) return null;
  let best = null;
  for (const h of heads) {
    if (!h) continue;
    if (!best) { best = h; continue; }
    if ((h.snapshotGeneration || 0) > (best.snapshotGeneration || 0)) { best = h; continue; }
    if ((h.snapshotGeneration || 0) === (best.snapshotGeneration || 0)) {
      if ((h.stateRevision || 0) > (best.stateRevision || 0)) { best = h; continue; }
      if ((h.stateRevision || 0) === (best.stateRevision || 0) && (h.committedTick || 0) > (best.committedTick || 0)) {
        best = h;
      }
    }
  }
  return best;
}

export function parseHeadJson(text) {
  if (typeof text !== 'string' || text.length === 0) return null;
  let o;
  try { o = JSON.parse(text); } catch { return null; }
  if (!o || typeof o !== 'object') return null;
  // HEAD.json authoritative fields are durableRevision/durableTick/baseSnapshotId.
  // Fall back to the snapshot-HEAD naming for legacy journals.
  const durableRevision = Number(o.durableRevision ?? o.stateRevision) || 0;
  const durableTick = Number(o.durableTick ?? o.committedTick) || 0;
  return {
    snapshotId: o.baseSnapshotId || o.snapshotId || null,
    snapshotGeneration: Number(o.snapshotGeneration) || 0,
    stateRevision: durableRevision,
    committedTick: durableTick,
    headFrameHash: o.lastBatchHash || o.headFrameHash || '',
    journalBytes: Number(o.journalBytes) || 0,
    batchCount: Number(o.batchCount) || 0,
    updatedAt: o.updatedAt || null,
  };
}

const DEFAULT_PORTS = { game: 25540, mtls: 25541 };

export class StateWatch {
  constructor(opts) {
    if (!opts || !opts.runLiveDir) throw new TypeError('runLiveDir required');
    this.runLiveDir = opts.runLiveDir;
    this.pidsDir = path.join(opts.runLiveDir, 'pids');
    this.logsDir = path.join(opts.runLiveDir, 'logs');
    this.centralStatePath = opts.centralStatePath ||
      path.join(opts.runLiveDir, 'central', 'world', 'data', 'distributed-sky', 'central-state.json');
    this.shardsDir = opts.shardsDir ||
      path.join(opts.runLiveDir, 'central', 'world', 'data', 'distributed-sky', 'shards');
    this.ports = Object.assign({}, DEFAULT_PORTS, opts.ports || {});
    this.clockTicksPerSec = opts.clockTicksPerSec || 100;
    this.pagesize = opts.pagesize || 4096;
    this.historyCapacity = opts.historyCapacity || 60;
    this.leaseTtlSeconds = opts.leaseTtlSeconds || 30;

    this.centralState = null;
    this.centralStateMtime = 0;
    this.durableHeads = {}; // shardId -> head obj
    this.durableMtimes = {}; // shardId -> mtime of journal HEAD

    this.prevProc = {}; // pid -> { stat, statm, time }
    this.proc = {};     // name -> { pid, online, cpu, rss, uptime }

    this.prevShard = {}; // shardId -> { committedTick, time }
    this.history = {};   // workerId -> { tps, cpu, rss, frames, payload } RingBuffers
    for (const w of WORKER_IDS) {
      this.history[w] = {
        tps: new RingBuffer(this.historyCapacity),
        cpu: new RingBuffer(this.historyCapacity),
        rss: new RingBuffer(this.historyCapacity),
        frames: new RingBuffer(this.historyCapacity),
      };
    }

    this.playerByShard = {}; // shardId -> playerName | null
    this.leaseGrantAt = {}; // shardId -> ISO ms timestamp of last lease grant/renew
    this.events = [];        // most-recent-first timeline
    this.maxEvents = opts.maxEvents || 200;
    this.pendingFrames = {}; // workerId -> { frames, payloadBytes } accumulated since last rate tick

    this.workerLogs = {};
    this.centralLog = null;
    this.interval = null;
    this.lastTickAt = 0;
    this.alertCount = 0;
  }

  start() {
    if (this.interval) return;
    for (const w of WORKER_IDS) {
      const f = path.join(this.logsDir, `${w}.log`);
      // Use the combined parser so we surface BOTH frame ticks and the
      // VirtualPlayer login line — the only reliable player→shard signal,
      // since central-state.json never persists player ownership and the
      // "已进入空岛" chat line is never written to central.log.
      const tail = new LogTail(f, parseWorkerLine);
      tail.onError = () => {};
      tail.start();
      this.workerLogs[w] = tail;
    }
    const cf = path.join(this.logsDir, 'central.log');
    const ct = new LogTail(cf, parseCentralEventLine);
    ct.onError = () => {};
    ct.start();
    this.centralLog = ct;
    this._tick();
    this.interval = setInterval(() => this._tick(), 1000);
    if (this.interval.unref) this.interval.unref();
  }

  stop() {
    if (this.interval) { clearInterval(this.interval); this.interval = null; }
    for (const w of Object.keys(this.workerLogs)) this.workerLogs[w].stop();
    this.workerLogs = {};
    if (this.centralLog) { this.centralLog.stop(); this.centralLog = null; }
  }

  _pushEvent(ev) {
    if (!ev || !ev.kind) return;
    ev = Object.assign({ at: new Date().toISOString() }, ev);
    this.events.unshift(ev);
    if (this.events.length > this.maxEvents) this.events.length = this.maxEvents;
    if (ev.kind === 'alert' && ev.severity === 'error') this.alertCount++;
    if (ev.kind === 'player_visit' && ev.shardId && !this.playerByShard[ev.shardId]) {
      // we don't know player name from this line; leave for join to fill
    }
    if (ev.kind === 'player_join' && ev.player) {
      // assign to the most-recently-visited shard that has no player yet
      const target = this._assignPlayerToShard(ev.player);
      if (target) this.playerByShard[target] = ev.player;
    }
    if (ev.kind === 'player_release' && ev.shardId) {
      if (this.playerByShard[ev.shardId] !== undefined) delete this.playerByShard[ev.shardId];
    }
    if (ev.kind === 'player_disconnect' && ev.player) {
      for (const k of Object.keys(this.playerByShard)) {
        if (this.playerByShard[k] === ev.player) delete this.playerByShard[k];
      }
    }
    if (ev.kind === 'lease_grant' && ev.shardId && ev.at) {
      this.leaseGrantAt[ev.shardId] = ev.at;
    }
    if (ev.kind === 'lease_expire' && ev.shardId) {
      delete this.leaseGrantAt[ev.shardId];
    }
  }

  _assignPlayerToShard(player) {
    // Prefer the shard with the most-recent visit event that lacks a player.
    for (const e of this.events) {
      if (e.kind === 'player_visit' && e.shardId &&
          this.playerByShard[e.shardId] === undefined) return e.shardId;
    }
    return null;
  }

  _tick() {
    const now = Date.now();
    const dt = now - (this.lastTickAt || now);
    this.lastTickAt = now;
    this._pollCentralState();
    this._pollDurableHeads();
    this._pollProc('central', 'central');
    for (const w of WORKER_IDS) this._pollProc(w, w);
    this._drainLogs();
    this._computeRates(now, dt);
  }

  _pollCentralState() {
    let st;
    try { st = fs.statSync(this.centralStatePath); } catch { this.centralState = null; return; }
    if (st.mtimeMs === this.centralStateMtime) return;
    this.centralStateMtime = st.mtimeMs;
    try {
      this.centralState = parseCentralState(fs.readFileSync(this.centralStatePath, 'utf8'));
    } catch {
      this.centralState = null;
    }
  }

  _pollDurableHeads() {
    const shards = this.centralState ? Object.keys(this.centralState.shards) : [];
    for (const shardId of shards) {
      const dir = path.join(this.shardsDir, shardId, 'delta-journal');
      let entries;
      try { entries = fs.readdirSync(dir, { withFileTypes: true }); } catch { continue; }
      const heads = [];
      for (const e of entries) {
        if (!e.isDirectory()) continue;
        const headPath = path.join(dir, e.name, 'HEAD.json');
        try {
          const text = fs.readFileSync(headPath, 'utf8');
          const h = parseHeadJson(text);
          if (h) heads.push(h);
        } catch { /* ignore */ }
      }
      this.durableHeads[shardId] = findDurableHead(heads);
    }
  }

  _pollProc(name, pidName) {
    const pidFile = path.join(this.pidsDir, `${pidName}.pid`);
    let pid = 0;
    try { pid = Number(fs.readFileSync(pidFile, 'utf8').trim()); } catch { /* no pid */ }
    if (!Number.isInteger(pid) || pid <= 0) {
      this.proc[name] = { pid: 0, online: false, cpu: 0, rss: 0, uptime: 0, cwd: null };
      delete this.prevProc[pid];
      return;
    }
    // Verify identity: cwd must match run-live/<pidName>.
    let cwd = null;
    try { cwd = fs.realpathSync(`/proc/${pid}/cwd`); } catch {
      this.proc[name] = { pid: 0, online: false, cpu: 0, rss: 0, uptime: 0, cwd: null };
      delete this.prevProc[pid];
      return;
    }
    const expectedCwd = path.join(this.runLiveDir, pidName);
    let expectedReal = expectedCwd;
    try { expectedReal = fs.realpathSync(expectedCwd); } catch { /* fall through */ }
    if (cwd !== expectedReal) {
      this.proc[name] = { pid: 0, online: false, cpu: 0, rss: 0, uptime: 0, cwd };
      delete this.prevProc[pid];
      return;
    }
    // cmdline must contain KnotServer (don't read environ to avoid secrets).
    let cmdline = '';
    try { cmdline = fs.readFileSync(`/proc/${pid}/cmdline`, 'utf8'); } catch {
      this.proc[name] = { pid: 0, online: false, cpu: 0, rss: 0, uptime: 0, cwd };
      return;
    }
    if (!cmdline.includes('KnotServer')) {
      this.proc[name] = { pid: 0, online: false, cpu: 0, rss: 0, uptime: 0, cwd };
      delete this.prevProc[pid];
      return;
    }
    let statLine = '', statmLine = '';
    try { statLine = fs.readFileSync(`/proc/${pid}/stat`, 'utf8'); } catch { /* ignore */ }
    try { statmLine = fs.readFileSync(`/proc/${pid}/statm`, 'utf8'); } catch { /* ignore */ }
    const stat = parseProcStat(statLine);
    const rss = rssBytes(statmLine, this.pagesize);
    const now = Date.now();
    let cpu = 0;
    if (stat) {
      const prev = this.prevProc[pid];
      if (prev && prev.stat) {
        cpu = cpuPercent(prev.stat, stat, now - prev.time, this.clockTicksPerSec);
      }
      this.prevProc[pid] = { stat, time: now };
    }
    let uptime = 0;
    try {
      const btime = Number(fs.readFileSync(`/proc/${pid}/stat`, 'utf8').split(' ').pop()) || 0;
      // Use /proc/<pid>/ creation is unreliable; instead derive from /proc/uptime + starttime field 22.
    } catch { /* ignore */ }
    uptime = this._procUptimeSeconds(pid, statLine);
    this.proc[name] = { pid, online: true, cpu, rss, uptime, cwd };
  }

  _procUptimeSeconds(pid, statLine) {
    try {
      const up = Number(fs.readFileSync('/proc/uptime', 'utf8').split(' ')[0]);
      if (!Number.isFinite(up)) return 0;
      const fields = statLine.replace(/\(.*?\)/, '(comm)').trim().split(/\s+/);
      const starttimeClk = Number(fields[21]) || 0; // 1-indexed field 22
      return Math.max(0, up - starttimeClk / this.clockTicksPerSec);
    } catch {
      return 0;
    }
  }

  _drainLogs() {
    if (this.centralLog) {
      for (const ev of this.centralLog.consume()) this._pushEvent(ev);
    }
    // Worker logs: consume ONCE here, separate frames (→ pending counters
    // read by _computeRates) from player-ownership events (→ timeline +
    // playerByShard). Consuming twice would lose the frame counts.
    for (const w of WORKER_IDS) {
      const t = this.workerLogs[w];
      if (!t) continue;
      let frames = 0, payload = 0;
      for (const ev of t.consume()) {
        if (ev.kind === 'frame') {
          frames++;
          payload += ev.payloadBytes || 0;
        } else if (ev.kind === 'worker_player_join') {
          // VirtualPlayer logged in on worker w ⇒ player is on SHARD_OF[w].
          const shardId = SHARD_OF[w];
          this.playerByShard[shardId] = ev.player;
          this._pushEvent({
            kind: 'player_visit',
            shardId,
            player: ev.player,
            at: ev.at,
            source: 'worker',
          });
        } else if (ev.kind === 'worker_player_leave') {
          const shardId = SHARD_OF[w];
          if (this.playerByShard[shardId] === ev.player) {
            delete this.playerByShard[shardId];
          }
          this._pushEvent({
            kind: 'player_release',
            shardId,
            player: ev.player,
            at: ev.at,
            source: 'worker',
          });
        }
      }
      const prev = this.pendingFrames[w] || { frames: 0, payloadBytes: 0 };
      this.pendingFrames[w] = { frames: prev.frames + frames, payloadBytes: prev.payloadBytes + payload };
    }
  }

  _computeRates(now, dt) {
    if (!this.centralState) return;
    // Per-worker TPS via committedTick Δ from central state; frames/sec via
    // log-derived submitted frames in this tick interval.
    for (const w of WORKER_IDS) {
      const shardId = SHARD_OF[w];
      const shard = this.centralState.shards[shardId];
      if (!shard) continue;
      const prev = this.prevShard[shardId];
      let tps = 0;
      if (prev && dt > 0) {
        tps = ratePerSecond(prev.committedTick, shard.committedTick, dt);
      }
      this.prevShard[shardId] = { committedTick: shard.committedTick, time: now };

      const tail = this.workerLogs[w];
      let frames = 0, payload = 0;
      const pending = this.pendingFrames[w];
      if (pending) {
        frames = pending.frames;
        payload = pending.payloadBytes;
        this.pendingFrames[w] = { frames: 0, payloadBytes: 0 };
      }
      const fps = ratePerSecond(0, frames, dt || 1000) || 0;
      const pps = ratePerSecond(0, payload, dt || 1000) || 0;

      const proc = this.proc[w] || { cpu: 0, rss: 0 };
      this.history[w].tps.push(tps);
      this.history[w].cpu.push(proc.cpu);
      this.history[w].rss.push(proc.rss);
      this.history[w].frames.push({ fps, payload: pps });
    }
  }

  // Build a full immutable status snapshot.
  snapshot() {
    const cs = this.centralState;
    const central = this.proc.central || { pid: 0, online: false, cpu: 0, rss: 0, uptime: 0 };
    const portGame = this.ports.game;
    const portMtls = this.ports.mtls;
    const workers = {};
    let workersOnline = 0;
    let totalTps = 0;
    let totalFrames = 0;
    let totalPayload = 0;
    let onlinePlayers = 0;

    for (const w of WORKER_IDS) {
      const shardId = SHARD_OF[w];
      const shard = cs && cs.shards[shardId];
      const proc = this.proc[w] || { pid: 0, online: false, cpu: 0, rss: 0, uptime: 0 };
      const hist = this.history[w] || {};
      const latestFrame = hist.frames && hist.frames.latest();
      const player = this.playerByShard[shardId];
      let stateRevision = NO_DATA, durableRevision = NO_DATA, durabilityLag = NO_DATA;
      let committedTick = NO_DATA, leaseRemaining = NO_DATA, lastError = null;
      let shardState = '暂无数据';
      let journalBytes = 0;
      if (shard) {
        shardState = shard.state;
        stateRevision = shard.stateRevision;
        committedTick = shard.committedTick;
        lastError = shard.lastError;
        journalBytes = shard.deltaBytesSinceSnapshot || 0;
      }
      const dh = this.durableHeads[shardId];
      if (dh) {
        durableRevision = dh.stateRevision;
        if (typeof stateRevision === 'number') {
          const lag = stateRevision - (dh.stateRevision || 0);
          durabilityLag = lag >= 0 ? lag : NO_DATA;
        }
        // Authoritative journal size lives in HEAD.json, not in central-state.
        if (dh.journalBytes) journalBytes = dh.journalBytes;
      }
      // Lease remaining: only meaningful while leased. The grant line only
      // fires on initial grant; renewals (every 10s) and per-frame commits
      // do not log, so we use the last observed state-file mutation
      // (shard.updatedAt, refreshed on every committed frame) as the
      // renewal proxy. With commits ~5s apart and a 30s TTL, the displayed
      // remaining oscillates between ~25s and ~30s, matching reality.
      if (shardState === 'LEASED' || shardState === 'COMMITTING') {
        let baseAt = shard && shard.updatedAt
          ? new Date(shard.updatedAt).getTime()
          : (this.leaseGrantAt[shardId]
              ? new Date(this.leaseGrantAt[shardId]).getTime()
              : 0);
        if (baseAt > 0) {
          const elapsed = (Date.now() - baseAt) / 1000;
          const remaining = this.leaseTtlSeconds - elapsed;
          leaseRemaining = remaining > 0 ? Number(remaining.toFixed(1)) : 0;
        }
      }
      if (proc.online) workersOnline++;
      const tpsArr = (hist.tps && hist.tps.toArray()) || [];
      const cpuArr = (hist.cpu && hist.cpu.toArray()) || [];
      const rssArr = (hist.rss && hist.rss.toArray()) || [];
      const fps = latestFrame ? latestFrame.fps : 0;
      const pps = latestFrame ? latestFrame.payload : 0;
      totalTps += average(tpsArr);
      totalFrames += fps;
      totalPayload += pps;

      workers[w] = {
        workerId: w,
        shardId,
        shardState,
        online: proc.online,
        pid: proc.pid || NO_DATA,
        uptime: proc.uptime || 0,
        player: player || NO_DATA,
        stateRevision,
        durableRevision,
        durabilityLag,
        committedTick,
        targetTps: 20,
        tps: average(tpsArr),
        framesPerSec: fps,
        payloadBytesPerSec: pps,
        lastFrameAt: latestFrame ? NO_DATA : NO_DATA,
        leaseRemainingSec: leaseRemaining,
        cpu: proc.cpu || 0,
        rss: proc.rss || 0,
        journalBytes,
        lastError: lastError || NO_DATA,
        history: {
          tps: tpsArr,
          cpu: cpuArr,
          rss: rssArr,
        },
      };
    }
    for (const v of Object.values(this.playerByShard)) {
      if (v) onlinePlayers++;
    }

    return {
      ts: new Date().toISOString(),
      central: {
        online: central.online,
        pid: central.pid || NO_DATA,
        worldId: cs ? cs.worldId : NO_DATA,
        registryRevision: cs ? cs.registryRevision : NO_DATA,
        gamePort: portGame,
        mtlsPort: portMtls,
        cpu: central.cpu || 0,
        rss: central.rss || 0,
        uptime: central.uptime || 0,
      },
      workers,
      totals: {
        workersOnline,
        totalTps: Number(totalTps.toFixed(2)),
        totalFramesPerSec: Number(totalFrames.toFixed(2)),
        totalPayloadBytesPerSec: totalPayload,
        onlinePlayers,
        alerts: this.alertCount,
      },
      events: this.events.slice(0, 50),
    };
  }
}