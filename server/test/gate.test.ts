import assert from 'node:assert/strict';
import { describe, test } from 'node:test';
import { decodeAddress } from '../lib/base58';
import { handle, type Env, type FetchLike } from '../lib/proxy';
import { RateLimiter } from '../lib/ratelimit';
import { SGT_GROUP_ADDRESS, TOKEN_2022_PROGRAM, checkSgt, sgtMemberNumber, DEFAULT_SOLANA_RPC } from '../lib/sgt';
import { SESSION_TTL_MS, issueSession, sessionSecret } from '../lib/siws';

const KEY = 'FAKE-test-key-not-real-7f3a9c';
const ENV: Env = { COINGECKO_API_KEY: KEY, COINGECKO_PLAN: 'pro' };
const NOW = Date.parse('2026-12-08T23:30:00Z');
const USER = '9WzDXwBbmkg8ZTbNMqUxvQRAyrZzDsGYdLVL9zYtAWWM';
const SAMPLE = '86xCnPeV69n6t3DnyGvkKobf9FdN2H9oiVDdaMpo2MMY';
const MINT = 'So11111111111111111111111111111111111111112';
const SGT_MINT = 'EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v';
const OTHER_MINT = 'Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB';

const token = (address = USER, now = NOW) => issueSession(sessionSecret(ENV) as Buffer, address, now).token;

async function api(path: string, headers: Record<string, string> = {}, { env = ENV, now = NOW, fetchImpl }: { env?: Env; now?: number; fetchImpl?: FetchLike } = {}) {
  const calls: Array<{ url: string; body: string | undefined }> = [];
  const mock: FetchLike = async (url, init) => {
    calls.push({ url, body: typeof init?.body === 'string' ? init.body : undefined });
    if (fetchImpl) return fetchImpl(url, init);
    return new Response(JSON.stringify({ data: 'ok' }), { status: 200, headers: { 'content-type': 'application/json' } });
  };
  const res = await handle(new Request(`https://tailguard-api.vercel.app${path}`, { headers: { 'x-real-ip': '203.0.113.7', ...headers } }), env, mock, {
    rateLimiter: new RateLimiter(10_000),
    now: () => now,
  });
  const text = await res.text();
  return { res, text, calls, body: text ? (JSON.parse(text) as Record<string, unknown>) : null };
}

describe('session gate on paid-plan routes', () => {
  const gated: Array<[string, string]> = [
    [`/api/cg/onchain/wallets/${USER}/balances`, 'private, max-age=30'],
    [`/api/cg/onchain/wallets/${USER}/pnl`, 'private, max-age=120'],
    [`/api/cg/onchain/networks/solana/tokens/${MINT}/top_holders?holders=10`, 'private, max-age=300'],
    [`/api/cg/onchain/networks/solana/tokens/${MINT}/trades`, 'private, max-age=30'],
    [`/api/cg/onchain/wallets/${SAMPLE}/pnl`, 'private, max-age=120'],
  ];

  for (const [path, cache] of gated) {
    test(`${path.slice(8, 80)}: 401 without a session, 200 private with one`, async () => {
      const none = await api(path);
      assert.equal(none.res.status, 401);
      assert.equal(none.body?.error, 'sign_in_required');
      assert.equal(none.body?.message, 'Sign in with your wallet to load this data.');
      assert.equal(none.res.headers.get('www-authenticate'), 'Bearer');
      assert.equal(none.res.headers.get('cache-control'), 'no-store');
      assert.equal(none.calls.length, 0);

      const ok = await api(path, { authorization: `Bearer ${token()}` });
      assert.equal(ok.res.status, 200);
      assert.equal(ok.res.headers.get('cache-control'), cache);
      assert.equal(ok.calls.length, 1);
      // The session never travels upstream.
      assert.ok(!ok.calls[0]?.url.includes('v1.'));
    });
  }

  test('bad, tampered and expired sessions are 401 session_invalid', async () => {
    const path = `/api/cg/onchain/wallets/${USER}/balances`;
    const good = token();
    const tampered = good.slice(0, -2) + (good.endsWith('AA') ? 'BB' : 'AA');
    for (const header of [`Bearer ${tampered}`, 'Bearer nonsense', `Bearer ${token(USER, NOW - SESSION_TTL_MS - 1000)}`]) {
      const res = await api(path, { authorization: header });
      assert.equal(res.res.status, 401, header.slice(0, 20));
      assert.equal(res.body?.error, 'session_invalid');
      assert.equal(res.calls.length, 0);
    }
    const expired = await api(path, { authorization: `Bearer ${token(USER, NOW - SESSION_TTL_MS - 1000)}` });
    assert.match(expired.body?.message as string, /expired/);
    // A session signed with another server's secret doesn't work here.
    const foreign = issueSession(Buffer.alloc(32, 9), USER, NOW).token;
    assert.equal((await api(path, { authorization: `Bearer ${foreign}` })).body?.error, 'session_invalid');
    // A non-Bearer header counts as no session.
    assert.equal((await api(path, { authorization: 'Basic abc' })).body?.error, 'sign_in_required');
  });

  test('the sample wallet balances stay open with the public CDN cache', async () => {
    const res = await api(`/api/cg/onchain/wallets/${SAMPLE}/balances?per_page=50`);
    assert.equal(res.res.status, 200);
    assert.equal(res.res.headers.get('cache-control'), 'public, s-maxage=30, stale-while-revalidate=60');
    assert.equal(res.calls.length, 1);
  });

  test('open routes ignore the Authorization header', async () => {
    const res = await api(`/api/cg/onchain/networks/solana/tokens/${MINT}/info`, { authorization: 'Bearer nonsense' });
    assert.equal(res.res.status, 200);
    assert.equal(res.res.headers.get('cache-control'), 'public, s-maxage=300, stale-while-revalidate=600');
  });

  test('without any secret a session header is 503 not_configured, no header still 401', async () => {
    const path = `/api/cg/onchain/wallets/${USER}/balances`;
    assert.equal((await api(path, { authorization: `Bearer ${token()}` }, { env: {} })).res.status, 503);
    assert.equal((await api(path, {}, { env: {} })).body?.error, 'sign_in_required');
  });
});

