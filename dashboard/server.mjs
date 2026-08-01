#!/usr/bin/env node
// DistributedSky Edge Control Center — standalone dashboard backend.
// Pure Node 22 built-ins; zero npm dependencies. Listens on 0.0.0.0:25542.
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import url from 'node:url';
import crypto from 'node:crypto';
import os from 'node:os';
import { StateWatch } from './lib/state-watch.mjs';
import { ProcessControl } from './lib/process-control.mjs';
import { validateControl, validateGlobalControl, WORKER_IDS, SHARD_OF } from './lib/security.mjs';

const __dirname = path.dirname(url.fileURLToPath(import.meta.url));
const PROJECT_DIR = path.resolve(__dirname, '..');
const RUN_LIVE = path.join(PROJECT_DIR, 'run-live');
const PUBLIC_DIR = path.join(__dirname, 'public');
const STATE_DIR = path.join(__dirname, 'state');
const TOKEN_FILE = path.join(RUN_LIVE, 'secrets', 'dsky-dashboard.token');

const HOST = process.env.DSKY_DASHBOARD_HOST || '0.0.0.0';
const PORT = Number(process.env.DSKY_DASHBOARD_PORT || 25542);

function detectLanAddress() {
  for (const addresses of Object.values(os.networkInterfaces())) {
    for (const address of addresses || []) {
      if (address.family === 'IPv4' && !address.internal) return address.address;
    }
  }
  return HOST === '0.0.0.0' ? '127.0.0.1' : HOST;
}

function clockTicks() {
  try { return Number(fs.readFileSync('/sys/devices/cpu/clk_tck', 'utf8').trim()) || 100; }
  catch { return 100; }
}
const PAGESIZE = os.pageSize ? os.pageSize() : 4096;

function resolveToken() {
  const env = process.env.DSKY_DASHBOARD_TOKEN;
  if (env && env.trim()) return env.trim();
  try {
    const f = fs.readFileSync(TOKEN_FILE, 'utf8').trim();
    if (f) return f;
  } catch { /* not present */ }
  // Auto-generate so `node server.mjs` works standalone.
  const t = crypto.randomBytes(24).toString('hex');
  try {
    fs.mkdirSync(path.dirname(TOKEN_FILE), { recursive: true });
    fs.writeFileSync(TOKEN_FILE, t, { mode: 0o600 });
  } catch (e) { /* secrets dir may be read-only; carry on with in-memory token */ }
  console.warn('[dashboard] 自动生成新 Token 并写入', TOKEN_FILE);
  return t;
}

function ensurePortOrExit() {
  return new Promise((resolve) => {
    const probe = http.createServer(() => {});
    probe.once('error', (e) => {
      if (e.code === 'EADDRINUSE') {
        console.error(`[dashboard] 端口 ${PORT} 已被占用，拒绝启动。`);
        process.exit(1);
      }
      resolve();
    });
    probe.once('listening', () => probe.close(() => resolve()));
    probe.listen(PORT, HOST);
  });
}

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.json': 'application/json; charset=utf-8',
};

function serveStatic(req, res, pathname) {
  let p = pathname;
  if (p === '/' || p === '/index.html') p = '/index.html';
  const safe = path.normalize(p).replace(/^(\.\.[/\\])+/, '');
  const fp = path.join(PUBLIC_DIR, safe);
  if (!fp.startsWith(PUBLIC_DIR)) { res.writeHead(403); res.end('forbidden'); return; }
  try {
    if (!fs.statSync(fp).isFile()) throw new Error('not a file');
  } catch {
    res.writeHead(404); res.end('not found'); return;
  }
  const ext = path.extname(fp).toLowerCase();
  res.writeHead(200, { 'Content-Type': MIME[ext] || 'application/octet-stream' });
  fs.createReadStream(fp).pipe(res);
}

function sendJson(res, status, obj) {
  const body = JSON.stringify(obj);
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
  });
  res.end(body);
}

function readBody(req) {
  return new Promise((resolve) => {
    let buf = '';
    req.on('data', (c) => {
      buf += c;
      if (buf.length > 1 << 20) { req.destroy(); resolve(null); }
    });
    req.on('end', () => resolve(buf));
    req.on('error', () => resolve(null));
  });
}

function fmtUptime(sec) {
  if (!Number.isFinite(sec) || sec <= 0) return '暂无数据';
  const d = Math.floor(sec / 86400);
  const h = Math.floor((sec % 86400) / 3600);
  const m = Math.floor((sec % 3600) / 60);
  const s = Math.floor(sec % 60);
  if (d > 0) return `${d}天${h}时${m}分`;
  if (h > 0) return `${h}时${m}分${s}秒`;
  if (m > 0) return `${m}分${s}秒`;
  return `${s}秒`;
}

function decorate(snap) {
  // Humanize uptime for the frontend without leaking private paths.
  if (snap && snap.central) snap.central.uptimeText = fmtUptime(snap.central.uptime);
  if (snap && snap.workers) for (const w of Object.values(snap.workers)) {
    w.uptimeText = fmtUptime(w.uptime);
    // lastFrameAt stays "暂无数据" unless we track it; keep honest.
  }
  return snap;
}

