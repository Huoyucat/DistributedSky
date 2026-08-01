import fs from 'node:fs';
import path from 'node:path';
import cp from 'node:child_process';
import { WORKER_IDS, SHARD_OF, WORKER_OF, MAX_PAUSE_SECONDS } from './security.mjs';

const FIFTHTECH = 'KnotServer';

export function pidExists(pid) {
  if (!Number.isInteger(pid) || pid <= 0) return false;
  try {
    process.kill(pid, 0);
    return true;
  } catch {
    return false;
  }
}

// Verify a PID belongs to a DistributedSky worker/central by checking that
// /proc/<pid>/cmdline mentions KnotServer and /proc/<pid>/cwd resolves to
// the expected run directory. We deliberately do NOT read /proc/<pid>/environ
// (it may contain keystore passwords).
export function verifyCommandPid(pid, expectedCwdAbs, marker) {
  if (!Number.isInteger(pid) || pid <= 0) return false;
  if (typeof marker !== 'string' || !marker) return false;
  let cwd;
  try { cwd = fs.realpathSync(`/proc/${pid}/cwd`); } catch { return false; }
  let want = expectedCwdAbs;
  try { want = fs.realpathSync(expectedCwdAbs); } catch { /* fall through */ }
  if (cwd !== want) return false;
  let cmdline;
  try {
    cmdline = fs.readFileSync(`/proc/${pid}/cmdline`, { encoding: 'utf8' });
  } catch { return false; }
  if (typeof cmdline !== 'string') return false;
  return cmdline.includes(marker);
}

export function verifyPid(pid, expectedCwdAbs) {
  return verifyCommandPid(pid, expectedCwdAbs, FIFTHTECH);
}

export function shardStartupDisposition(state) {
  if (state === 'FAILED' || state === 'COMMITTING') return 'degraded';
  if (state === 'REGISTERED' || state === 'FROZEN' || state === 'PAUSED') return 'resume';
  if (state === 'LEASED') return 'running';
  return 'unknown';
}

export function isPaused(pid) {
  try {
    const stat = fs.readFileSync(`/proc/${pid}/stat`, 'utf8');
    const state = stat.replace(/\(.*?\)/, '(comm)').trim().split(/\s+/)[2];
    return state === 'T';
  } catch {
    return false;
  }
}

function makeStateFile(stateDir) {
  return path.join(stateDir, 'pause-schedule.json');
}

function readSchedules(stateDir) {
  try {
    const a = JSON.parse(fs.readFileSync(makeStateFile(stateDir), 'utf8'));
    return Array.isArray(a) ? a : [];
  } catch { return []; }
}

export function writeSchedules(stateDir, arr) {
  if (!Array.isArray(arr)) arr = [];
  const tmp = makeStateFile(stateDir) + '.tmp';
  fs.writeFileSync(tmp, JSON.stringify(arr, null, 2));
  fs.renameSync(tmp, makeStateFile(stateDir));
}

// Send a console command to a FIFO with a bounded wait. Opening a FIFO for
// writing blocks until a reader exists; we wrap in a child process and kill
// it after a timeout so we never hang the server.
export function sendToFifo(fifoPath, cmd, timeoutMs = 2000) {
  return new Promise((resolve) => {
    if (typeof fifoPath !== 'string' || typeof cmd !== 'string') {
      return resolve({ ok: false, error: 'invalid arguments' });
    }
    if (!cmd.match(/^[A-Za-z0-9 _\-:/.]+$/)) {
      return resolve({ ok: false, error: 'unsafe command characters' });
    }
    try {
      if (!fs.lstatSync(fifoPath).isFIFO()) {
        return resolve({ ok: false, error: 'path is not a FIFO' });
      }
    } catch {
      return resolve({ ok: false, error: 'FIFO does not exist' });
    }
    let done = false;
    const child = cp.spawn('bash', ['-c', `printf '%s\n' -- ${JSON.stringify(cmd)} > ${JSON.stringify(fifoPath)}`], {
      stdio: 'ignore', detached: false, windowsHide: true,
    });
    const timer = setTimeout(() => {
      if (done) return;
      done = true;
      try { child.kill('SIGKILL'); } catch { /* ignore */ }
      resolve({ ok: false, error: 'fifo write timed out (no reader?)' });
    }, timeoutMs);
    child.on('error', () => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      resolve({ ok: false, error: 'spawn failed' });
    });
    child.on('exit', (code) => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      if (code === 0) resolve({ ok: true });
      else resolve({ ok: false, error: `fifo write exit ${code}` });
    });
  });
}

