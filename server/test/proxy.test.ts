import assert from 'node:assert/strict';
import { describe, test } from 'node:test';
import { handle, matchRoute, PRO_BASE, PUBLIC_BASE, type Env, type FetchLike, type HandleOptions } from '../lib/proxy';
import { RateLimiter } from '../lib/ratelimit';
import { issueSession, sessionSecret } from '../lib/siws';

const KEY = 'FAKE-test-key-not-real-7f3a9c';
const PRO: Env = { COINGECKO_API_KEY: KEY, COINGECKO_PLAN: 'pro' };
const MINT = 'So11111111111111111111111111111111111111112';
const MINT2 = 'EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v';
const WALLET = '9WzDXwBbmkg8ZTbNMqUxvQRAyrZzDsGYdLVL9zYtAWWM';
const POOL = '58oQChx4yWmvKdwLLZzBi4ChoCc2fqCUWBkwMihLYQo2';

const PRICE = 'public, s-maxage=30, stale-while-revalidate=60';
const MARKET = 'public, s-maxage=60, stale-while-revalidate=120';
const DISCOVERY = 'public, s-maxage=120, stale-while-revalidate=240';
const STATIC = 'public, s-maxage=300, stale-while-revalidate=600';

interface Call {
  url: string;
  headers: Record<string, string>;
  init: RequestInit | undefined;
}

type Responder = (url: string, init: RequestInit | undefined) => Response | Promise<Response>;

/** An upstream reply with the kind of extra headers the proxy must drop. */
function upstreamJson(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      'content-type': 'application/json; charset=utf-8',
      'set-cookie': 'session=abc',
      'x-ratelimit-remaining': '42',
      'cf-ray': '123-IAD',
      server: 'cloudflare',
    },
  });
}

function mockFetch(responder: Responder = () => upstreamJson({ data: 'ok' })) {
  const calls: Call[] = [];
  const fetchImpl: FetchLike = async (url, init) => {
    calls.push({ url, headers: Object.fromEntries(new Headers(init?.headers)), init });
    return responder(url, init);
  };
  return { calls, fetchImpl };
}

function request(path: string, init: RequestInit = {}): Request {
  const headers = new Headers(init.headers);
  if (!headers.has('x-real-ip')) headers.set('x-real-ip', '203.0.113.5');
  return new Request(`https://tailguard.example${path}`, { ...init, headers });
}

/** A valid session header for gated (paid-plan) routes, none for the open ones. */
function authFor(cgPath: string, env: Env = PRO): Record<string, string> {
  const matched = matchRoute(cgPath.split('?')[0] as string);
  if ('error' in matched || !matched.route.gated) return {};
  const secret = sessionSecret(env);
  if (!secret) return {};
  return { authorization: `Bearer ${issueSession(secret, WALLET, Date.now()).token}` };
}

function isGated(cgPath: string): boolean {
  const matched = matchRoute(cgPath.split('?')[0] as string);
  return !('error' in matched) && matched.route.gated === true;
}

/** Gated answers are cached privately: "public, s-maxage=N, ..." becomes "private, max-age=N". */
function expectedCache(cgPath: string, publicCache: string): string {
  return isGated(cgPath) ? publicCache.replace(/^public, s-maxage=(\d+), .*$/, 'private, max-age=$1') : publicCache;
}

async function call(
  path: string,
  { env = PRO, responder, init, options }: { env?: Env; responder?: Responder; init?: RequestInit; options?: HandleOptions } = {},
) {
  const { calls, fetchImpl } = mockFetch(responder);
  const res = await handle(request(path, init), env, fetchImpl, { rateLimiter: new RateLimiter(10_000), ...options });
  const text = await res.text();
  return { res, calls, text, body: text ? (JSON.parse(text) as Record<string, unknown>) : null };
}

