// DistributedSky Edge Control Center — frontend. No external libs, offline.
const $ = (s) => document.querySelector(s);
const $$ = (s) => Array.from(document.querySelectorAll(s));
const WORKERS = ['worker-a', 'worker-b', 'worker-c'];
const SHARD_OF = { 'worker-a': 'shard-a', 'worker-b': 'shard-b', 'worker-c': 'shard-c' };
const NO_DATA = '暂无数据';

const tokenInput = $('#token');
const authState = $('#auth-state');
tokenInput.value = localStorage.getItem('dsky_token') || '';
tokenInput.addEventListener('change', () => {
  localStorage.setItem('dsky_token', tokenInput.value.trim());
  updateAuthState();
});
function getToken() { return (tokenInput.value || '').trim(); }
function updateAuthState(ok) {
  if (ok === true) authState.textContent = '已鉴权', authState.style.color = 'var(--green)';
  else if (ok === false) authState.textContent = '鉴权失败', authState.style.color = 'var(--red)';
  else authState.textContent = getToken() ? 'Token 已填' : '未鉴权', authState.style.color = 'var(--mut)';
}

function stateColor(state) {
  if (state === 'LEASED' || state === 'COMMITTING') return getCSS('--green');
  if (state === 'FROZEN' || state === 'PAUSED') return getCSS('--yellow');
  if (state === 'FAILED') return getCSS('--red');
  if (state === 'REGISTERED') return getCSS('--blue');
  return getCSS('--mut');
}
function getCSS(v) { return getComputedStyle(document.documentElement).getPropertyValue(v).trim(); }

// ---- SSE ---------------------------------------------------------------------
let sse = null;
function connectSSE() {
  $('#foot-status').textContent = '正在连接…';
  try { sse && sse.close(); } catch {}
  sse = new EventSource('/events');
  sse.addEventListener('hello', () => { $('#foot-status').textContent = '已连接'; $('#foot-status').className = 'ok'; });
  sse.onmessage = (e) => {
    try { render(JSON.parse(e.data)); } catch (err) { console.error(err); }
  };
  sse.onerror = () => {
    $('#foot-status').textContent = '连接断开，2s 后重连';
    $('#foot-status').className = 'err';
    try { sse.close(); } catch {}
    setTimeout(connectSSE, 2000);
  };
}

// ---- Render ------------------------------------------------------------------
function render(snap) {
  renderKpis(snap);
  renderTopology(snap);
  renderCards(snap);
  renderTimeline(snap);
}

function renderKpis(s) {
  const c = s.central || {};
  set('kpi-central', c.online ? '在线' : '离线', c.online ? 'good' : 'bad');
  set('kpi-world', c.worldId === NO_DATA ? NO_DATA : String(c.worldId).slice(0, 8) + '…');
  set('kpi-game', c.gamePort || NO_DATA);
  set('kpi-mtls', c.mtlsPort || NO_DATA);
  set('kpi-workers', `${s.totals.workersOnline}/3`, s.totals.workersOnline === 3 ? 'good' : (s.totals.workersOnline === 0 ? 'bad' : 'warn'));
  set('kpi-tps', s.totals.totalTps != null ? Number(s.totals.totalTps).toFixed(1) : NO_DATA);
  set('kpi-frames', s.totals.totalFramesPerSec != null ? Number(s.totals.totalFramesPerSec).toFixed(1) + ' fps' : NO_DATA);
  set('kpi-players', s.totals.onlinePlayers != null ? s.totals.onlinePlayers : NO_DATA);
  set('kpi-alerts', s.totals.alerts != null ? s.totals.alerts : NO_DATA, s.totals.alerts > 0 ? 'warn' : '');
}

function set(id, text, cls) {
  const el = $('#' + id); if (!el) return;
  el.textContent = text;
  el.className = 'kpi-val' + (cls ? ' ' + cls : '');
}