// Incrementally scan a log file until a matching line is found or timeout.
// `match` is a function(line) => { ... } | null. Resolves with the match or
// { ok:false, error } on timeout.
export function waitForLogLine(file, match, timeoutMs, { startOffset } = {}) {
  return new Promise((resolve) => {
    if (typeof file !== 'string' || typeof match !== 'function') {
      return resolve({ ok: false, error: 'invalid args' });
    }
    const deadline = Date.now() + timeoutMs;
    let offset = Number.isFinite(startOffset) && startOffset >= 0 ? startOffset : 0;
    let buf = '';
    const tick = () => {
      let st;
      try { st = fs.statSync(file); } catch {
        if (Date.now() >= deadline) return resolve({ ok: false, error: 'timeout: file missing' });
        return setTimeout(tick, 500);
      }
      if (st.size < offset) offset = 0;
      if (st.size > offset) {
        try {
          const fd = fs.openSync(file, 'r');
          const chunk = Buffer.allocUnsafe(st.size - offset);
          const n = fs.readSync(fd, chunk, 0, chunk.length, offset);
          offset += n;
          fs.closeSync(fd);
          buf += chunk.subarray(0, n).toString('utf8');
          let nl;
          while ((nl = buf.indexOf('\n')) >= 0) {
            const line = buf.slice(0, nl);
            buf = buf.slice(nl + 1);
            const r = match(line);
            if (r) return resolve({ ok: true, match: r });
          }
        } catch (e) {
          /* transient; keep polling */
        }
      }
      if (Date.now() >= deadline) return resolve({ ok: false, error: 'timeout' });
      setTimeout(tick, 500);
    };
    tick();
  });
}

const CONNECT_RE = (workerId) =>
  new RegExp(`Worker ${escapeRe(workerId)} connected with verified mTLS identity`);
const FRAME_RE = /Submitted frame (\S+) exactly (\d+) ticks/;
const CENTRAL_READY_RE = /Protocol v3 ready:.*network=true/;