describe('allowlist', () => {
  // [client path after /api/cg/, expected upstream path and query, expected Cache-Control]
  const allowed: Array<[string, string, string]> = [
    [`onchain/wallets/${WALLET}/balances?networks=solana`, `onchain/wallets/${WALLET}/balances?networks=solana`, PRICE],
    [`onchain/wallets/${WALLET}/balances`, `onchain/wallets/${WALLET}/balances?networks=solana`, PRICE],
    [
      `onchain/wallets/${WALLET}/balances?sort=value_usd_desc&token_type=non_native&value_usd_min=1&per_page=100`,
      `onchain/wallets/${WALLET}/balances?sort=value_usd_desc&token_type=non_native&value_usd_min=1&per_page=100&networks=solana`,
      PRICE,
    ],
    [`onchain/wallets/${WALLET}/pnl`, `onchain/wallets/${WALLET}/pnl?networks=solana`, DISCOVERY],
    [
      `onchain/networks/solana/tokens/${MINT}/top_holders?holders=max`,
      `onchain/networks/solana/tokens/${MINT}/top_holders?holders=max`,
      STATIC,
    ],
    [
      `onchain/networks/solana/tokens/${MINT}/trades?trading_period=7d&per_page=50&cursor=eyJwIjoyfQ==`,
      `onchain/networks/solana/tokens/${MINT}/trades?trading_period=7d&per_page=50&cursor=eyJwIjoyfQ%3D%3D`,
      PRICE,
    ],
    [`onchain/networks/solana/tokens/${MINT}/info`, `onchain/networks/solana/tokens/${MINT}/info`, STATIC],
    [`onchain/networks/solana/tokens/${MINT}?include=top_pools`, `onchain/networks/solana/tokens/${MINT}?include=top_pools`, MARKET],
    [
      `onchain/networks/solana/tokens/${MINT}/pools?include_gt_community_data=true&page=2`,
      `onchain/networks/solana/tokens/${MINT}/pools?include_gt_community_data=true&page=2`,
      MARKET,
    ],
    [
      `onchain/networks/solana/tokens/${MINT}/top_holders?holders=10&include_pnl_details=true`,
      `onchain/networks/solana/tokens/${MINT}/top_holders?holders=10&include_pnl_details=true`,
      STATIC,
    ],
    [
      `onchain/networks/solana/tokens/${MINT}/trades?trade_volume_in_usd_greater_than=1000.5`,
      `onchain/networks/solana/tokens/${MINT}/trades?trade_volume_in_usd_greater_than=1000.5`,
      PRICE,
    ],
    [
      `onchain/networks/solana/pools/${POOL}?include=base_token,quote_token`,
      `onchain/networks/solana/pools/${POOL}?include=base_token,quote_token`,
      PRICE,
    ],
    [
      `onchain/networks/solana/pools/${POOL}/ohlcv/hour?aggregate=4&limit=200&currency=usd&token=base`,
      `onchain/networks/solana/pools/${POOL}/ohlcv/hour?aggregate=4&limit=200&currency=usd&token=base`,
      MARKET,
    ],
    [`onchain/networks/solana/pools/${POOL}/ohlcv/minute?aggregate=15`, `onchain/networks/solana/pools/${POOL}/ohlcv/minute?aggregate=15`, MARKET],
    [`onchain/networks/solana/pools/${POOL}/trades?token=${MINT}`, `onchain/networks/solana/pools/${POOL}/trades?token=${MINT}`, PRICE],
    [
      `onchain/simple/networks/solana/token_price/${MINT},${MINT2}?include_total_reserve_in_usd=true&include_24hr_price_change=true`,
      `onchain/simple/networks/solana/token_price/${MINT},${MINT2}?include_total_reserve_in_usd=true&include_24hr_price_change=true`,
      PRICE,
    ],
    [
      `onchain/simple/networks/solana/token_price/${MINT}%2C${MINT2}`,
      `onchain/simple/networks/solana/token_price/${MINT},${MINT2}`,
      PRICE,
    ],
    [`onchain/networks/solana/trending_pools?duration=1h&page=1`, `onchain/networks/solana/trending_pools?duration=1h&page=1`, DISCOVERY],
    [`onchain/networks/solana/new_pools?include=dex`, `onchain/networks/solana/new_pools?include=dex`, MARKET],
    [`onchain/search/pools?query=bonk%20inu`, `onchain/search/pools?query=bonk%20inu&network=solana`, DISCOVERY],
    [`onchain/search/pools?query=bonk+inu&network=solana`, `onchain/search/pools?query=bonk%20inu&network=solana`, DISCOVERY],
    [`simple/price?ids=solana,seeker&vs_currencies=usd`, `simple/price?ids=solana,seeker&vs_currencies=usd`, PRICE],
  ];

  for (const [path, upstream, cache] of allowed) {
    test(`allows ${path.slice(0, 90)}`, async () => {
      const { res, calls, body } = await call(`/api/cg/${path}`, { init: { headers: authFor(path) } });
      assert.equal(res.status, 200);
      assert.deepEqual(body, { data: 'ok' });
      assert.equal(calls.length, 1);
      assert.equal(calls[0]?.url, `${PRO_BASE}/${upstream}`);
      assert.equal(res.headers.get('cache-control'), expectedCache(path, cache));
    });
  }

  // [client path after /api/cg/, expected status, expected error code]
  const rejected: Array<[string, number, string]> = [
    ['coins/list', 404, 'not_allowed'],
    ['onchain/networks/eth/tokens/0xdac17f958d2ee523a2206206994597c13d831ec7/info', 404, 'not_allowed'],
    [`onchain/networks/solana/tokens/${MINT}/holders_chart`, 404, 'not_allowed'],
    ['simple%2Fprice?ids=solana&vs_currencies=usd', 404, 'not_allowed'],
    ['simple/price/?ids=solana&vs_currencies=usd', 404, 'not_allowed'],
    ['onchain//networks/solana/new_pools', 404, 'not_allowed'],
    ['', 404, 'not_allowed'],
    ['onchain/networks/solana/tokens/0x1234/info', 400, 'bad_path_param'],
    [`onchain/networks/solana/tokens/${'O'.repeat(40)}/info`, 400, 'bad_path_param'],
    [`onchain/networks/solana/tokens/${'1'.repeat(31)}/info`, 400, 'bad_path_param'],
    [`onchain/networks/solana/tokens/${'1'.repeat(45)}/info`, 400, 'bad_path_param'],
    [`onchain/wallets/${WALLET}0/balances`, 400, 'bad_path_param'],
    [`onchain/simple/networks/solana/token_price/${Array(31).fill(MINT).join(',')}`, 400, 'bad_path_param'],
    [`onchain/simple/networks/solana/token_price/${MINT},`, 400, 'bad_path_param'],
    [`onchain/networks/solana/pools/${POOL}/ohlcv/second`, 400, 'bad_path_param'],
    [`onchain/networks/solana/pools/${POOL}/ohlcv/hour?aggregate=5`, 400, 'bad_query'],
    [`onchain/networks/solana/pools/${POOL}/ohlcv/day?aggregate=4`, 400, 'bad_query'],
    [`onchain/networks/solana/pools/${POOL}/ohlcv/hour?limit=1001`, 400, 'bad_query'],
    [`onchain/networks/solana/pools/${POOL}/ohlcv/hour?token=other`, 400, 'bad_query'],
    [`onchain/networks/solana/tokens/${MINT}/info?foo=bar`, 400, 'bad_query'],
    [`onchain/networks/solana/tokens/${MINT}?include=top_pools&include=top_pools`, 400, 'bad_query'],
    [`onchain/networks/solana/tokens/${MINT}/pools?page=11`, 400, 'bad_query'],
    [`onchain/networks/solana/tokens/${MINT}/pools?page=0`, 400, 'bad_query'],
    [`onchain/networks/solana/tokens/${MINT}/pools?page=1.5`, 400, 'bad_query'],
    [`onchain/networks/solana/tokens/${MINT}/pools?page=`, 400, 'bad_query'],
    [`onchain/networks/solana/tokens/${MINT}/pools?include_gt_community_data=yes`, 400, 'bad_query'],
    [`onchain/networks/solana/tokens/${MINT}/pools?include=base_token,evil`, 400, 'bad_query'],
    [`onchain/networks/solana/tokens/${MINT}/top_holders?holders=41`, 400, 'bad_query'],
    [`onchain/networks/solana/tokens/${MINT}/trades?trade_volume_in_usd_greater_than=-1`, 400, 'bad_query'],
    [`onchain/networks/solana/tokens/${MINT}/trades?token=base`, 400, 'bad_query'],
    [`onchain/networks/solana/tokens/${MINT}/trades?per_page=301`, 400, 'bad_query'],
    [`onchain/networks/solana/tokens/${MINT}/trades?cursor=a%20b`, 400, 'bad_query'],
    [`onchain/networks/solana/pools/${POOL}/trades?trading_period=90d`, 400, 'bad_query'],
    [`onchain/networks/solana/pools/${POOL}/ohlcv/second`, 400, 'bad_path_param'],
    [`onchain/wallets/${WALLET}/balances?per_page=101`, 400, 'bad_query'],
    [`onchain/wallets/${WALLET}/pnl?sort=best`, 400, 'bad_query'],
    [`onchain/wallets/${WALLET}/balances?networks=eth`, 400, 'bad_query'],
    ['onchain/search/pools', 400, 'bad_query'],
    ['onchain/search/pools?query=bonk&network=eth', 400, 'bad_query'],
    [`onchain/search/pools?query=${'a'.repeat(101)}`, 400, 'bad_query'],
    ['onchain/search/pools?query=a%0Ab', 400, 'bad_query'],
    ['simple/price?ids=solana', 400, 'bad_query'],
    ['simple/price?ids=SOLANA&vs_currencies=usd', 400, 'bad_query'],
    ['simple/price?ids=solana&vs_currencies=usd&x_cg_pro_api_key=abc', 400, 'bad_query'],
    ['simple/price?ids=solana&vs_currencies=usd&__proto__=1', 400, 'bad_query'],
  ];

  for (const [path, status, error] of rejected) {
    test(`rejects ${path.slice(0, 90) || '(empty path)'} with ${status} and no upstream call`, async () => {
      const { res, calls, body } = await call(`/api/cg/${path}`, { init: { headers: authFor(path) } });
      assert.equal(res.status, status);
      assert.equal(body?.error, error);
      assert.equal(typeof body?.message, 'string');
      assert.equal(calls.length, 0);
      assert.equal(res.headers.get('cache-control'), 'no-store');
    });
  }

  test('rejects methods other than GET', async () => {
    for (const method of ['POST', 'PUT', 'DELETE', 'HEAD', 'OPTIONS']) {
      const { res, calls } = await call('/api/cg/simple/price?ids=solana&vs_currencies=usd', { init: { method } });
      assert.equal(res.status, 405, method);
      assert.equal(res.headers.get('allow'), 'GET');
      assert.equal(calls.length, 0);
    }
  });

  test('unknown /api paths are 404 JSON', async () => {
    for (const path of ['/api/nope', '/api', '/', '/api/cg']) {
      const { res, body, calls } = await call(path);
      assert.equal(res.status, 404, path);
      assert.equal(body?.error, 'not_found');
      assert.equal(calls.length, 0);
    }
  });

  test('works when Vercel hands the function the rewritten URL (route in __route)', async () => {
    const { res, calls } = await call('/api?__route=cg/simple/price&ids=solana,seeker&vs_currencies=usd');
    assert.equal(res.status, 200);
    assert.equal(calls[0]?.url, `${PRO_BASE}/simple/price?ids=solana,seeker&vs_currencies=usd`);
    const health = await call('/api?__route=health');
    assert.equal(health.res.status, 200);
  });

  test('never forwards __route upstream, even next to the original path', async () => {
    const { res, calls } = await call('/api/cg/simple/price?ids=solana&vs_currencies=usd&__route=cg/simple/price');
    assert.equal(res.status, 200);
    assert.equal(calls[0]?.url, `${PRO_BASE}/simple/price?ids=solana&vs_currencies=usd`);
  });
});

