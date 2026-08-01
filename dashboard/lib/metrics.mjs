// Pure metrics helpers and a small ring buffer. No IO, fully testable.

export class RingBuffer {
  constructor(capacity = 60) {
    if (!Number.isInteger(capacity) || capacity <= 0) throw new RangeError('capacity');
    this.capacity = capacity;
    this.buf = new Array(capacity);
    this.size = 0;
    this.head = 0; // index of next write
  }
  push(v) {
    this.buf[this.head] = v;
    this.head = (this.head + 1) % this.capacity;
    if (this.size < this.capacity) this.size++;
  }
  toArray() {
    const out = new Array(this.size);
    const start = this.size < this.capacity ? 0 : this.head;
    for (let i = 0; i < this.size; i++) {
      out[i] = this.buf[(start + i) % this.capacity];
    }
    return out;
  }
  latest() {
    if (this.size === 0) return undefined;
    const idx = (this.head - 1 + this.capacity) % this.capacity;
    return this.buf[idx];
  }
  clear() {
    this.size = 0;
    this.head = 0;
  }
}

// Compute a per-second rate from two cumulative samples taken at t0/t1 ms.
// Clamps negative deltas to 0 (counters may reset on rollover/restart).
export function ratePerSecond(prev, curr, dtMs) {
  if (typeof prev !== 'number' || typeof curr !== 'number' || !Number.isFinite(prev) || !Number.isFinite(curr)) {
    return 0;
  }
  if (!Number.isFinite(dtMs) || dtMs <= 0) return 0;
  const delta = curr - prev;
  if (delta < 0) return 0;
  return delta / (dtMs / 1000);
}

// CPU% from /proc/<pid>/stat utime+stime (clock ticks).
// prev/curr are { utime, stime } in ticks; dtMs between samples.
export function cpuPercent(prev, curr, dtMs, clockTicksPerSec) {
  if (!prev || !curr || !Number.isFinite(dtMs) || dtMs <= 0) return 0;
  const ticks = (curr.utime - prev.utime) + (curr.stime - prev.stime);
  if (ticks < 0) return 0;
  const cpuSeconds = ticks / clockTicksPerSec;
  return (cpuSeconds / (dtMs / 1000)) * 100;
}

// RSS bytes from /proc/<pid>/statm field 1 (pages) × pagesize.
export function rssBytes(statmLine, pagesize) {
  if (typeof statmLine !== 'string') return 0;
  const parts = statmLine.trim().split(/\s+/);
  const pages = Number(parts[1]);
  if (!Number.isFinite(pages)) return 0;
  return pages * pagesize;
}

// Parse /proc/<pid>/stat safely. Fields are whitespace-separated; comm is
// wrapped in parens and may contain spaces. Returns {utime, stime} in ticks.
// proc(5) is 1-indexed: utime is field 14; after inserting 'comm' our 0-indexed
// array has field i at index i-1, so utime sits at index 13.
const STAT_UTIME = 13;
const STAT_STIME = 14;
export function parseProcStat(statLine) {
  if (typeof statLine !== 'string') return null;
  const lp = statLine.indexOf('(');
  const rp = statLine.lastIndexOf(')');
  if (lp < 0 || rp < 0 || rp <= lp) return null;
  const before = statLine.slice(0, lp).trim().split(/\s+/);
  const after = statLine.slice(rp + 1).trim().split(/\s+/);
  const fields = before.concat(['comm'], after);
  // utime/stime are 1-indexed in proc(5); after inserting comm they sit at
  // indices STAT_UTIME/STAT_STIME.
  return {
    utime: Number(fields[STAT_UTIME]) || 0,
    stime: Number(fields[STAT_STIME]) || 0,
  };
}

// Sum frames and payload bytes accumulated since last call.
export function accumulateFrames(events) {
  let frames = 0;
  let payloadBytes = 0;
  for (const ev of events) {
    if (ev.kind === 'frame') {
      frames++;
      payloadBytes += ev.payloadBytes || 0;
    }
  }
  return { frames, payloadBytes };
}

export function average(arr) {
  if (!Array.isArray(arr) || arr.length === 0) return 0;
  let s = 0;
  for (const v of arr) s += v;
  return s / arr.length;
}