function renderTopology(s) {
  const topo = $('#topo');
  const cw = s.workers || {};
  const cx = 450, cy = 130;
  const positions = { 'worker-a': [150, 380], 'worker-b': [450, 380], 'worker-c': [750, 380] };
  let parts = [];
  // links
  for (const w of WORKERS) {
    const [wx, wy] = positions[w];
    const info = cw[w] || {};
    const color = stateColor(info.shardState);
    const fps = Math.max(0, Number(info.framesPerSec) || 0);
    // dash animation duration: faster frames → shorter duration. 0 → pause.
    const dur = fps > 0 ? Math.max(0.4, 6 / Math.max(0.1, fps)).toFixed(2) + 's' : '0s';
    const play = fps > 0 ? 'running' : 'paused';
    parts.push(`<line x1="${cx}" y1="${cy}" x2="${wx}" y2="${wy - 36}" stroke="${color}" stroke-width="3" stroke-linecap="round" stroke-dasharray="7 9" style="animation:dash ${dur} linear infinite; animation-play-state:${play}" class="flow" data-worker="${w}"/>`);
  }
  // central node
  parts.push(`
    <g class="node">
      <circle cx="${cx}" cy="${cy}" r="46" fill="#0a1424" stroke="${s.central && s.central.online ? getCSS('--accent') : getCSS('--red')}" stroke-width="3"/>
      <text x="${cx}" y="${cy - 6}" text-anchor="middle" fill="#d6e2f5" font-size="15" font-weight="600">Central</text>
      <text x="${cx}" y="${cy + 12}" text-anchor="middle" fill="${s.central && s.central.online ? getCSS('--green') : getCSS('--red')}" font-size="11">${s.central && s.central.online ? 'ONLINE' : 'OFFLINE'}</text>
    </g>`);
  // worker nodes
  for (const w of WORKERS) {
    const [wx, wy] = positions[w];
    const info = cw[w] || {};
    const color = stateColor(info.shardState);
    const label = SHARD_OF[w];
    const tps = Number(info.tps) || 0;
    const online = info.online;
    parts.push(`
      <g class="node" data-worker="${w}">
        <rect x="${wx - 64}" y="${wy - 36}" width="128" height="72" rx="10" fill="#0a1424" stroke="${online ? color : getCSS('--mut')}" stroke-width="2.5"/>
        <text x="${wx}" y="${wy - 14}" text-anchor="middle" fill="#d6e2f5" font-size="13" font-weight="600">${label}</text>
        <text x="${wx}" y="${wy + 4}" text-anchor="middle" fill="${online ? getCSS('--green') : getCSS('--red')}" font-size="10">${w}</text>
        <text x="${wx}" y="${wy + 22}" text-anchor="middle" fill="${color}" font-size="10">TPS ${tps.toFixed(1)}</text>
      </g>`);
  }
  topo.innerHTML = `<style>@keyframes dash{to{stroke-dashoffset:-160}}</style>` + parts.join('');
}

function renderCards(s) {
  const wrap = $('#cards');
  const html = WORKERS.map((w) => cardHtml(w, (s.workers || {})[w] || {})).join('');
  wrap.innerHTML = html;
  for (const w of WORKERS) wireCard(w);
  for (const w of WORKERS) drawMiniCharts(w, (s.workers || {})[w] || {});
}

function cardHtml(w, info) {
  const shard = SHARD_OF[w];
  const state = info.shardState || '暂无数据';
  const safe = (v) => (v === undefined || v === null || v === NO_DATA) ? NO_DATA : v;
  const err = info.lastError && info.lastError !== NO_DATA
    ? `<div class="err" title="${escape(info.lastError)}">${escape(info.lastError)}</div>` : '';
  return `<div class="card left-edge shard-state-${state}" data-worker="${w}">
    <div class="card-head">
      <div class="card-title">${shard} · ${w}</div>
      <div class="card-state ${state}">${state}</div>
    </div>
    <div class="grid">
      <div class="m"><b>PID</b><span>${safe(info.pid)}</span></div>
      <div class="m"><b>状态</b><span class="${info.online ? 'good' : 'bad'}">${info.online ? '在线' : '离线'}</span></div>
      <div class="m"><b>运行时长</b><span>${safe(info.uptimeText)}</span></div>
      <div class="m"><b>玩家</b><span>${safe(info.player)}</span></div>
      <div class="m"><b>stateRevision</b><span>${safe(info.stateRevision)}</span></div>
      <div class="m"><b>durableRevision</b><span>${safe(info.durableRevision)}</span></div>
      <div class="m"><b>持久化延迟</b><span class="${lagClass(info.durabilityLag)}">${safe(info.durabilityLag)}</span></div>
      <div class="m"><b>committedTick</b><span>${safe(info.committedTick)}</span></div>
      <div class="m"><b>逻辑 TPS</b><span class="${tpsClass(info.tps)}">${fmt(info.tps)} / 20</span></div>
      <div class="m"><b>提交帧/s</b><span>${fmt(info.framesPerSec)}</span></div>
      <div class="m"><b>payload 吞吐</b><span>${fmtBytes(info.payloadBytesPerSec)}/s</span></div>
      <div class="m"><b>最近一帧</b><span>${safe(info.lastFrameAt)}</span></div>
      <div class="m"><b>租约剩余</b><span>${safe(info.leaseRemainingSec)}</span></div>
      <div class="m"><b>CPU</b><span>${Pct(info.cpu)}</span></div>
      <div class="m"><b>RSS</b><span>${fmtBytes(info.rss)}</span></div>
      <div class="m"><b>Journal 大小</b><span>${fmtBytes(info.journalBytes)}</span></div>
    </div>
    <div class="mini-charts">
      <div class="mini-chart"><b>TPS 60s</b><canvas data-w="${w}" data-k="tps"></canvas></div>
      <div class="mini-chart"><b>CPU 60s</b><canvas data-w="${w}" data-k="cpu"></canvas></div>
      <div class="mini-chart"><b>RSS 60s</b><canvas data-w="${w}" data-k="rss"></canvas></div>
    </div>
    ${err}
    <div class="ctrls">
      <button class="btn" data-act="start">启动</button>
      <button class="btn warn" data-act="stop">优雅停止</button>
      <button class="btn" data-act="restart">重启</button>
      <button class="btn warn" data-act="pause">暂停 SIGSTOP</button>
      <button class="btn" data-act="resume">恢复 SIGCONT</button>
      <button class="btn" data-act="events">查看关键事件</button>
    </div>
  </div>`;
}