describe('upstream host and key header', () => {
  const path = '/api/cg/simple/price?ids=solana&vs_currencies=usd';

  test('pro plan: Pro API host and x-cg-pro-api-key', async () => {
    const { calls } = await call(path, { env: { COINGECKO_API_KEY: KEY, COINGECKO_PLAN: 'pro' } });
    assert.ok(calls[0]?.url.startsWith(`${PRO_BASE}/`));
    assert.deepEqual(calls[0]?.headers, { accept: 'application/json', 'x-cg-pro-api-key': KEY });
  });

  test('demo plan (and the default): public host and x-cg-demo-api-key', async () => {
    for (const env of [{ COINGECKO_API_KEY: KEY, COINGECKO_PLAN: 'demo' }, { COINGECKO_API_KEY: KEY }]) {
      const { calls } = await call(path, { env });
      assert.ok(calls[0]?.url.startsWith(`${PUBLIC_BASE}/`));
      assert.deepEqual(calls[0]?.headers, { accept: 'application/json', 'x-cg-demo-api-key': KEY });
    }
  });

  test('no key: public host and no key header, whatever the plan', async () => {
    for (const env of [{}, { COINGECKO_PLAN: 'pro' }, { COINGECKO_API_KEY: '   ', COINGECKO_PLAN: 'pro' }]) {
      const { calls } = await call(path, { env });
      assert.ok(calls[0]?.url.startsWith(`${PUBLIC_BASE}/`));
      assert.deepEqual(calls[0]?.headers, { accept: 'application/json' });
    }
  });

  test('plan names are forgiving: " Pro " and "analyst" use the Pro host; the key is trimmed', async () => {
    for (const plan of [' Pro ', 'analyst']) {
      const { calls } = await call(path, { env: { COINGECKO_API_KEY: ` ${KEY}\n`, COINGECKO_PLAN: plan } });
      assert.ok(calls[0]?.url.startsWith(`${PRO_BASE}/`));
      assert.equal(calls[0]?.headers['x-cg-pro-api-key'], KEY);
    }
  });

  test('client headers are never forwarded upstream', async () => {
    const { calls } = await call(path, {
      init: {
        headers: { 'x-cg-pro-api-key': 'client-key', authorization: 'Bearer x', cookie: 'a=b', 'x-forwarded-for': '1.2.3.4' },
      },
    });
    assert.deepEqual(calls[0]?.headers, { accept: 'application/json', 'x-cg-pro-api-key': KEY });
  });

  test('does not follow upstream redirects (the key header must not go to another host)', async () => {
    const { res, calls } = await call(path, {
      responder: () => new Response(null, { status: 302, headers: { location: 'https://evil.example/' } }),
    });
    assert.equal(calls[0]?.init?.redirect, 'manual');
    assert.equal(res.status, 502);
  });
});

