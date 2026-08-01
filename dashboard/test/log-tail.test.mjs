import test from 'node:test';
import assert from 'node:assert';
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import { LogTail, parseWorkerFrameLine, parseWorkerPlayerLine, parseWorkerLine, parseCentralEventLine, parseLogTimestamp } from '../lib/log-tail.mjs';

function tmpFile() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'dsky-tail-'));
  return path.join(dir, 'sample.log');
}

function writeAppend(file, text) {
  fs.appendFileSync(file, text);
}

test('parseWorkerFrameLine extracts frame id, ticks, payload bytes', () => {
  const line = '[21:01:20] [Server thread/INFO] (DistributedSky Worker) [DistributedSky Worker] Submitted frame 5ece1eee-87d9-4dc2-b065-4b5f2ffe6c7f exactly 1 ticks; payload=12563 bytes';
  const ev = parseWorkerFrameLine(line);
  assert.ok(ev);
  assert.strictEqual(ev.kind, 'frame');
  assert.strictEqual(ev.frameId, '5ece1eee-87d9-4dc2-b065-4b5f2ffe6c7f');
  assert.strictEqual(ev.ticks, 1);
  assert.strictEqual(ev.payloadBytes, 12563);
  assert.ok(ev.at);
});

test('parseWorkerFrameLine returns null for unrelated lines', () => {
  assert.strictEqual(parseWorkerFrameLine('something else entirely'), null);
  assert.strictEqual(parseWorkerFrameLine(''), null);
  assert.strictEqual(parseWorkerFrameLine('Submitted frame abc no ticks here'), null);
});

test('parseWorkerPlayerLine detects VirtualPlayer login', () => {
  const line = '[21:25:19] [Server thread/INFO] (Minecraft) TestPlayer[virtual-player] logged in with entity id 1 at (1.5, 101.0, 1.5)';
  const ev = parseWorkerPlayerLine(line);
  assert.ok(ev);
  assert.strictEqual(ev.kind, 'worker_player_join');
  assert.strictEqual(ev.player, 'TestPlayer');
  assert.ok(ev.at);
});

test('parseWorkerPlayerLine returns null for non-virtual lines', () => {
  assert.strictEqual(parseWorkerPlayerLine('[x] TestPlayer joined the game'), null);
  assert.strictEqual(parseWorkerPlayerLine('[x] Submitted frame a exactly 1 ticks; payload=10 bytes'), null);
  assert.strictEqual(parseWorkerPlayerLine(''), null);
});

test('parseWorkerLine combines frame and player parsing', () => {
  const frameLine = '[21:01:20] [Server thread/INFO] (X) Submitted frame aaaaa-1 exactly 1 ticks; payload=10 bytes';
  const playerLine = '[21:25:19] [Server thread/INFO] (Minecraft) TestPlayer[virtual-player] logged in with entity id 1 at (1.5, 101.0, 1.5)';
  const other = '[x] random unrelated line';
  assert.strictEqual(parseWorkerLine(frameLine).kind, 'frame');
  assert.strictEqual(parseWorkerLine(playerLine).kind, 'worker_player_join');
  assert.strictEqual(parseWorkerLine(other), null);
});

test('parseCentralEventLine covers the documented event kinds', () => {
  const cases = [
    ['[20:52:32] [Server thread/INFO] (Minecraft) TestPlayer[/192.0.2.10:60546] logged in with entity id 1 at (1000.5, -63.0, 1000.5)', 'player_login', 'TestPlayer'],
    ['[20:52:33] [Server thread/INFO] (Minecraft) TestPlayer joined the game', 'player_join', 'TestPlayer'],
    ['[20:52:01] [Server thread/INFO] (DistributedSky Central) [DistributedSky Central] Shard shard-a leased to worker-a at revision 1 fence 1', 'lease_grant', null],
    ['[21:01:12] [/INFO] (DistributedSky Central) [DistributedSky Central] Worker disconnected: worker-c', 'worker_disconnect', null],
    ['[21:01:21] [Server thread/ERROR] (DistributedSky Central) [DistributedSky Central] Lease expired: shard=shard-a, worker=worker-a, fence=2', 'lease_expire', null],
    ['[20:52:55] [Server thread/INFO] (DistributedSky Central) [DistributedSky Central] Released player 97a92c8d-... from shard shard-a at ownership epoch 1', 'player_release', null],
  ];
  for (const [line, kind, player] of cases) {
    const ev = parseCentralEventLine(line);
    assert.ok(ev, 'expected event for: ' + line);
    assert.strictEqual(ev.kind, kind, 'kind mismatch for: ' + line);
    if (player) assert.strictEqual(ev.player, player);
  }
});

