import test from 'node:test';
import assert from 'node:assert';
import {
  RingBuffer, ratePerSecond, cpuPercent, rssBytes, parseProcStat, accumulateFrames, average,
} from '../lib/metrics.mjs';

test('RingBuffer keeps last N and clears', () => {
  const rb = new RingBuffer(3);
  rb.push(1); rb.push(2); rb.push(3);
  assert.deepStrictEqual(rb.toArray(), [1, 2, 3]);
  rb.push(4);
  assert.deepStrictEqual(rb.toArray(), [2, 3, 4]);
  assert.strictEqual(rb.latest(), 4);
  rb.clear();
  assert.strictEqual(rb.size, 0);
  assert.deepStrictEqual(rb.toArray(), []);
});

test('ratePerSecond computes delta/s and clamps negatives/rollover', () => {
  assert.strictEqual(ratePerSecond(10, 30, 1000), 20);
  assert.strictEqual(ratePerSecond(30, 10, 1000), 0); // rollover → 0
  assert.strictEqual(ratePerSecond(30, 30, 1000), 0);
  assert.strictEqual(ratePerSecond(0, 0, 0), 0);
  assert.strictEqual(ratePerSecond(NaN, 1, 1000), 0);
});

test('cpuPercent converts tick deltas to percent of one core', () => {
  // 100 ticks over 1s at 100Hz = 1s used over 1s ⇒ 100% of one core
  const prev = { utime: 0, stime: 0 };
  const curr = { utime: 60, stime: 40 };
  assert.strictEqual(cpuPercent(prev, curr, 1000, 100), 100);
  // rollover safety
  assert.strictEqual(cpuPercent({ utime: 100, stime: 100 }, { utime: 0, stime: 0 }, 1000, 100), 0);
  assert.strictEqual(cpuPercent(null, { utime: 1, stime: 1 }, 1000, 100), 0);
});

test('rssBytes multiplies pages by pagesize from statm field 1', () => {
  assert.strictEqual(rssBytes('1 2 3 4 5 6 7', 4096), 2 * 4096);
  assert.strictEqual(rssBytes('   10\t20\t30  ', 4096), 20 * 4096);
  assert.strictEqual(rssBytes('', 4096), 0);
  assert.strictEqual(rssBytes('garbage here', 4096), 0);
});

test('parseProcStat handles comm with spaces and returns utime/stime', () => {
  const line = '1234 ((some comm with) parens)) S 1 1234 1234 0 -1 4194304 0 0 0 0 100 200 0 0 20 0 1 0 99999 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0';
  const r = parseProcStat(line);
  assert.ok(r);
  assert.strictEqual(r.utime, 100);
  assert.strictEqual(r.stime, 200);
});

test('parseProcStat returns null on malformed input', () => {
  assert.strictEqual(parseProcStat('garbage'), null);
  assert.strictEqual(parseProcStat(''), null);
  assert.strictEqual(parseProcStat('1 (no close paren'), null);
});

test('accumulateFrames counts frames and sums payload bytes', () => {
  const evs = [
    { kind: 'frame', frameId: 'a', payloadBytes: 100 },
    { kind: 'frame', frameId: 'b', payloadBytes: 200 },
    { kind: 'alert' },
    { kind: 'frame', frameId: 'c', payloadBytes: 50 },
  ];
  const r = accumulateFrames(evs);
  assert.strictEqual(r.frames, 3);
  assert.strictEqual(r.payloadBytes, 350);
  assert.deepStrictEqual(accumulateFrames([]), { frames: 0, payloadBytes: 0 });
});

test('average handles empty and non-empty', () => {
  assert.strictEqual(average([]), 0);
  assert.strictEqual(average([2, 4, 6]), 4);
});