describe('responses', () => {
  const path = '/api/cg/simple/price?ids=solana&vs_currencies=usd';

  test('passes upstream status and JSON through, with only content-type kept from upstream', async () => {
    const upstreamBody = { status: { error_code: 10005, error_message: 'Plan does not include this endpoint' } };
    for (const status of [200, 400, 401, 404, 429, 500]) {
      const { res, body } = await call(path, { responder: () => upstreamJson(upstreamBody, status) });
      assert.equal(res.status, status);
      assert.deepEqual(body, upstreamBody);
      assert.equal(res.headers.get('content-type'), 'application/json; charset=utf-8');
      assert.equal(res.headers.get('cache-control'), status === 200 ? PRICE : 'no-store');
      for (const dropped of ['set-cookie', 'x-ratelimit-remaining', 'cf-ray', 'server']) {
        assert.equal(res.headers.get(dropped), null, dropped);
      }
    }
  });

  test('wraps non-JSON upstream answers in a JSON error', async () => {
    const html = (status: number) => () =>
      new Response('<html>blocked</html>', { status, headers: { 'content-type': 'text/html' } });
    const err = await call(path, { responder: html(503) });
    assert.equal(err.res.status, 503);
    assert.equal(err.body?.error, 'upstream_error');
    const ok = await call(path, { responder: html(200) });
    assert.equal(ok.res.status, 502);
    assert.equal(ok.body?.error, 'upstream_bad_response');
    assert.equal(ok.res.headers.get('cache-control'), 'no-store');
  });

  test('network failure is a 502 JSON error without details', async () => {
    const { res, body } = await call(path, {
      responder: () => {
        throw new TypeError('fetch failed: getaddrinfo ENOTFOUND');
      },
    });
    assert.equal(res.status, 502);
    assert.deepEqual(body, { error: 'upstream_unreachable', message: 'Could not reach CoinGecko.' });
  });

  test('a slow upstream is a 504 after the timeout', async () => {
    const { res, body } = await call(path, {
      options: { timeoutMs: 20 },
      responder: (_url, init) =>
        new Promise<Response>((_resolve, reject) => {
          init?.signal?.addEventListener('abort', () => reject(init.signal?.reason));
        }),
    });
    assert.equal(res.status, 504);
    assert.equal(body?.error, 'upstream_timeout');
  });
});