/** Raw Token-2022 mint bytes: base mint (zeros), account type, then MetadataPointer and TokenGroupMember TLVs. */
function mintBytes({ group = SGT_GROUP_ADDRESS, metadata = SGT_GROUP_ADDRESS, member = 4242n, accountType = 1, withGroup = true } = {}): Buffer {
  const head = Buffer.alloc(166);
  head[165] = accountType;
  const pointer = Buffer.alloc(4 + 64);
  pointer.writeUInt16LE(18, 0);
  pointer.writeUInt16LE(64, 2);
  Buffer.from(decodeAddress(metadata) as Uint8Array).copy(pointer, 4 + 32);
  const parts = [head, pointer];
  if (withGroup) {
    const memberExt = Buffer.alloc(4 + 72);
    memberExt.writeUInt16LE(23, 0);
    memberExt.writeUInt16LE(72, 2);
    Buffer.from(decodeAddress(group) as Uint8Array).copy(memberExt, 4 + 32);
    memberExt.writeBigUInt64LE(member, 4 + 64);
    parts.push(memberExt);
  }
  return Buffer.concat(parts);
}

describe('Seeker Genesis Token decoding', () => {
  test('matches only mints in the SGT group with the SGT metadata pointer', () => {
    assert.equal(sgtMemberNumber(mintBytes()), 4242n);
    assert.equal(sgtMemberNumber(mintBytes({ group: MINT })), null);
    assert.equal(sgtMemberNumber(mintBytes({ metadata: MINT })), null);
    assert.equal(sgtMemberNumber(mintBytes({ withGroup: false })), null);
    assert.equal(sgtMemberNumber(mintBytes({ accountType: 2 })), null);
    assert.equal(sgtMemberNumber(Buffer.alloc(82)), null);
  });
});

type RpcAccount = { mint: string; amount: string };

/** A mock JSON-RPC server: token accounts for any owner, mint data by address. */
function rpcMock(accounts: RpcAccount[], mints: Record<string, Buffer | null>, { fail }: { fail?: 'http' | 'rpc' | 'throw' } = {}) {
  const seen: Array<{ url: string; method: string; params: unknown[] }> = [];
  const fetchImpl: FetchLike = async (url, init) => {
    const req = JSON.parse(String(init?.body)) as { method: string; params: unknown[] };
    seen.push({ url, method: req.method, params: req.params });
    if (fail === 'throw') throw new TypeError('fetch failed');
    if (fail === 'http') return new Response('blocked', { status: 403 });
    if (fail === 'rpc') return Response.json({ jsonrpc: '2.0', id: 1, error: { code: -32600, message: 'nope' } });
    if (req.method === 'getTokenAccountsByOwner') {
      return Response.json({
        jsonrpc: '2.0',
        id: 1,
        result: {
          context: { slot: 1 },
          value: accounts.map((a, i) => ({
            pubkey: `acct${i}`,
            account: { data: { parsed: { info: { mint: a.mint, owner: req.params[0], tokenAmount: { amount: a.amount, decimals: 0 } }, type: 'account' }, program: 'spl-token-2022' }, owner: TOKEN_2022_PROGRAM },
          })),
        },
      });
    }
    const list = req.params[0] as string[];
    return Response.json({
      jsonrpc: '2.0',
      id: 1,
      result: {
        context: { slot: 1 },
        value: list.map((m) => {
          const data = mints[m];
          return data ? { owner: TOKEN_2022_PROGRAM, data: [data.toString('base64'), 'base64'], lamports: 1, executable: false } : null;
        }),
      },
    });
  };
  return { fetchImpl, seen };
}