test('parseCentralEventLine flags ERROR/WARN alerts', () => {
  const ev = parseCentralEventLine('[21:01:21] [Server thread/ERROR] (DistributedSky Worker) [DistributedSky Worker] Failed at stage=end-tick, shard=shard-a');
  assert.ok(ev);
  assert.strictEqual(ev.kind, 'alert');
  assert.strictEqual(ev.severity, 'error');
  assert.strictEqual(parseCentralEventLine('[x] [/WARN] (DistributedSky Central) hi').severity, 'warn');
});

test('LogTail reads incrementally from offset and self-heals truncation', async () => {
  const file = tmpFile();
  const tail = new LogTail(file, parseWorkerFrameLine, { trace: true });
  tail.start();
  writeAppend(file, '[21:01:01] [Server thread/INFO] (X) Submitted frame aaaaa-1 exactly 1 ticks; payload=10 bytes\n');
  await waitFor(() => tail.events.some((e) => e.frameId === 'aaaaa-1'), 2500);
  writeAppend(file, '[21:01:02] [Server thread/INFO] (X) Submitted frame bbbbb-2 exactly 1 ticks; payload=20 bytes\nirrelevant\n');
  await waitFor(() => tail.events.some((e) => e.frameId === 'bbbbb-2'), 2500);
  // truncate
  fs.writeFileSync(file, '');
  writeAppend(file, '[21:01:03] [Server thread/INFO] (X) Submitted frame ccccc-3 exactly 1 ticks; payload=30 bytes\n');
  await waitFor(() => tail.events.some((e) => e.frameId === 'ccccc-3'), 2500);
  tail.stop();
  const ids = tail.events.map((e) => e.frameId).filter(Boolean);
  assert.ok(ids.includes('aaaaa-1'), 'should have first frame: ' + JSON.stringify(ids));
  assert.ok(ids.includes('bbbbb-2'));
  assert.ok(ids.includes('ccccc-3'), 'should resume after truncation: ' + JSON.stringify(ids));
  fs.rmSync(path.dirname(file), { recursive: true, force: true });
});

test('LogTail picks up a file created after start', async () => {
  const file = tmpFile();
  fs.rmSync(file, { force: true }); // ensure absent
  const tail = new LogTail(file, parseWorkerFrameLine);
  tail.start();
  await sleep(80);
  writeAppend(file, '[21:01:01] [Server thread/INFO] (X) Submitted frame ddddd-4 exactly 1 ticks; payload=5 bytes\n');
  await waitFor(() => tail.events.length >= 1, 2500);
  tail.stop();
  const evs = tail.events;
  assert.ok(evs.length >= 1, 'expected at least one event');
  fs.rmSync(path.dirname(file), { recursive: true, force: true });
});

test('parseLogTimestamp falls back to now for unparseable lines', () => {
  const ts = parseLogTimestamp('no timestamp here');
  assert.ok(!Number.isNaN(Date.parse(ts)));
});

function sleep(ms) { return new Promise((r) => setTimeout(r, ms)); }
function waitFor(cond, timeoutMs) {
  return new Promise((resolve, reject) => {
    const t0 = Date.now();
    const check = () => {
      try {
        if (cond()) return resolve();
      } catch (e) { return reject(e); }
      if (Date.now() - t0 > timeoutMs) return reject(new Error('waitFor timed out'));
      setTimeout(check, 80);
    };
    check();
  });
}