describe('health', () => {
  test('reports plan and whether a key is set, never the key', async () => {
    const cases: Array<[Env, Record<string, unknown>]> = [
      [PRO, { ok: true, plan: 'pro', keyConfigured: true, upstream: 'pro-api.coingecko.com', siws: true, sgtRpc: 'default' }],
      [
        { COINGECKO_API_KEY: KEY, COINGECKO_PLAN: 'demo' },
        { ok: true, plan: 'demo', keyConfigured: true, upstream: 'api.coingecko.com', siws: true, sgtRpc: 'default' },
      ],
      [{}, { ok: true, plan: 'demo', keyConfigured: false, upstream: 'api.coingecko.com', siws: false, sgtRpc: 'default' }],
      [
        { COINGECKO_PLAN: 'pro', SESSION_SECRET: 'x'.repeat(40), SOLANA_RPC_URL: 'https://rpc.example/?api-key=SECRET-RPC' },
        { ok: true, plan: 'pro', keyConfigured: false, upstream: 'api.coingecko.com', siws: true, sgtRpc: 'custom' },
      ],
      [{ COINGECKO_PLAN: 'pro', SESSION_SECRET: 'too-short' }, { ok: true, plan: 'pro', keyConfigured: false, upstream: 'api.coingecko.com', siws: false, sgtRpc: 'default' }],
    ];
    for (const [env, expected] of cases) {
      const { res, body, calls, text } = await call('/api/health', { env });
      assert.equal(res.status, 200);
      assert.deepEqual(body, expected);
      assert.equal(res.headers.get('cache-control'), 'no-store');
      assert.equal(calls.length, 0);
      assert.ok(!text.includes(KEY));
      assert.ok(!text.includes('SECRET-RPC') && !text.includes('x'.repeat(40)));
    }
  });
});