function escapeRe(s) { return s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'); }

export class ProcessControl {
  constructor({ projectDir, stateDir, timeoutMs = 240000 }) {
    if (!projectDir) throw new TypeError('projectDir required');
    this.projectDir = projectDir;
    this.runLiveDir = path.join(projectDir, 'run-live');
    this.pidsDir = path.join(this.runLiveDir, 'pids');
    this.logsDir = path.join(this.runLiveDir, 'logs');
    this.stateDir = stateDir;
    this.controlScript = path.join(projectDir, 'scripts', 'worker-control.sh');
    this.startScript = path.join(projectDir, 'scripts', 'start-lan-demo.sh');
    this.timeoutMs = timeoutMs;
    this.restartAllRunning = false;
    this.timers = {}; // workerId -> timer handle
    if (!fs.existsSync(stateDir)) fs.mkdirSync(stateDir, { recursive: true });
    this._restoreSchedules();
  }

  _pidFor(workerId) {
    const f = path.join(this.pidsDir, `${workerId}.pid`);
    try { return Number(fs.readFileSync(f, 'utf8').trim()); } catch { return 0; }
  }

  _expectedWorkerCwd(workerId) {
    return path.join(this.runLiveDir, workerId);
  }

  isWorkerOnline(workerId) {
    const pid = this._pidFor(workerId);
    if (!pid) return false;
    return verifyPid(pid, this._expectedWorkerCwd(workerId));
  }

  // start ---------------------------------------------------------------
  async start(workerId) {
    if (!WORKER_IDS.includes(workerId)) return { ok: false, error: 'invalid workerId' };
    if (this.isWorkerOnline(workerId)) {
      const shardId = SHARD_OF[workerId];
      const shardState = this._shardState(shardId);
      const healthy = shardState === 'LEASED';
      return {
        ok: true,
        alreadyRunning: true,
        degraded: !healthy,
        shardId,
        shardState,
        note: healthy
          ? `Worker 进程已运行，${shardId} 正在计算`
          : `Worker 进程已运行，但 ${shardId} 当前为 ${shardState}；请恢复 Shard，不要重复启动进程`,
      };
    }
    if (!fs.existsSync(this.controlScript)) return { ok: false, error: 'worker-control.sh missing' };
    const centralOnline = this._pidFor('central') && verifyPid(this._pidFor('central'), path.join(this.runLiveDir, 'central'));
    if (!centralOnline) return { ok: false, error: 'Central 离线，无法接管 Worker' };

    const startOffset = this._logSize(`central.log`);
    let child;
    try {
      child = cp.spawn('bash', [this.controlScript, 'start', workerId], {
        stdio: 'ignore', detached: true, windowsHide: true,
      });
      child.unref();
    } catch (e) {
      return { ok: false, error: 'spawn failed: ' + (e && e.message) };
    }
    const connected = await waitForLogLine(
      path.join(this.logsDir, 'central.log'),
      (line) => {
        if (CONNECT_RE(workerId).test(line)) return { workerId };
        return null;
      },
      this.timeoutMs,
      { startOffset },
    );
    if (!connected.ok) return { ok: false, error: 'Worker 未在 240s 内完成 mTLS 连接', stage: 'connect' };

    const shardId = SHARD_OF[workerId];
    const shardState = this._shardState(shardId);
    const disposition = shardStartupDisposition(shardState);
    // Process restart and shard recovery are separate operations. Never alter
    // FAILED/COMMITTING authority state just to make a restart button green.
    if (disposition === 'degraded') {
      return {
        ok: true,
        degraded: true,
        shardId,
        shardState,
        note: `Worker 已连接；Shard 保持 ${shardState}，未自动修改权威状态`,
      };
    }

    // If shard is restartable but not LEASED, ask Central to resume; then
    // wait for the first frame as proof that computation resumed.
    const wStartOffset = this._logSize(`${workerId}.log`);
    if (disposition === 'resume') {
      const fifoRes = await sendToFifo(
        path.join(this.runLiveDir, 'central', 'console.fifo'),
        `dsky shard resume ${shardId}`,
        2000,
      );
      if (!fifoRes.ok) return { ok: false, error: 'resume 命令发送失败: ' + fifoRes.error, stage: 'resume' };
    }
    const frame = await waitForLogLine(
      path.join(this.logsDir, `${workerId}.log`),
      (line) => {
        const m = FRAME_RE.exec(line);
        return m ? { frameId: m[1], ticks: Number(m[2]) } : null;
      },
      this.timeoutMs,
      { startOffset: wStartOffset },
    );
    if (!frame.ok) return { ok: false, error: 'Worker 已连接但 240s 内未提交首帧', stage: 'frame' };
    return { ok: true, frameId: frame.match.frameId, revision: this._shardRevision(shardId) };
  }

  // stop ----------------------------------------------------------------
  async stop(workerId, { forceKill = false } = {}) {
    if (!WORKER_IDS.includes(workerId)) return { ok: false, error: 'invalid workerId' };
    const pid = this._pidFor(workerId);
    if (!pid) return { ok: true, note: 'not running' };
    const expected = this._expectedWorkerCwd(workerId);
    if (!verifyPid(pid, expected)) {
      if (!pidExists(pid)) {
        const finalized = this._markStopped(workerId);
        return finalized.ok
          ? { ok: true, note: 'stale PID cleared' }
          : finalized;
      }
      return { ok: false, error: 'PID 不匹配，未发送信号' };
    }
    // If paused, resume first so it can process stop.
    if (isPaused(pid)) {
      try { process.kill(pid, 'SIGCONT'); } catch { /* ignore */ }
      await sleep(200);
    }
    const fifo = path.join(this.runLiveDir, workerId, 'console.fifo');
    const fifoResult = await sendToFifo(fifo, 'stop', 2000);
    const deadline = Date.now() + (fifoResult.ok ? 30000 : 0);
    while (Date.now() < deadline) {
      if (!verifyPid(pid, expected)) {
        const finalized = this._markStopped(workerId);
        return finalized.ok ? { ok: true, fifo: fifoResult } : finalized;
      }
      await sleep(200);
    }
    try {
      if (verifyPid(pid, expected)) process.kill(pid, 'SIGTERM');
    } catch (e) {
      if (e && e.code === 'ESRCH') {
        const finalized = this._markStopped(workerId);
        return finalized.ok ? { ok: true, fifo: fifoResult } : finalized;
      }
      return { ok: false, error: 'SIGTERM 失败: ' + e.message };
    }
    const t2 = Date.now() + 5000;
    while (Date.now() < t2) {
      if (!verifyPid(pid, expected)) {
        const finalized = this._markStopped(workerId);
        return finalized.ok ? { ok: true, fifo: fifoResult } : finalized;
      }
      await sleep(200);
    }
    if (forceKill) {
      try {
        if (verifyPid(pid, expected)) process.kill(pid, 'SIGKILL');
      } catch (e) {
        if (e && e.code === 'ESRCH') {
          const finalized = this._markStopped(workerId);
          return finalized.ok ? { ok: true, killed: false, fifo: fifoResult } : finalized;
        }
        return { ok: false, error: 'SIGKILL 失败: ' + e.message };
      }
      const t3 = Date.now() + 5000;
      while (Date.now() < t3) {
        if (!verifyPid(pid, expected)) {
          const finalized = this._markStopped(workerId);
          return finalized.ok
            ? { ok: true, killed: true, fifo: fifoResult }
            : finalized;
        }
        await sleep(200);
      }
      return { ok: false, error: 'Worker SIGKILL 后仍未退出，需人工介入' };
    }
    return { ok: false, error: 'Worker 35s 内未退出（未使用 SIGKILL），需人工介入' };
  }

  async restart(workerId) {
    const s = await this.stop(workerId);
    if (!s.ok) return { ...s, stage: 'stop' };
    return this.start(workerId);
  }

  async restartAll() {
    if (this.restartAllRunning) {
      return { ok: false, error: '全体重启已在进行' };
    }
    this.restartAllRunning = true;
    const startedAt = Date.now();
    try {
      const launcherStop = await this._stopStartLauncher();
      if (!launcherStop.ok) {
        return {
          ok: false,
          stage: 'stop-launcher',
          error: launcherStop.error,
          launcher: launcherStop,
        };
      }
      const workerStops = await Promise.all(WORKER_IDS.map(async (workerId) => ({
        workerId,
        result: await this.stop(workerId, { forceKill: true }),
      })));
      const failedWorkerStop = workerStops.find((entry) => !entry.result.ok);
      if (failedWorkerStop) {
        return {
          ok: false,
          stage: 'stop-workers',
          error: `${failedWorkerStop.workerId} 停止失败: ${failedWorkerStop.result.error || 'unknown'}`,
          workers: workerStops,
        };
      }

      const centralStop = await this.stopCentral({ forceKill: true });
      if (!centralStop.ok) {
        return {
          ok: false,
          stage: 'stop-central',
          error: centralStop.error || 'Central 停止失败',
          workers: workerStops,
          central: centralStop,
        };
      }
      const keepers = this._stopStdinKeepers();
      if (!keepers.ok) {
        return {
          ok: false,
          stage: 'stop-keepers',
          error: keepers.error,
          workers: workerStops,
          central: centralStop,
          keepers,
        };
      }

      const start = await this.startLanDemo();
      if (!start.ok) {
        return {
          ok: false,
          stage: 'start-lan-demo',
          error: start.error || '启动脚本失败',
          workers: workerStops,
          central: centralStop,
          start,
        };
      }
      const architecture = this._verifyArchitecture();
      if (!architecture.ok) {
        return {
          ok: false,
          stage: 'verify-architecture',
          error: architecture.error,
          workers: workerStops,
          central: centralStop,
          start,
          architecture,
        };
      }
      return {
        ok: true,
        elapsedMs: Date.now() - startedAt,
        launcher: launcherStop,
        workers: workerStops,
        central: centralStop,
        start,
        architecture,
      };
    } finally {
      this.restartAllRunning = false;
    }
  }

  async stopCentral({ forceKill = false } = {}) {
    const pid = this._pidFor('central');
    if (!pid) return { ok: true, note: 'not running' };
    const expected = path.join(this.runLiveDir, 'central');
    if (!verifyPid(pid, expected)) {
      if (!pidExists(pid)) {
        const finalized = this._markStopped('central');
        return finalized.ok
          ? { ok: true, note: 'stale PID cleared' }
          : finalized;
      }
      return { ok: false, error: 'Central PID 不匹配，未发送信号' };
    }
    if (isPaused(pid)) {
      try { process.kill(pid, 'SIGCONT'); } catch { /* ignore */ }
      await sleep(200);
    }
    const fifoResult = await sendToFifo(
      path.join(this.runLiveDir, 'central', 'console.fifo'), 'stop', 2000);
    const deadline = Date.now() + (fifoResult.ok ? 30000 : 0);
    while (Date.now() < deadline) {
      if (!verifyPid(pid, expected)) {
        const finalized = this._markStopped('central');
        return finalized.ok ? { ok: true, fifo: fifoResult } : finalized;
      }
      await sleep(200);
    }
    try {
      if (verifyPid(pid, expected)) process.kill(pid, 'SIGTERM');
    } catch (e) {
      if (e && e.code === 'ESRCH') {
        const finalized = this._markStopped('central');
        return finalized.ok ? { ok: true, fifo: fifoResult } : finalized;
      }
      return { ok: false, error: 'Central SIGTERM 失败: ' + e.message };
    }
    const t2 = Date.now() + 10000;
    while (Date.now() < t2) {
      if (!verifyPid(pid, expected)) {
        const finalized = this._markStopped('central');
        return finalized.ok ? { ok: true, fifo: fifoResult } : finalized;
      }
      await sleep(200);
    }
    if (forceKill) {
      try {
        if (verifyPid(pid, expected)) process.kill(pid, 'SIGKILL');
      } catch (e) {
        if (!e || e.code !== 'ESRCH') {
          return { ok: false, error: 'Central SIGKILL 失败: ' + e.message };
        }
      }
      const t3 = Date.now() + 5000;
      while (Date.now() < t3) {
        if (!verifyPid(pid, expected)) {
          const finalized = this._markStopped('central');
          return finalized.ok
            ? { ok: true, killed: true, fifo: fifoResult }
            : finalized;
        }
        await sleep(200);
      }
      return { ok: false, error: 'Central SIGKILL 后仍未退出，需人工介入' };
    }
    return { ok: false, error: 'Central 40s 内未退出（未使用 SIGKILL），需人工介入' };
  }

  async startLanDemo() {
    if (!fs.existsSync(this.startScript)) {
      return { ok: false, error: 'start-lan-demo.sh missing' };
    }
    const script = await runScript(this.startScript, [], {
      cwd: this.projectDir,
      timeoutMs: Math.max(600000, this.timeoutMs * 2),
    });
    if (!script.ok) return script;
    const ready = await waitForLogLine(
      path.join(this.logsDir, 'central.log'),
      (line) => CENTRAL_READY_RE.test(line) ? { ready: true } : null,
      5000,
      // start-lan-demo.sh truncates central.log when Central is launched.
      { startOffset: 0 },
    );
    if (!ready.ok) {
      return { ok: false, error: '启动脚本完成但未确认 Central ready', script };
    }
    return { ok: true, output: script.output };
  }

  _clearPidFile(name) {
    try {
      fs.writeFileSync(path.join(this.pidsDir, `${name}.pid`), '');
    } catch { /* absent directory/file is already clear */ }
  }

  _stopStdinKeeper(name) {
    const pid = this._pidFor(`${name}-stdin`);
    if (!pid) {
      this._clearPidFile(`${name}-stdin`);
      return { ok: true, note: 'not running' };
    }
    if (!verifyCommandPid(pid, this.projectDir, 'tail')) {
      if (!pidExists(pid)) {
        this._clearPidFile(`${name}-stdin`);
        return { ok: true, note: 'stale PID cleared' };
      }
      return {
        ok: false,
        error: `${name} FIFO keeper PID ${pid} does not match; no signal sent`,
      };
    }
    try { process.kill(pid, 'SIGTERM'); } catch (e) {
      if (!e || e.code !== 'ESRCH') {
        return { ok: false, error: `${name} FIFO keeper SIGTERM failed: ${e.message}` };
      }
    }
    this._clearPidFile(`${name}-stdin`);
    return { ok: true };
  }

  _markStopped(name) {
    this._clearPidFile(name);
    return this._stopStdinKeeper(name);
  }

  _stopStdinKeepers() {
    const results = ['central', ...WORKER_IDS].map((name) => ({
      name,
      result: this._stopStdinKeeper(name),
    }));
    const failed = results.find((entry) => !entry.result.ok);
    return failed
      ? { ok: false, error: failed.result.error, results }
      : { ok: true, results };
  }

  async _stopStartLauncher() {
    const pid = this._pidFor('start-lan-demo');
    if (!pid) {
      this._clearPidFile('start-lan-demo');
      return { ok: true, note: 'not running' };
    }
    if (!verifyCommandPid(pid, this.projectDir, 'start-lan-demo.sh')) {
      if (!pidExists(pid)) {
        this._clearPidFile('start-lan-demo');
        return { ok: true, note: 'stale PID cleared' };
      }
      return { ok: false, error: '启动器 PID 不匹配，未发送信号' };
    }
    try { process.kill(pid, 'SIGTERM'); } catch (e) {
      if (!e || e.code !== 'ESRCH') {
        return { ok: false, error: '启动器 SIGTERM 失败: ' + e.message };
      }
    }
    const deadline = Date.now() + 5000;
    while (Date.now() < deadline) {
      if (!verifyCommandPid(pid, this.projectDir, 'start-lan-demo.sh')) {
        this._clearPidFile('start-lan-demo');
        return { ok: true };
      }
      await sleep(100);
    }
    try { process.kill(pid, 'SIGKILL'); } catch (e) {
      if (!e || e.code !== 'ESRCH') {
        return { ok: false, error: '启动器 SIGKILL 失败: ' + e.message };
      }
    }
    const killDeadline = Date.now() + 5000;
    while (Date.now() < killDeadline) {
      if (!verifyCommandPid(pid, this.projectDir, 'start-lan-demo.sh')) {
        this._clearPidFile('start-lan-demo');
        return { ok: true, killed: true };
      }
      await sleep(100);
    }
    return { ok: false, error: '启动器无法停止' };
  }

  _verifyArchitecture() {
    const centralPid = this._pidFor('central');
    if (!verifyPid(centralPid, path.join(this.runLiveDir, 'central'))) {
      return { ok: false, error: 'Central 未在重启后保持在线' };
    }
    const offlineWorkers = WORKER_IDS.filter((workerId) =>
      !verifyPid(this._pidFor(workerId), this._expectedWorkerCwd(workerId)));
    if (offlineWorkers.length > 0) {
      return {
        ok: false,
        error: `重启后 Worker 离线: ${offlineWorkers.join(', ')}`,
        offlineWorkers,
      };
    }
    const shardStates = Object.fromEntries(
      WORKER_IDS.map((workerId) => {
        const shardId = SHARD_OF[workerId];
        return [shardId, this._shardState(shardId)];
      }));
    return {
      ok: true,
      centralPid,
      workers: Object.fromEntries(
        WORKER_IDS.map((workerId) => [workerId, this._pidFor(workerId)])),
      shardStates,
      degradedShards: Object.entries(shardStates)
        .filter(([, state]) => shardStartupDisposition(state) === 'degraded')
        .map(([shardId]) => shardId),
    };
  }

  // pause/resume (SIGSTOP/SIGCONT) with crash-safe schedule ----------------
  async pause(workerId, durationSeconds) {
    if (!WORKER_IDS.includes(workerId)) return { ok: false, error: 'invalid workerId' };
    const d = Math.max(1, Math.min(MAX_PAUSE_SECONDS, Math.floor(durationSeconds)));
    const pid = this._pidFor(workerId);
    if (!pid || !verifyPid(pid, this._expectedWorkerCwd(workerId))) {
      return { ok: false, error: 'Worker 离线，无法暂停' };
    }
    if (isPaused(pid)) return { ok: true, note: 'already paused' };
    try { process.kill(pid, 'SIGSTOP'); } catch (e) {
      return { ok: false, error: 'SIGSTOP 失败: ' + e.message };
    }
    const resumeAt = Date.now() + d * 1000;
    this._scheduleResume(workerId, pid, resumeAt);
    return { ok: true, resumeAt: new Date(resumeAt).toISOString(), durationSeconds: d };
  }

  async resume(workerId) {
    if (!WORKER_IDS.includes(workerId)) return { ok: false, error: 'invalid workerId' };
    const pid = this._pidFor(workerId);
    if (!pid || !verifyPid(pid, this._expectedWorkerCwd(workerId))) {
      return { ok: false, error: 'Worker 离线' };
    }
    try { process.kill(pid, 'SIGCONT'); } catch (e) {
      return { ok: false, error: 'SIGCONT 失败: ' + e.message };
    }
    this._removeSchedule(workerId);
    // Clear lingering timer.
    if (this.timers[workerId]) {
      clearTimeout(this.timers[workerId]);
      delete this.timers[workerId];
    }
    return { ok: true };
  }

  _scheduleResume(workerId, pid, resumeAt) {
    const arr = readSchedules(this.stateDir).filter((s) => s.workerId !== workerId);
    arr.push({ workerId, pid, resumeAt });
    writeSchedules(this.stateDir, arr);
    const delay = Math.max(0, resumeAt - Date.now());
    if (this.timers[workerId]) clearTimeout(this.timers[workerId]);
    this.timers[workerId] = setTimeout(() => {
      this._doResume(workerId, pid);
    }, delay);
  }

  _doResume(workerId, pid) {
    try { if (verifyPid(pid, this._expectedWorkerCwd(workerId)) && isPaused(pid)) process.kill(pid, 'SIGCONT'); }
    catch { /* ignore */ }
    this._removeSchedule(workerId);
    delete this.timers[workerId];
  }

  _removeSchedule(workerId) {
    const arr = readSchedules(this.stateDir).filter((s) => s.workerId !== workerId);
    writeSchedules(this.stateDir, arr);
  }

  // On startup: resume orphaned pauses that are still due (or overdue).
  _restoreSchedules() {
    const arr = readSchedules(this.stateDir);
    const now = Date.now();
    for (const s of arr) {
      if (!WORKER_IDS.includes(s.workerId)) continue;
      if (!verifyPid(s.pid, this._expectedWorkerCwd(s.workerId))) {
        this._removeSchedule(s.workerId);
        continue;
      }
      if (!isPaused(s.pid)) {
        this._removeSchedule(s.workerId);
        continue;
      }
      const delay = Math.max(0, s.resumeAt - now);
      if (this.timers[s.workerId]) clearTimeout(this.timers[s.workerId]);
      this.timers[s.workerId] = setTimeout(() => this._doResume(s.workerId, s.pid), delay);
    }
  }

  unresolvedSchedules() {
    return readSchedules(this.stateDir).map((s) => ({
      workerId: s.workerId,
      resumeAt: new Date(s.resumeAt).toISOString(),
      remainingMs: Math.max(0, s.resumeAt - Date.now()),
    }));
  }

  _logSize(name) {
    try { return fs.statSync(path.join(this.logsDir, name)).size; } catch { return 0; }
  }

  _shardState(shardId) {
    try {
      const o = JSON.parse(fs.readFileSync(
        path.join(this.runLiveDir, 'central', 'world', 'data', 'distributed-sky', 'central-state.json'), 'utf8'));
      if (!o || !Array.isArray(o.shards)) return undefined;
      const s = o.shards.find((x) => x && x.shard && x.shard.shardId === shardId);
      return s ? s.state : undefined;
    } catch { return undefined; }
  }

  _shardRevision(shardId) {
    try {
      const o = JSON.parse(fs.readFileSync(
        path.join(this.runLiveDir, 'central', 'world', 'data', 'distributed-sky', 'central-state.json'), 'utf8'));
      if (!o || !Array.isArray(o.shards)) return undefined;
      const s = o.shards.find((x) => x && x.shard && x.shard.shardId === shardId);
      return s ? Number(s.stateRevision) : undefined;
    } catch { return undefined; }
  }
}

function runScript(script, args = [], { cwd, timeoutMs = 600000 } = {}) {
  return new Promise((resolve) => {
    let done = false;
    let output = '';
    const keep = (chunk) => {
      output += chunk.toString('utf8');
      if (output.length > 24000) output = output.slice(output.length - 24000);
    };
    let child;
    try {
      child = cp.spawn('bash', [script, ...args], {
        cwd,
        stdio: ['ignore', 'pipe', 'pipe'],
        detached: false,
        windowsHide: true,
      });
    } catch (e) {
      return resolve({ ok: false, error: 'spawn failed: ' + ((e && e.message) || String(e)) });
    }
    const finish = (result) => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      resolve(result);
    };
    const timer = setTimeout(() => {
      try { child.kill('SIGTERM'); } catch { /* ignore */ }
      finish({ ok: false, error: `script timed out after ${Math.floor(timeoutMs / 1000)}s`, output });
    }, timeoutMs);
    child.stdout.on('data', keep);
    child.stderr.on('data', keep);
    child.on('error', (e) => finish({ ok: false, error: 'script failed: ' + e.message, output }));
    child.on('exit', (code, signal) => {
      if (code === 0) finish({ ok: true, output });
      else finish({ ok: false, error: `script exit ${code}${signal ? ` signal ${signal}` : ''}`, output });
    });
  });
}

function sleep(ms) { return new Promise((r) => setTimeout(r, ms)); }
