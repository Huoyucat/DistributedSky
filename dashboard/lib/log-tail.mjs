import fs from 'node:fs';

// Incremental file tail. Reads from a persisted byte offset, never re-scans
// the whole file. Self-heals on truncation (size < offset) and on rotation
// (inode change detected via stat.dev+ino). A parser callback turns a raw
// line into a structured event or null.
export class LogTail {
  constructor(file, parser, { trace = false } = {}) {
    if (typeof file !== 'string' || !file) throw new TypeError('file');
    if (typeof parser !== 'function') throw new TypeError('parser');
    this.file = file;
    this.parser = parser;
    this.trace = trace;
    this.offset = 0;
    this.inodeKey = null;
    this.buf = '';
    this.events = [];
    this.watcher = null;
    this.interval = null;
    this.onError = null;
  }

  start() {
    if (this.interval || this.watcher) return;
    this._tick();
    this.interval = setInterval(() => this._tick(), 500);
    if (this.interval.unref) this.interval.unref();
    try {
      this.watcher = fs.watch(this.file, () => this._tick());
      if (this.watcher && this.watcher.on) {
        this.watcher.on('error', () => {});
      }
    } catch {
      /* file may not exist yet; interval will pick it up */
    }
  }

  stop() {
    if (this.interval) {
      clearInterval(this.interval);
      this.interval = null;
    }
    if (this.watcher) {
      try { this.watcher.close(); } catch { /* ignore */ }
      this.watcher = null;
    }
  }

  consume() {
    const out = this.events;
    this.events = [];
    return out;
  }

  _tick() {
    let st;
    try {
      st = fs.statSync(this.file);
    } catch {
      return;
    }
    if (!st.isFile()) return;
    const key = `${st.dev}:${st.ino}`;
    let reset = false;
    if (this.inodeKey && this.inodeKey !== key) reset = true;
    if (!reset && this.offset > st.size) reset = true;
    if (reset) {
      this.offset = 0;
      this.buf = '';
    }
    this.inodeKey = key;
    if (this.offset >= st.size) return;
    let fd;
    try {
      fd = fs.openSync(this.file, 'r');
    } catch (e) {
      if (this.onError) this.onError(e);
      return;
    }
    try {
      const len = st.size - this.offset;
      const chunk = Buffer.allocUnsafe(len);
      const n = fs.readSync(fd, chunk, 0, len, this.offset);
      this.offset += n;
      this.buf += chunk.subarray(0, n).toString('utf8');
      let nl;
      while ((nl = this.buf.indexOf('\n')) >= 0) {
        const line = this.buf.slice(0, nl);
        this.buf = this.buf.slice(nl + 1);
        if (line.length === 0) continue;
        try {
          const ev = this.parser(line);
          if (ev) this.events.push(ev);
        } catch (e) {
          if (this.trace) console.error('log-tail parse error', e);
        }
      }
    } finally {
      fs.closeSync(fd);
    }
  }
}

// Parse a Worker "Submitted frame" log line.
// Example:
//   [21:01:20] [Server thread/INFO] (DistributedSky Worker) [DistributedSky Worker] Submitted frame 5ece1eee-... exactly 1 ticks; payload=12563 bytes
const FRAME_RE = /Submitted frame (\S+) exactly (\d+) ticks; payload=(\d+) bytes/;
export function parseWorkerFrameLine(line) {
  const m = FRAME_RE.exec(line);
  if (!m) return null;
  return {
    kind: 'frame',
    frameId: m[1],
    ticks: Number(m[2]),
    payloadBytes: Number(m[3]),
    at: parseLogTimestamp(line),
  };
}

// Worker-side VirtualPlayer login/disconnect lines. These are the only
// reliable signal tying a player to a shard, because (a) central-state.json
// never persists player ownership, (b) the "已进入空岛 <id>" chat message is
// sent to the player only and never written to central.log, and (c) the
// worker→shard binding is fixed. The workerId is injected by the caller
// (StateWatch knows which file it is tailing).
//   [21:25:19] [Server thread/INFO] (Minecraft) TestPlayer[virtual-player] logged in with entity id 1 at (1.5, 101.0, 1.5)
const VP_LOGIN_RE = /(\S+)\[virtual-player\] logged in with entity id/;
const VP_LEAVE_RE = /(\S+)\[virtual-player\].*lost connection|(\S+)\[virtual-player\].*disconnected/;
export function parseWorkerPlayerLine(line) {
  if (line.includes('[virtual-player]')) {
    const m = VP_LOGIN_RE.exec(line);
    if (m) return { kind: 'worker_player_join', player: m[1], at: parseLogTimestamp(line) };
    // Minecraft logs "lost connection" for virtual-player too.
    const lm = /(\S+)\[virtual-player\][^\n]*lost connection/.exec(line);
    if (lm) return { kind: 'worker_player_leave', player: lm[1], at: parseLogTimestamp(line) };
  }
  return null;
}