describe('rate limit', () => {
  test('allows the limit per IP, then answers 429 with Retry-After without calling upstream', async () => {
    const limiter = new RateLimiter(3);
    const { calls, fetchImpl } = mockFetch();
    const path = '/api/cg/simple/price?ids=solana&vs_currencies=usd';
    const hit = (ip: string) => handle(request(path, { headers: { 'x-real-ip': ip } }), PRO, fetchImpl, { rateLimiter: limiter });
    for (let i = 0; i < 3; i++) assert.equal((await hit('198.51.100.1')).status, 200);
    const blocked = await hit('198.51.100.1');
    assert.equal(blocked.status, 429);
    assert.equal(((await blocked.json()) as { error: string }).error, 'rate_limited');
    assert.ok(Number(blocked.headers.get('retry-after')) >= 1);
    assert.equal(blocked.headers.get('cache-control'), 'no-store');
    assert.equal(calls.length, 3);
    // Another client is unaffected; invalid requests count too; health is never limited.
    assert.equal((await hit('198.51.100.2')).status, 200);
    const health = await handle(request('/api/health', { headers: { 'x-real-ip': '198.51.100.1' } }), PRO, fetchImpl, {
      rateLimiter: limiter,
    });
    assert.equal(health.status, 200);
  });

  test('falls back to the first x-forwarded-for address', async () => {
    const limiter = new RateLimiter(1);
    const { fetchImpl } = mockFetch();
    const path = '/api/cg/simple/price?ids=solana&vs_currencies=usd';
    const hit = (xff: string) =>
      handle(new Request(`https://tailguard.example${path}`, { headers: { 'x-forwarded-for': xff } }), PRO, fetchImpl, {
        rateLimiter: limiter,
      });
    assert.equal((await hit('192.0.2.7, 10.0.0.1')).status, 200);
    assert.equal((await hit('192.0.2.7, 10.0.0.2')).status, 429);
    assert.equal((await hit('192.0.2.8')).status, 200);
  });
});