function lagClass(v) {
  if (v === NO_DATA || v == null) return '';
  const n = Number(v);
  if (!Number.isFinite(n)) return '';
  if (n === 0) return 'good';
  if (n <= 5) return 'warn';
  return 'bad';
}
function tpsClass(v) {
  const n = Number(v);
  if (!Number.isFinite(n) || n === 0) return 'bad';
  if (n >= 19) return 'good';
  if (n >= 10) return 'warn';
  return 'bad';
}
function fmt(v) { const n = Number(v); if (!Number.isFinite(n)) return NO_DATA; return n.toFixed(1); }
function Pct(v) { const n = Number(v); if (!Number.isFinite(n)) return NO_DATA; return n.toFixed(1) + '%'; }
function fmtBytes(v) {
  const n = Number(v); if (!Number.isFinite(n) || n < 0) return NO_DATA;
  if (n === 0) return '0';
  const u = ['B', 'KB', 'MB', 'GB', 'TB'];
  let i = 0; let x = n;
  while (x >= 1024 && i < u.length - 1) { x /= 1024; i++; }
  return x.toFixed(i === 0 ? 0 : 1) + ' ' + u[i];
}
function escape(s) { return String(s).replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c])); }

function drawMiniCharts(w, info) {
  const hist = info.history || {};
  for (const k of ['tps', 'cpu', 'rss']) {
    const cv = document.querySelector(`canvas[data-w="${w}"][data-k="${k}"]`);
    if (!cv) continue;
    const arr = hist[k] || [];
    drawSpark(cv, arr, k === 'tps' ? '--green' : k === 'cpu' ? '--blue' : '--yellow',
      k === 'tps' ? 0 : undefined, k === 'tps' ? 20 : undefined);
  }
}
function drawSpark(canvas, arr, colorVar, min, max) {
  const ctx = canvas.getContext('2d');
  const W = canvas.width = canvas.clientWidth * devicePixelRatio;
  const H = canvas.height = canvas.clientHeight * devicePixelRatio;
  ctx.clearRect(0, 0, W, H);
  if (!arr.length) {
    ctx.fillStyle = getCSS('--mut'); ctx.font = `${10 * devicePixelRatio}px ui-monospace`;
    ctx.fillText('暂无数据', 6 * devicePixelRatio, H / 2);
    return;
  }
  let lo = (min != null) ? min : Math.min(...arr);
  let hi = (max != null) ? max : Math.max(...arr);
  if (hi === lo) hi = lo + 1;
  ctx.strokeStyle = getCSS(colorVar); ctx.lineWidth = 1.5 * devicePixelRatio;
  ctx.beginPath();
  arr.forEach((v, i) => {
    const x = (i / Math.max(1, arr.length - 1)) * W;
    const y = H - ((v - lo) / (hi - lo)) * (H - 2) - 1;
    i === 0 ? ctx.moveTo(x, y) : ctx.lineTo(x, y);
  });
  ctx.stroke();
}