async function main() {
  await ensurePortOrExit();
  const token = resolveToken();

  if (!fs.existsSync(STATE_DIR)) fs.mkdirSync(STATE_DIR, { recursive: true });
  const state = new StateWatch({
    runLiveDir: RUN_LIVE,
    ports: { game: 25540, mtls: 25541 },
    clockTicksPerSec: clockTicks(),
    pagesize: PAGESIZE,
  });
  state.start();
  const control = new ProcessControl({ projectDir: PROJECT_DIR, stateDir: STATE_DIR });

  const clients = new Set();

  const server = http.createServer(async (req, res) => {
    const u = new URL(req.url, `http://${req.headers.host || 'localhost'}`);
    const p = u.pathname;

    if (p === '/api/status' && req.method === 'GET') {
      return sendJson(res, 200, decorate(state.snapshot()));
    }

    if (p === '/api/events' && req.method === 'GET') {
      const wid = u.searchParams.get('workerId');
      const evs = state.events || [];
      const filtered = (wid && WORKER_IDS.includes(wid))
        ? evs.filter((e) => !e.workerId || e.workerId === wid || e.shardId === SHARD_OF[wid])
        : evs;
      return sendJson(res, 200, { events: filtered.slice(0, 50) });
    }

    if (p === '/api/schedules' && req.method === 'GET') {
      return sendJson(res, 200, { schedules: control.unresolvedSchedules() });
    }

    if (p === '/events' && req.method === 'GET') {
      res.writeHead(200, {
        'Content-Type': 'text/event-stream',
        'Cache-Control': 'no-cache',
        Connection: 'keep-alive',
        'Access-Control-Allow-Origin': '*',
      });
      res.write(`event: hello\ndata: ${JSON.stringify({ ok: true })}\n\n`);
      clients.add(res);
      // push an immediate snapshot so the client doesn't wait 1s.
      res.write(`data: ${JSON.stringify(decorate(state.snapshot()))}\n\n`);
      req.on('close', () => clients.delete(res));
      return;
    }

    if (p === '/api/control' && req.method === 'POST') {
      const body = await readBody(req);
      const v = validateControl({ body, expectedToken: token, req });
      if (!v.ok) return sendJson(res, v.status, { ok: false, error: v.error });
      let result;
      try {
        if (v.action === 'start') result = await control.start(v.workerId);
        else if (v.action === 'stop') result = await control.stop(v.workerId);
        else if (v.action === 'restart') result = await control.restart(v.workerId);
        else if (v.action === 'pause') result = await control.pause(v.workerId, v.duration);
        else if (v.action === 'resume') result = await control.resume(v.workerId);
        else result = { ok: false, error: 'unknown action' };
      } catch (e) {
        result = { ok: false, error: (e && e.message) || String(e) };
      }
      return sendJson(res, result.ok ? 200 : 409, result);
    }

    if (p === '/api/control-all' && req.method === 'POST') {
      const body = await readBody(req);
      const v = validateGlobalControl({ body, expectedToken: token, req });
      if (!v.ok) return sendJson(res, v.status, { ok: false, error: v.error });
      let result;
      try {
        if (v.action === 'restart-all') result = await control.restartAll();
        else result = { ok: false, error: 'unknown global action' };
      } catch (e) {
        result = { ok: false, error: (e && e.message) || String(e) };
      }
      return sendJson(res, result.ok ? 200 : 409, result);
    }

    if (p === '/api/token' && req.method === 'GET') {
      // Tell the frontend whether a token is required (it always is for control).
      return sendJson(res, 200, { required: true });
    }

    if (p.startsWith('/api/')) {
      return sendJson(res, 404, { ok: false, error: 'unknown api' });
    }

    return serveStatic(req, res, p);
  });

  // Broadcast full snapshots to all SSE clients every second.
  const broad = setInterval(() => {
    const snap = JSON.stringify(decorate(state.snapshot()));
    for (const res of clients) {
      try { res.write(`data: ${snap}\n\n`); } catch { clients.delete(res); }
    }
  }, 1000);
  if (broad.unref) broad.unref();

  const shutdown = () => {
    clearInterval(broad);
    state.stop();
    for (const res of clients) { try { res.end(); } catch { /* ignore */ } }
    server.close(() => process.exit(0));
  };
  process.on('SIGINT', shutdown);
  process.on('SIGTERM', shutdown);

  server.listen(PORT, HOST, () => {
    console.error(`[dashboard] DistributedSky Edge Control Center 监听 http://${HOST}:${PORT}`);
    console.error(`[dashboard] Token 位置: ${TOKEN_FILE}`);
    console.error(`[dashboard] 局域网访问: http://${detectLanAddress()}:${PORT}`);
  });
}

main().catch((e) => { console.error(e); process.exit(1); });