describe('GET /api/seeker/sgt', () => {
  test('found: the SGT mint of the signed-in address, cached privately', async () => {
    const { fetchImpl, seen } = rpcMock([{ mint: OTHER_MINT, amount: '5' }, { mint: SGT_MINT, amount: '1' }], { [OTHER_MINT]: mintBytes({ group: MINT }), [SGT_MINT]: mintBytes() });
    const res = await api('/api/seeker/sgt?address=' + SAMPLE, { authorization: `Bearer ${token()}` }, { fetchImpl });
    assert.equal(res.res.status, 200, res.text);
    assert.deepEqual(res.body, { address: USER, status: 'found', mint: SGT_MINT, checkedAt: '2026-12-08T23:30:00Z', source: 'solana-rpc' });
    assert.equal(res.res.headers.get('cache-control'), 'private, max-age=300');
    // The address comes from the session, never from the query.
    assert.equal(seen[0]?.method, 'getTokenAccountsByOwner');
    assert.equal(seen[0]?.params[0], USER);
    assert.deepEqual(seen[0]?.params[1], { programId: TOKEN_2022_PROGRAM });
    assert.equal(seen[0]?.url, DEFAULT_SOLANA_RPC);
    assert.equal(seen[1]?.method, 'getMultipleAccounts');
    assert.deepEqual(seen[1]?.params[0], [OTHER_MINT, SGT_MINT]);
  });

  test('not_found: no Token-2022 accounts, empty accounts, look-alike mints', async () => {
    for (const [accounts, mints] of [
      [[], {}],
      [[{ mint: SGT_MINT, amount: '0' }], { [SGT_MINT]: mintBytes() }],
      [[{ mint: SGT_MINT, amount: '1' }], { [SGT_MINT]: mintBytes({ metadata: MINT }) }],
      [[{ mint: SGT_MINT, amount: '1' }], { [SGT_MINT]: null }],
    ] as Array<[RpcAccount[], Record<string, Buffer | null>]>) {
      const { fetchImpl, seen } = rpcMock(accounts, mints);
      const res = await api('/api/seeker/sgt', { authorization: `Bearer ${token()}` }, { fetchImpl });
      assert.equal(res.res.status, 200);
      assert.equal(res.body?.status, 'not_found');
      assert.equal(res.body?.mint, null);
      if (accounts.every((a) => a.amount === '0')) assert.equal(seen.length, 1);
    }
  });

  test('RPC trouble is a 502 rpc_unavailable; the custom RPC URL is used but never logged or returned', async () => {
    const secretUrl = 'https://rpc.example/?api-key=SECRET-RPC-KEY';
    const logged: string[] = [];
    const originalError = console.error;
    console.error = (...args: unknown[]) => logged.push(args.map(String).join(' '));
    try {
      for (const fail of ['http', 'rpc', 'throw'] as const) {
        const { fetchImpl, seen } = rpcMock([], {}, { fail });
        const res = await api('/api/seeker/sgt', { authorization: `Bearer ${token()}` }, { fetchImpl, env: { ...ENV, SOLANA_RPC_URL: secretUrl } });
        assert.equal(res.res.status, 502, fail);
        assert.equal(res.body?.error, 'rpc_unavailable');
        assert.equal(seen[0]?.url, secretUrl);
        assert.ok(!res.text.includes('SECRET-RPC-KEY'));
      }
    } finally {
      console.error = originalError;
    }
    assert.ok(logged.length === 3);
    assert.ok(logged.every((line) => !line.includes('SECRET-RPC-KEY')));
  });

  test('a slow RPC times out', async () => {
    const slow: FetchLike = (_url, init) =>
      new Promise<Response>((_resolve, reject) => {
        init?.signal?.addEventListener('abort', () => reject(init.signal?.reason));
      });
    await assert.rejects(() => checkSgt(USER, DEFAULT_SOLANA_RPC, slow, 30), { name: 'RpcError', message: 'timeout' });
  });

  test('needs a session', async () => {
    const res = await api('/api/seeker/sgt');
    assert.equal(res.res.status, 401);
    assert.equal(res.body?.error, 'sign_in_required');
    assert.equal(res.calls.length, 0);
  });
});