function renderTimeline(s) {
  const ul = $('#timeline');
  const evs = s.events || [];
  ul.innerHTML = evs.slice(0, 30).map(evLine).join('') || '<li class="t">暂无关键事件</li>';
}
function evLine(e) {
  const label = EV_LABELS[e.kind] || e.kind;
  const cls = e.kind === 'alert' ? (e.severity === 'error' ? 'error' : 'warn') : '';
  const tag = e.kind === 'alert' ? `<span class="ev-tag ${e.severity}">告警</span>`
    : e.kind === 'lease_grant' || e.kind === 'lease_expire' ? `<span class="ev-tag">租约</span>` : '';
  const detail = describe(e);
  return `<li class="${cls}"><span class="t">${fmtTime(e.at)}</span>${tag}<span>${label} · ${detail}</span></li>`;
}
const EV_LABELS = {
  player_login: '玩家登录', player_join: '玩家进入游戏', player_disconnect: '玩家断开',
  player_visit: '切岛', player_release: '玩家释放',
  worker_connect: 'Worker 连接', worker_disconnect: 'Worker 断开',
  lease_grant: '租约发放', lease_expire: '租约过期',
  durable_batch: '持久化批次', alert: '系统告警',
};
function describe(e) {
  switch (e.kind) {
    case 'player_login': case 'player_join': return e.player || '';
    case 'player_disconnect': return e.player || '';
    case 'player_release': return e.shardId ? `${e.shardId}${e.player ? ' ← ' + e.player : ''}${e.epoch != null ? ' epoch=' + e.epoch : ''}` : '';
    case 'player_visit': return `${e.shardId || ''}${e.player ? ' ← ' + e.player : ''}`;
    case 'worker_connect': case 'worker_disconnect': return e.workerId || '';
    case 'lease_grant': return `${e.shardId} → ${e.workerId} rev=${e.revision} fence=${e.fence}`;
    case 'lease_expire': return `${e.shardId} ← ${e.workerId} fence=${e.fence}`;
    case 'durable_batch': return e.line || '';
    case 'alert': return (e.line || '').slice(0, 120);
    default: return '';
  }
}
function fmtTime(iso) {
  if (!iso) return '';
  const d = new Date(iso);
  if (isNaN(d)) return '';
  return d.toLocaleTimeString('zh-CN', { hour12: false });
}

// ---- Controls ----------------------------------------------------------------
async function postControl(workerId, action, duration) {
  const token = getToken();
  if (!token) { alert('请先在右上角粘贴 DSKY_DASHBOARD_TOKEN'); updateAuthState(false); return { ok: false }; }
  const body = { workerId, action };
  if (action === 'pause' && duration != null) body.duration = duration;
  let r;
  try {
    r = await fetch('/api/control', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Dsky-Token': token },
      body: JSON.stringify(body),
    });
  } catch (e) {
    return { ok: false, error: '网络错误: ' + e.message };
  }
  let j = null; try { j = await r.json(); } catch { /* ignore */ }
  updateAuthState(r.status !== 403);
  return Object.assign({ ok: r.ok, status: r.status }, j || {});
}

async function postGlobalControl(action) {
  const token = getToken();
  if (!token) { alert('请先在右上角粘贴 DSKY_DASHBOARD_TOKEN'); updateAuthState(false); return { ok: false }; }
  let r;
  try {
    r = await fetch('/api/control-all', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Dsky-Token': token },
      body: JSON.stringify({ action }),
    });
  } catch (e) {
    return { ok: false, error: '网络错误: ' + e.message };
  }
  let j = null; try { j = await r.json(); } catch { /* ignore */ }
  updateAuthState(r.status !== 403);
  return Object.assign({ ok: r.ok, status: r.status }, j || {});
}

