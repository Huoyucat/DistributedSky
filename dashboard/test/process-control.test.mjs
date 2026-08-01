import test from 'node:test';
import assert from 'node:assert';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import cp from 'node:child_process';
import {
  ProcessControl,
  sendToFifo,
  shardStartupDisposition,
} from '../lib/process-control.mjs';

function fixture() {
  const projectDir = fs.mkdtempSync(path.join(os.tmpdir(), 'dsky-control-'));
  const stateDir = path.join(projectDir, 'state');
  fs.mkdirSync(path.join(projectDir, 'scripts'), { recursive: true });
  fs.mkdirSync(path.join(projectDir, 'run-live', 'pids'), { recursive: true });
  fs.mkdirSync(path.join(projectDir, 'run-live', 'logs'), { recursive: true });
  fs.mkdirSync(stateDir, { recursive: true });
  return {
    projectDir,
    stateDir,
    control: new ProcessControl({ projectDir, stateDir, timeoutMs: 1000 }),
    cleanup: () => fs.rmSync(projectDir, { recursive: true, force: true }),
  };
}

test('sendToFifo times out without leaving a delayed command', async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'dsky-fifo-'));
  const fifo = path.join(dir, 'console.fifo');
  const made = cp.spawnSync('mkfifo', [fifo]);
  assert.strictEqual(made.status, 0);
  const started = Date.now();
  const result = await sendToFifo(fifo, 'stop', 100);
  assert.strictEqual(result.ok, false);
  assert.match(result.error, /timed out/i);
  assert.ok(Date.now() - started < 1500);
  fs.rmSync(dir, { recursive: true, force: true });
});

test('shard startup separates process readiness from unsafe shard recovery', () => {
  assert.strictEqual(shardStartupDisposition('FAILED'), 'degraded');
  assert.strictEqual(shardStartupDisposition('COMMITTING'), 'degraded');
  assert.strictEqual(shardStartupDisposition('FROZEN'), 'resume');
  assert.strictEqual(shardStartupDisposition('PAUSED'), 'resume');
  assert.strictEqual(shardStartupDisposition('REGISTERED'), 'resume');
  assert.strictEqual(shardStartupDisposition('LEASED'), 'running');
  assert.strictEqual(shardStartupDisposition(undefined), 'unknown');
});

test('stale Worker PID is treated as stopped and cleared', async () => {
  const f = fixture();
  try {
    const pidFile = path.join(f.projectDir, 'run-live', 'pids', 'worker-a.pid');
    fs.writeFileSync(pidFile, '9999999\n');
    const result = await f.control.stop('worker-a');
    assert.strictEqual(result.ok, true);
    assert.match(result.note, /stale/i);
    assert.strictEqual(fs.readFileSync(pidFile, 'utf8'), '');
  } finally {
    f.cleanup();
  }
});

test('single Worker restart does not start after a stop failure', async () => {
  const f = fixture();
  try {
    let starts = 0;
    f.control.stop = async () => ({ ok: false, error: 'PID mismatch' });
    f.control.start = async () => {
      starts += 1;
      return { ok: true };
    };
    const result = await f.control.restart('worker-a');
    assert.strictEqual(result.ok, false);
    assert.strictEqual(result.stage, 'stop');
    assert.strictEqual(starts, 0);
  } finally {
    f.cleanup();
  }
});

test('restartAll stops launcher and servers before starting and verifying', async () => {
  const f = fixture();
  try {
    const events = [];
    f.control._stopStartLauncher = async () => {
      events.push('launcher');
      return { ok: true };
    };
    f.control.stop = async (workerId, options) => {
      events.push(`stop:${workerId}:${options.forceKill}`);
      return { ok: true };
    };
    f.control.stopCentral = async (options) => {
      events.push(`central:${options.forceKill}`);
      return { ok: true };
    };
    f.control._stopStdinKeepers = () => {
      events.push('keepers');
      return { ok: true };
    };
    f.control.startLanDemo = async () => {
      events.push('start');
      return { ok: true };
    };
    f.control._verifyArchitecture = () => {
      events.push('verify');
      return { ok: true };
    };

    const result = await f.control.restartAll();
    assert.strictEqual(result.ok, true);
    assert.strictEqual(events[0], 'launcher');
    assert.deepStrictEqual(
      events.filter((event) => event.startsWith('stop:')).sort(),
      [
        'stop:worker-a:true',
        'stop:worker-b:true',
        'stop:worker-c:true',
      ],
    );
    assert.ok(events.indexOf('central:true') > events.indexOf('stop:worker-c:true'));
    assert.ok(events.indexOf('keepers') > events.indexOf('central:true'));
    assert.ok(events.indexOf('start') > events.indexOf('keepers'));
    assert.ok(events.indexOf('verify') > events.indexOf('start'));
  } finally {
    f.cleanup();
  }
});

test('startLanDemo sees ready line after the launcher truncates an old log', async () => {
  const f = fixture();
  try {
    const centralLog = path.join(
      f.projectDir, 'run-live', 'logs', 'central.log');
    fs.writeFileSync(centralLog, 'old-log-line\n'.repeat(2000));
    const script = path.join(
      f.projectDir, 'scripts', 'start-lan-demo.sh');
    fs.writeFileSync(script, [
      '#!/usr/bin/env bash',
      'set -euo pipefail',
      ': > run-live/logs/central.log',
      'printf "%s\\n" "[test] Protocol v3 ready: network=true" >> run-live/logs/central.log',
      '',
    ].join('\n'));

    const result = await f.control.startLanDemo();
    assert.strictEqual(result.ok, true);
  } finally {
    f.cleanup();
  }
});