// Combined parser for worker logs: surfaces both frame ticks and player
// ownership events. Use this when tailing a worker log.
export function parseWorkerLine(line) {
  return parseWorkerFrameLine(line) || parseWorkerPlayerLine(line);
}

// Parse key central log events we surface on the timeline.
export function parseCentralEventLine(line) {
  if (line.includes('logged in with entity id')) {
    const m = /(\w+)\[\/[^\]]*\] logged in with entity id/.exec(line);
    return m ? { kind: 'player_login', player: m[1], at: parseLogTimestamp(line) } : null;
  }
  if (line.includes('joined the game')) {
    const m = /(\w+) joined the game/.exec(line);
    return m ? { kind: 'player_join', player: m[1], at: parseLogTimestamp(line) } : null;
  }
  if (line.includes('lost connection')) {
    const m = /(\w+) lost connection/.exec(line);
    return m ? { kind: 'player_disconnect', player: m[1], at: parseLogTimestamp(line) } : null;
  }
  if (line.includes('Worker ') && line.includes('connected with verified mTLS identity')) {
    const m = /Worker (\S+) connected with verified mTLS identity/.exec(line);
    return m ? { kind: 'worker_connect', workerId: m[1], at: parseLogTimestamp(line) } : null;
  }
  if (line.includes('Worker disconnected:')) {
    const m = /Worker disconnected: (\S+)/.exec(line);
    return m ? { kind: 'worker_disconnect', workerId: m[1], at: parseLogTimestamp(line) } : null;
  }
  if (line.includes('leased to')) {
    const m = /Shard (\S+) leased to (\S+) at revision (\d+) fence (\d+)/.exec(line);
    return m ? {
      kind: 'lease_grant',
      shardId: m[1], workerId: m[2],
      revision: Number(m[3]), fence: Number(m[4]),
      at: parseLogTimestamp(line),
    } : null;
  }
  if (line.startsWith('[') || line.includes('/WARN') || line.includes('Protocol v3 ready')) {
    if (line.includes('Lease expired:')) {
      const m = /Lease expired: shard=(\S+), worker=(\S+), fence=(\d+)/.exec(line);
      return m ? {
        kind: 'lease_expire', shardId: m[1], workerId: m[2], fence: Number(m[3]),
        at: parseLogTimestamp(line),
      } : null;
    }
  }
  if (line.includes('Released player')) {
    const m = /Released player (\S+) from shard (\S+) at ownership epoch (\d+)/.exec(line);
    return m ? {
      kind: 'player_release', playerId: m[1], shardId: m[2], epoch: Number(m[3]),
      at: parseLogTimestamp(line),
    } : null;
  }
  if (line.includes('已进入空岛')) {
    const m = /已进入空岛 (\S+)/.exec(line);
    return m ? { kind: 'player_visit', shardId: m[1], at: parseLogTimestamp(line) } : null;
  }
  if (line.includes('durable') || line.includes('Journal') || line.includes('Snapshot')) {
    if (line.includes('published durable batch') || line.includes('Delta Journal')) {
      return { kind: 'durable_batch', at: parseLogTimestamp(line), line: truncate(line, 160) };
    }
  }
  if (line.includes('/ERROR') || line.includes('/WARN')) {
    return { kind: 'alert', severity: line.includes('/ERROR') ? 'error' : 'warn', at: parseLogTimestamp(line), line: truncate(line, 200) };
  }
  return null;
}

function truncate(s, n) {
  return s.length > n ? s.slice(0, n) + '…' : s;
}

// "[HH:MM:SS]" (per-line) or fallback to now; logs use real time.
const TS_RE = /^\[(\d{2}):(\d{2}):(\d{2})\]/;
export function parseLogTimestamp(line) {
  const m = TS_RE.exec(line);
  if (!m) return new Date().toISOString();
  const now = new Date();
  const d = new Date(now);
  d.setHours(+m[1], +m[2], +m[3], 0);
  // If the parsed time is more than 12h ahead of now it likely crossed
  // midnight; subtract a day. We only need coarse ordering for the timeline.
  if (d - now > 12 * 3600 * 1000) d.setDate(d.getDate() - 1);
  return d.toISOString();
}