function wireCard(w) {
  const card = document.querySelector(`.card[data-worker="${w}"]`);
  if (!card) return;
  card.querySelectorAll('button[data-act]').forEach((b) => {
    b.addEventListener('click', async () => {
      const act = b.dataset.act;
      if (act === 'events') { showEvents(w); return; }
      if (act === 'pause') {
        const d = prompt(`暂停 ${w} 多少秒？(1-8)`, '5');
        if (d == null) return;
        const n = Math.max(1, Math.min(8, Math.floor(Number(d) || 5)));
        const r = await postControl(w, 'pause', n);
        if (r.ok) pollCountdown(w);
        else toast(`${w} 暂停失败: ${r.error || r.status}`);
        return;
      }
      if (!confirm(`${actLabel(act)} ${w} ?`)) return;
      b.disabled = true;
      const r = await postControl(w, act);
      b.disabled = false;
      if (r.ok) toast(`${w} ${actLabel(act)} 已发出` + (r.frameId ? `（首帧 ${String(r.frameId).slice(0, 8)}…）` : ''));
      else toast(`${w} ${actLabel(act)} 失败: ${r.error || r.status}`, true);
    });
  });
}
function actLabel(a) { return { start: '启动', stop: '停止', restart: '重启', pause: '暂停', resume: '恢复' }[a] || a; }

$('#restart-all').addEventListener('click', async () => {
  const msg = '全体重启会依次停止 worker-a/b/c，停止 Central，然后重新启动 Central 和全部 Worker。继续？';
  if (!confirm(msg)) return;
  const b = $('#restart-all');
  b.disabled = true;
  b.textContent = '全体重启中…';
  const r = await postGlobalControl('restart-all');
  b.disabled = false;
  b.textContent = '全体重启';
  if (r.ok) {
    const secs = r.elapsedMs ? Math.round(r.elapsedMs / 1000) : null;
    toast(`全体重启完成${secs != null ? `（${secs}s）` : ''}`);
  } else {
    toast(`全体重启失败: ${r.error || r.status}`, true);
  }
});

async function showEvents(w) {
  let r;
  try { r = await fetch(`/api/events?workerId=${encodeURIComponent(w)}`); } catch { return; }
  const j = await r.json().catch(() => ({ events: [] }));
  const lines = (j.events || []).map(evLine).join('');
  alert(`${w} 最近关键事件：\n\n${(j.events || []).map((e) => `[${fmtTime(e.at)}] ${EV_LABELS[e.kind] || e.kind} ${describe(e)}`).slice(0, 20).join('\n') || '暂无事件'}`);
}

// ---- Fault isolation demo ----------------------------------------------------
$('#demo-run').addEventListener('click', async () => {
  const w = $('#demo-worker').value;
  const d = Math.max(1, Math.min(8, Math.floor(Number($('#demo-seconds').value) || 5)));
  $('#demo-run').disabled = true;
  const r = await postControl(w, 'pause', d);
  $('#demo-run').disabled = false;
  if (r.ok) { pollCountdown(w); $('#countdown').textContent = `已暂停 ${w}，${d}s 后自动恢复`; }
  else { $('#countdown').textContent = `失败: ${r.error || r.status}`; }
});

let countdownTimer = null;
function pollCountdown(workerId) {
  if (countdownTimer) clearInterval(countdownTimer);
  const tick = async () => {
    let r; try { r = await fetch('/api/schedules'); } catch { return; }
    const j = await r.json().catch(() => ({ schedules: [] }));
    const mine = (j.schedules || []).find((s) => s.workerId === workerId);
    if (!mine) { $('#countdown').textContent = `${workerId} 已恢复`; clearInterval(countdownTimer); countdownTimer = null; setTimeout(() => { $('#countdown').textContent = ''; }, 3000); return; }
    const secs = Math.max(0, Math.ceil(mine.remainingMs / 1000));
    $('#countdown').textContent = `${workerId} 暂停恢复倒计时：${secs}s`;
  };
  tick();
  countdownTimer = setInterval(tick, 500);
}

// ---- toast -------------------------------------------------------------------
let toastTimer = null;
function toast(msg, err) {
  let el = $('#toast');
  if (!el) { el = document.createElement('div'); el.id = 'toast'; document.body.appendChild(el); }
  el.textContent = msg;
  el.style.cssText = `position:fixed;right:18px;bottom:42px;background:${err ? '#3a0c12' : '#0e2438'};color:${err ? '#ff8a96' : '#9ee6da'};border:1px solid ${err ? '#ff5b6e' : '#39d9c4'};padding:8px 14px;border-radius:8px;font-size:13px;z-index:50;box-shadow:0 4px 18px rgba(0,0,0,.4)`;
  if (toastTimer) clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { el.remove(); }, 3500);
}

updateAuthState();
connectSSE();
// initial status + schedules fetch
fetch('/api/status').then((r) => r.json()).then(render).catch(() => {});
