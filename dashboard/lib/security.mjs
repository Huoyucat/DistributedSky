import crypto from 'node:crypto';

// Constants — strict whitelists. Never accept values outside these sets.
export const WORKER_IDS = Object.freeze(['worker-a', 'worker-b', 'worker-c']);
export const SHARD_OF = Object.freeze({
  'worker-a': 'shard-a',
  'worker-b': 'shard-b',
  'worker-c': 'shard-c',
});
export const WORKER_OF = Object.freeze({
  'shard-a': 'worker-a',
  'shard-b': 'worker-b',
  'shard-c': 'worker-c',
});
export const ACTIONS = Object.freeze(['start', 'stop', 'restart', 'pause', 'resume']);
export const GLOBAL_ACTIONS = Object.freeze(['restart-all']);
export const MIN_PAUSE_SECONDS = 1;
export const MAX_PAUSE_SECONDS = 8;
export const DEFAULT_PAUSE_SECONDS = 5;

// Constant-time string equality. Returns false if lengths differ.
export function safeEqualToken(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string') return false;
  const aBuf = Buffer.from(a, 'utf8');
  const bBuf = Buffer.from(b, 'utf8');
  if (aBuf.length !== bBuf.length) {
    crypto.timingSafeEqual(aBuf, aBuf);
    return false;
  }
  if (aBuf.length === 0) return false;
  return crypto.timingSafeEqual(aBuf, bBuf);
}

export function isValidWorker(id) {
  return typeof id === 'string' && WORKER_IDS.includes(id);
}

export function isValidAction(a) {
  return typeof a === 'string' && ACTIONS.includes(a);
}

export function isValidGlobalAction(a) {
  return typeof a === 'string' && GLOBAL_ACTIONS.includes(a);
}

const TOKEN_HEADER = 'x-dsky-token';

export function extractToken(req) {
  const headers = req.headers || {};
  const fromHeader = headers[TOKEN_HEADER];
  if (typeof fromHeader === 'string' && fromHeader.length > 0) return fromHeader;
  if (headers.authorization && typeof headers.authorization === 'string') {
    const lower = headers.authorization.toLowerCase();
    if (lower.startsWith('bearer ')) {
      const v = headers.authorization.slice(7).trim();
      if (v.length > 0) return v;
    }
  }
  try {
    const u = new URL(req.url, 'http://localhost');
    const q = u.searchParams.get('token');
    if (typeof q === 'string' && q.length > 0) return q;
  } catch {
    /* ignore */
  }
  return null;
}

// Returns { ok: true, workerId, action, duration } or { ok: false, status, error }.
export function validateControl({ body, expectedToken, req }) {
  const token = extractToken(req);
  if (!expectedToken || !safeEqualToken(token || '', expectedToken)) {
    return { ok: false, status: 403, error: 'forbidden: invalid or missing token' };
  }
  let payload = null;
  if (body && typeof body === 'object') {
    payload = body;
  } else if (typeof body === 'string' && body.length > 0) {
    try {
      payload = JSON.parse(body);
    } catch {
      return { ok: false, status: 400, error: 'invalid json body' };
    }
  } else {
    payload = {};
  }
  if (!payload || typeof payload !== 'object') {
    return { ok: false, status: 400, error: 'invalid body' };
  }
  const workerId = payload.workerId;
  const action = payload.action;
  if (!isValidWorker(workerId)) {
    return { ok: false, status: 400, error: 'invalid workerId' };
  }
  if (!isValidAction(action)) {
    return { ok: false, status: 400, error: 'invalid action' };
  }
  let duration = DEFAULT_PAUSE_SECONDS;
  if (action === 'pause') {
    const raw = payload.duration;
    const parsed = Number(raw);
    if (Number.isFinite(parsed)) {
      const d = Math.floor(parsed);
      if (d < MIN_PAUSE_SECONDS || d > MAX_PAUSE_SECONDS) {
        return {
          ok: false,
          status: 400,
          error: `duration must be ${MIN_PAUSE_SECONDS}..${MAX_PAUSE_SECONDS}`,
        };
      }
      duration = d;
    }
  }
  return { ok: true, workerId, action, duration };
}

// Returns { ok: true, action } or { ok: false, status, error }.
export function validateGlobalControl({ body, expectedToken, req }) {
  const token = extractToken(req);
  if (!expectedToken || !safeEqualToken(token || '', expectedToken)) {
    return { ok: false, status: 403, error: 'forbidden: invalid or missing token' };
  }
  let payload = null;
  if (body && typeof body === 'object') {
    payload = body;
  } else if (typeof body === 'string' && body.length > 0) {
    try {
      payload = JSON.parse(body);
    } catch {
      return { ok: false, status: 400, error: 'invalid json body' };
    }
  } else {
    payload = {};
  }
  if (!payload || typeof payload !== 'object') {
    return { ok: false, status: 400, error: 'invalid body' };
  }
  const action = payload.action;
  if (!isValidGlobalAction(action)) {
    return { ok: false, status: 400, error: 'invalid global action' };
  }
  return { ok: true, action };
}
