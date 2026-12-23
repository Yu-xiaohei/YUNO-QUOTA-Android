import test from 'node:test';
import assert from 'node:assert/strict';
import { projectUsage, quotaApi } from '../../../../tools/quota-bridge.mjs';
import { randomBytes } from 'node:crypto';

test('Codex exports only numeric quota windows, not account details', () => {
  const primary = { usedPercent: 21, windowDurationMins: 300, resetsAt: 20000 };
  const output = projectUsage('codex', {
    rateLimits: { primary: { ...primary, other: 'ignored' }, secondary: null, planType: 'other' },
    rateLimitsByLimitId: { extra: {} },
  }, 10000);
  assert.deepEqual(output, { capturedAt: 10000, rateLimits: { primary } });
});

test('Claude discards workspace and unrelated status fields', () => {
  const five_hour = { used_percentage: 0, resets_at: 15000 };
  const value = projectUsage('claude', {
    workspace: { current_dir: 'ignored' }, rate_limits: { five_hour, seven_day: null },
  }, 10000);
  assert.deepEqual(value, { capturedAt: 10000, rate_limits: { five_hour } });
});

test('missing or invalid windows never replace a previous export', () => {
  assert.throws(() => projectUsage('claude', {}, 10000));
  assert.throws(() => projectUsage('codex', { rateLimits: { primary: { usedPercent: 150 } } }, 10000));
  assert.throws(() => projectUsage('claude', {
    rate_limits: { five_hour: { used_percentage: 3, resets_at: 9000 } },
  }, 10000));
});

test('Codex extracts default bucket and numeric credits without account metadata', () => {
  const primary = { usedPercent: 33, windowDurationMins: 300, resetsAt: 20000 };
  const result = projectUsage('codex', {
    rateLimitsByLimitId: { codex: { primary, credits: { balance: '12.5', unlimited: false } } },
    rateLimitResetCredits: { availableCount: 2, credits: [{ id: 'ignored' }] },
  }, 10000);
  assert.deepEqual(result, { capturedAt: 10000, rateLimits: { primary }, credits: 12.5, resetCount: 2 });
});

test('only the paired reader can read, and refreshes share the Codex request', async () => {
  const reader = randomBytes(32).toString('base64url');
  let calls = 0;
  const api = quotaApi(reader, async () => {
    calls++;
    return { rateLimits: { primary: { usedPercent: 40, windowDurationMins: 300, resetsAt: 4000000000 } } };
  });
  assert.equal((await api.read('GET', '/v1/codex', '')).status, 401);
  assert.equal((await api.read('POST', '/v1/codex', `Bearer ${reader}`)).status, 405);
  assert.equal((await api.read('GET', '/v1/anything', `Bearer ${reader}`)).status, 404);
  assert.equal(calls, 0);
  const results = await Promise.all([1, 2].map(() => api.read('GET', '/v1/codex', `Bearer ${reader}`)));
  assert.equal(calls, 1);
  assert.equal(results[0].body.rateLimits.primary.usedPercent, 40);
  assert.equal(results[0].body.capturedAt, results[1].body.capturedAt);
});

test('Claude never receives a synthetic quota or a fabricated new capture time', async () => {
  const reader = randomBytes(32).toString('base64url');
  const api = quotaApi(reader);
  const read = () => api.read('GET', '/v1/claude', `Bearer ${reader}`);
  assert.equal((await read()).status, 503);
  const five_hour = { used_percentage: 50, resets_at: 4000000000 };
  api.publishClaude({ rate_limits: { five_hour }, workspace: 'not forwarded' });
  const reading = await read();
  assert.deepEqual(reading.body.rate_limits, { five_hour });
  assert.equal(reading.body.workspace, undefined);
  assert.equal((await read()).body.capturedAt, reading.body.capturedAt);
});
