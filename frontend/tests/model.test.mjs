import test from 'node:test';
import assert from 'node:assert/strict';
import { chartHours, summarize } from '../src/model.ts';

test('empty history has no availability or latency yet', () => {
  assert.deepEqual(summarize([]), { checks: 0, uptime: null, latency: null });
});

test('uptime uses all checks and latency is weighted by successful checks', () => {
  assert.deepEqual(summarize([
    { checks: 4, successful: 3, latencyMs: 100 },
    { checks: 1, successful: 1, latencyMs: 500 },
  ]), { checks: 5, uptime: 80, latency: 200 });
});

test('failed checks yield zero availability and no successful latency', () => {
  assert.deepEqual(summarize([{ checks: 2, successful: 0, latencyMs: 0 }]),
    { checks: 2, uptime: 0, latency: null });
});

test('chart slots retain the partial first hour and distinguish missing results', () => {
  const hour = { hour: '2026-06-01T06:00:00Z', checks: 2, successful: 0, latencyMs: 0 };
  const chart = chartHours([hour], Date.parse('2026-06-02T06:30:00Z'));
  assert.equal(chart.length, 25);
  assert.equal(chart[0].result, hour);
  assert.equal(chart[1].result, undefined);
});