describe('the key never appears in a response', () => {
  test('across health, success, client errors, upstream errors, echoes and failures', async () => {
    const echo: Responder = (url, init) =>
      upstreamJson({ url, headers: Object.fromEntries(new Headers(init?.headers)), note: `key ${KEY} key` });
    const scenarios: Array<{ path: string; responder?: Responder; init?: RequestInit; options?: HandleOptions }> = [
      { path: '/api/health' },
      { path: '/api/cg/simple/price?ids=solana&vs_currencies=usd', responder: echo },
      { path: `/api/cg/onchain/networks/solana/tokens/${MINT}/info`, responder: echo },
      { path: '/api/cg/simple/price?ids=solana&vs_currencies=usd', responder: () => upstreamJson({ error: KEY }, 401) },
      {
        path: '/api/cg/simple/price?ids=solana&vs_currencies=usd',
        responder: () => new Response(`bad key ${KEY}`, { status: 401, headers: { 'content-type': 'text/plain' } }),
      },
      {
        path: '/api/cg/simple/price?ids=solana&vs_currencies=usd',
        responder: () => {
          throw new Error(`connect failed with header x-cg-pro-api-key: ${KEY}`);
        },
      },
      { path: '/api/cg/coins/list' },
      { path: '/api/cg/simple/price?ids=solana' },
      { path: '/api/cg/simple/price?ids=solana&vs_currencies=usd', init: { method: 'POST' } },
      { path: '/api/nope' },
    ];
    const logged: string[] = [];
    const originalError = console.error;
    console.error = (...args: unknown[]) => logged.push(args.map(String).join(' '));
    try {
      for (const env of [PRO, { COINGECKO_API_KEY: KEY, COINGECKO_PLAN: 'demo' }]) {
        for (const s of scenarios) {
          const { res, text } = await call(s.path, { env, responder: s.responder, init: s.init, options: s.options });
          const headerText = JSON.stringify([...res.headers]);
          assert.ok(!text.includes(KEY), `body leaked the key: ${s.path}`);
          assert.ok(!headerText.includes(KEY), `headers leaked the key: ${s.path}`);
        }
      }
    } finally {
      console.error = originalError;
    }
    assert.ok(logged.length > 0);
    assert.ok(logged.every((line) => !line.includes(KEY)), 'a log line leaked the key');
  });

  test('an upstream body that echoes the key is redacted', async () => {
    const { text } = await call('/api/cg/simple/price?ids=solana&vs_currencies=usd', {
      responder: () => upstreamJson({ echoed: KEY }),
    });
    assert.deepEqual(JSON.parse(text), { echoed: '[redacted]' });
  });
});
