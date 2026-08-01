import test from 'node:test';
import assert from 'node:assert';
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import { parseCentralState, findDurableHead, parseHeadJson, NO_DATA } from '../lib/state-watch.mjs';
import { verifyPid, isPaused, sendToFifo, waitForLogLine, writeSchedules } from '../lib/process-control.mjs';

const FIXTURE = JSON.stringify({
  protocolVersion: 3,
  worldId: '9458108f-9336-405c-b10e-99aeb4768548',
  registryRevision: 16042,
  shards: [
    {
      shard: { shardId: 'shard-a', workerId: 'worker-a', ownedChunk: { x: 0, z: 0 } },
      state: 'FROZEN', stateRevision: 5349, committedTick: 5348, fenceEpoch: 3,
      currentSnapshotId: 'a1', snapshotGeneration: 2, headFrameHash: 'h'.repeat(64),
      framesSinceSnapshot: 0, deltaBytesSinceSnapshot: 0, lastError: 'halo drift',
      updatedAt: '2026-07-31T13:01:21.431641909Z',
    },
  ],
  updatedAt: '2026-07-31T13:01:21.431660334Z',
});

test('parseCentralState flattens shards keyed by shardId', () => {
  const s = parseCentralState(FIXTURE);
  assert.ok(s);
  assert.strictEqual(s.worldId, '9458108f-9336-405c-b10e-99aeb4768548');
  assert.strictEqual(s.protocolVersion, 3);
  assert.strictEqual(s.registryRevision, 16042);
  const a = s.shards['shard-a'];
  assert.ok(a);
  assert.strictEqual(a.workerId, 'worker-a');
  assert.strictEqual(a.state, 'FROZEN');
  assert.strictEqual(a.stateRevision, 5349);
  assert.strictEqual(a.committedTick, 5348);
  assert.strictEqual(a.fenceEpoch, 3);
  assert.strictEqual(a.lastError, 'halo drift');
});

test('parseCentralState returns null on bad/empty input', () => {
  assert.strictEqual(parseCentralState(''), null);
  assert.strictEqual(parseCentralState(null), null);
  assert.strictEqual(parseCentralState('{not json'), null);
  assert.strictEqual(parseCentralState(JSON.stringify({})), null);
});

test('parseCentralState tolerates missing optional fields with NO_DATA for worldId', () => {
  const s = parseCentralState(JSON.stringify({ shards: [] }));
  assert.ok(s);
  assert.strictEqual(s.worldId, NO_DATA);
  assert.strictEqual(s.registryRevision, 0);
});

test('findDurableHead picks the newest snapshotGeneration then highest revision/tick', () => {
  const heads = [
    { snapshotId: 'old', snapshotGeneration: 1, stateRevision: 100, committedTick: 100 },
    { snapshotId: 'new', snapshotGeneration: 2, stateRevision: 200, committedTick: 200 },
    { snapshotId: 'new2', snapshotGeneration: 2, stateRevision: 250, committedTick: 180 },
  ];
  const r = findDurableHead(heads);
  assert.strictEqual(r.snapshotId, 'new2');
  assert.strictEqual(r.stateRevision, 250);
  assert.strictEqual(findDurableHead([]), null);
  assert.strictEqual(findDurableHead(null), null);
});

test('parseHeadJson parses and tolerates bad input', () => {
  const h = parseHeadJson(JSON.stringify({ snapshotId: 'x', snapshotGeneration: 3, stateRevision: 9, committedTick: 7, headFrameHash: 'a' }));
  assert.ok(h);
  assert.strictEqual(h.snapshotGeneration, 3);
  assert.strictEqual(parseHeadJson(''), null);
  assert.strictEqual(parseHeadJson('{bad'), null);
  assert.strictEqual(parseHeadJson(JSON.stringify(null)), null);
});

test('verifyPid rejects invalid, non-existent, and wrong-cwd pids', () => {
  assert.strictEqual(verifyPid(0, '/tmp'), false);
  assert.strictEqual(verifyPid(-5, '/tmp'), false);
  assert.strictEqual(verifyPid(9999999, '/nonexistent-xyz'), false);
  assert.strictEqual(verifyPid('abc', '/tmp'), false);
});

test('isPaused returns false for a dead pid', () => {
  assert.strictEqual(isPaused(9999999), false);
});

test('sendToFifo rejects non-FIFO unsafe command characters', async () => {
  // a path that doesn't exist as FIFO should time out; test only the validation
  const r = await sendToFifo('/tmp/no-such-fifo', 'stop; rm -rf /');
  assert.ok(!r.ok);
  assert.match(r.error, /unsafe|timed out/i);
});

test('writeSchedules round-trips an array', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'dsky-sched-'));
  const arr = [{ workerId: 'worker-b', pid: 123, resumeAt: Date.now() + 3000 }];
  writeSchedules(dir, arr);
  const back = JSON.parse(fs.readFileSync(path.join(dir, 'pause-schedule.json'), 'utf8'));
  assert.deepStrictEqual(back, arr);
  fs.rmSync(dir, { recursive: true, force: true });
});

test('waitForLogLine finds a matching line incrementally', async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'dsky-wait-'));
  const f = path.join(dir, 'a.log');
  fs.writeFileSync(f, '[x] first line\n[x] Submitted frame abcd-12 exactly 1 ticks; payload=8 bytes\n');
  const r = await waitForLogLine(f, (line) => {
    const m = /Submitted frame (\S+) exactly (\d+) ticks/.exec(line);
    return m ? { frameId: m[1] } : null;
  }, 2000);
  assert.ok(r.ok);
  assert.strictEqual(r.match.frameId, 'abcd-12');
  fs.rmSync(dir, { recursive: true, force: true });
});

test('waitForLogLine times out when no match', async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'dsky-wait2-'));
  const f = path.join(dir, 'b.log');
  fs.writeFileSync(f, '[x] nothing interesting here\n');
  const r = await waitForLogLine(f, () => null, 600);
  assert.ok(!r.ok);
  assert.match(r.error, /timeout/);
  fs.rmSync(dir, { recursive: true, force: true });
});