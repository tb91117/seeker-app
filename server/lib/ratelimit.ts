/**
 * Best-effort per-IP rate limit (fixed one-minute window), kept in memory.
 *
 * This is deliberately simple and NOT a hard guarantee:
 * - State lives in one function instance. Vercel can run several instances at once
 *   and recycles them at any time, so a client may get more than the limit in total.
 * - Responses served from Vercel's CDN cache never reach the function, so they are
 *   not counted (and cost no CoinGecko calls either).
 * It exists to stop one client from burning the CoinGecko quota through the function.
 */
export interface RateLimitResult {
  allowed: boolean;
  /** Seconds until the current window ends (for the Retry-After header). */
  retryAfterSeconds: number;
}

export class RateLimiter {
  private readonly windows = new Map<string, { start: number; count: number }>();

  constructor(
    private readonly limitPerWindow: number,
    private readonly windowMs = 60_000,
    private readonly now: () => number = Date.now,
    /** Upper bound on tracked IPs, so memory stays small under a flood of addresses. */
    private readonly maxTracked = 10_000,
  ) {}

  get limit(): number {
    return this.limitPerWindow;
  }

  check(key: string): RateLimitResult {
    const now = this.now();
    let entry = this.windows.get(key);
    if (!entry || now - entry.start >= this.windowMs) {
      if (!entry && this.windows.size >= this.maxTracked) this.prune(now);
      entry = { start: now, count: 0 };
      this.windows.set(key, entry);
    }
    entry.count += 1;
    const retryAfterSeconds = Math.max(1, Math.ceil((entry.start + this.windowMs - now) / 1000));
    return { allowed: entry.count <= this.limitPerWindow, retryAfterSeconds };
  }

  private prune(now: number): void {
    for (const [key, entry] of this.windows) {
      if (now - entry.start >= this.windowMs) this.windows.delete(key);
    }
    // Still full (a burst of many distinct IPs inside one window): drop the oldest half.
    if (this.windows.size >= this.maxTracked) {
      let toDrop = Math.ceil(this.windows.size / 2);
      for (const key of this.windows.keys()) {
        if (toDrop-- <= 0) break;
        this.windows.delete(key);
      }
    }
  }
}
