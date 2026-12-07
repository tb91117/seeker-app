import assert from 'node:assert/strict';
import { test } from 'node:test';
import { RateLimiter } from '../lib/ratelimit.js';

test('counts per key inside a one-minute window, then resets', () => {
  let now = 1_000_000;
  const limiter = new RateLimiter(2, 60_000, () => now);
  assert.equal(limiter.check('a').allowed, true);
  assert.equal(limiter.check('a').allowed, true);
  const third = limiter.check('a');
  assert.equal(third.allowed, false);
  assert.equal(third.retryAfterSeconds, 60);
  assert.equal(limiter.check('b').allowed, true);

  now += 45_000;
  const later = limiter.check('a');
  assert.equal(later.allowed, false);
  assert.equal(later.retryAfterSeconds, 15);

  now += 15_000;
  assert.equal(limiter.check('a').allowed, true);
});

test('stays bounded when many distinct keys arrive', () => {
  let now = 0;
  const limiter = new RateLimiter(1, 60_000, () => now, 100);
  for (let i = 0; i < 1_000; i++) limiter.check(`ip-${i}`);
  const size = (limiter as unknown as { windows: Map<string, unknown> }).windows.size;
  assert.ok(size <= 100, `tracked ${size} keys`);
  // Old windows are dropped first once they expire.
  now += 60_000;
  assert.equal(limiter.check('ip-999').allowed, true);
});
