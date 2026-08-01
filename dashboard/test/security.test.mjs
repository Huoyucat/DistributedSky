import test from 'node:test';
import assert from 'node:assert';
import {
  WORKER_IDS, SHARD_OF, WORKER_OF, ACTIONS, GLOBAL_ACTIONS,
  safeEqualToken, isValidWorker, isValidAction, isValidGlobalAction,
  extractToken, validateControl, validateGlobalControl,
} from '../lib/security.mjs';

test('whitelists are frozen and complete', () => {
  assert.deepStrictEqual([...WORKER_IDS], ['worker-a', 'worker-b', 'worker-c']);
  assert.strictEqual(SHARD_OF['worker-a'], 'shard-a');
  assert.strictEqual(WORKER_OF['shard-c'], 'worker-c');
  assert.deepStrictEqual([...ACTIONS], ['start', 'stop', 'restart', 'pause', 'resume']);
  assert.deepStrictEqual([...GLOBAL_ACTIONS], ['restart-all']);
});

test('safeEqualToken is constant-time and rejects length differences', () => {
  assert.ok(safeEqualToken('abc', 'abc'));
  assert.ok(!safeEqualToken('abc', 'abcd'));
  assert.ok(!safeEqualToken('abc', 'abd'));
  assert.ok(!safeEqualToken('', ''));
  assert.ok(!safeEqualToken('x', ''));
  assert.ok(!safeEqualToken(null, 'x'));
});

test('isValidWorker / isValidAction reject foreign values', () => {
  assert.ok(isValidWorker('worker-a'));
  assert.ok(!isValidWorker('worker-x'));
  assert.ok(!isValidWorker(''));
  assert.ok(!isValidWorker(123));
  assert.ok(isValidAction('restart'));
  assert.ok(!isValidAction('kill'));
  assert.ok(!isValidAction('rm -rf'));
  assert.ok(isValidGlobalAction('restart-all'));
  assert.ok(!isValidGlobalAction('restart'));
});

function req(url, headers = {}) { return { url, headers }; }

test('extractToken reads header, bearer, and query', () => {
  assert.strictEqual(extractToken(req('/', { 'x-dsky-token': 't1' })), 't1');
  assert.strictEqual(extractToken(req('/', { authorization: 'Bearer t2' })), 't2');
  assert.strictEqual(extractToken(req('/api/control?token=t3')), 't3');
  assert.strictEqual(extractToken(req('/', {})), null);
});

function control(opts) {
  return validateControl({
    body: opts.body,
    expectedToken: opts.token || 'SECRET',
    req: req(opts.url || '/api/control', opts.headers || {}),
  });
}

test('validateControl: valid start', () => {
  const r = control({ body: { workerId: 'worker-a', action: 'start' }, headers: { 'x-dsky-token': 'SECRET' } });
  assert.ok(r.ok);
  assert.strictEqual(r.workerId, 'worker-a');
  assert.strictEqual(r.action, 'start');
  assert.strictEqual(r.duration, 5);
});

test('validateControl: forbids missing/invalid token => 403', () => {
  let r = control({ body: { workerId: 'worker-a', action: 'stop' }, headers: {} });
  assert.strictEqual(r.status, 403);
  r = control({ body: { workerId: 'worker-a', action: 'stop' }, token: 'OTHER', headers: { 'x-dsky-token': 'SECRET' } });
  assert.strictEqual(r.status, 403);
});

test('validateControl: rejects invalid workerId => 400', () => {
  const r = control({ body: { workerId: 'worker-x', action: 'stop' }, headers: { 'x-dsky-token': 'SECRET' } });
  assert.ok(!r.ok);
  assert.strictEqual(r.status, 400);
  assert.match(r.error, /workerId/);
});

test('validateControl: rejects invalid action => 400', () => {
  const r = control({ body: { workerId: 'worker-a', action: 'kill' }, headers: { 'x-dsky-token': 'SECRET' } });
  assert.ok(!r.ok);
  assert.strictEqual(r.status, 400);
});

test('validateControl: pause duration bounds 1..8', () => {
  let r = control({ body: { workerId: 'worker-b', action: 'pause', duration: 5 }, headers: { 'x-dsky-token': 'SECRET' } });
  assert.ok(r.ok);
  assert.strictEqual(r.duration, 5);
  r = control({ body: { workerId: 'worker-b', action: 'pause', duration: 9 }, headers: { 'x-dsky-token': 'SECRET' } });
  assert.strictEqual(r.status, 400);
  r = control({ body: { workerId: 'worker-b', action: 'pause', duration: 0 }, headers: { 'x-dsky-token': 'SECRET' } });
  assert.strictEqual(r.status, 400);
  r = control({ body: { workerId: 'worker-b', action: 'pause', duration: 8 }, headers: { 'x-dsky-token': 'SECRET' } });
  assert.ok(r.ok);
});

test('validateControl: defaults pause duration to 5 when absent', () => {
  const r = control({ body: { workerId: 'worker-c', action: 'pause' }, headers: { 'x-dsky-token': 'SECRET' } });
  assert.ok(r.ok);
  assert.strictEqual(r.duration, 5);
});

test('validateControl: malformed JSON body => 400', () => {
  const r = validateControl({ body: '{not json', expectedToken: 'SECRET', req: req('/api/control', { 'x-dsky-token': 'SECRET' }) });
  assert.strictEqual(r.status, 400);
});

test('validateGlobalControl: valid restart-all', () => {
  const r = validateGlobalControl({
    body: { action: 'restart-all' },
    expectedToken: 'SECRET',
    req: req('/api/control-all', { 'x-dsky-token': 'SECRET' }),
  });
  assert.ok(r.ok);
  assert.strictEqual(r.action, 'restart-all');
});

test('validateGlobalControl: rejects worker actions and invalid token', () => {
  let r = validateGlobalControl({
    body: { action: 'restart' },
    expectedToken: 'SECRET',
    req: req('/api/control-all', { 'x-dsky-token': 'SECRET' }),
  });
  assert.strictEqual(r.status, 400);
  r = validateGlobalControl({
    body: { action: 'restart-all' },
    expectedToken: 'SECRET',
    req: req('/api/control-all', { 'x-dsky-token': 'BAD' }),
  });
  assert.strictEqual(r.status, 403);
});
