import assert from 'node:assert/strict';
import { generateKeyPairSync, sign, type KeyObject } from 'node:crypto';
import { describe, test } from 'node:test';
import { base58Decode, base58Encode, decodeAddress } from '../lib/base58';
import { handle, type Env, type FetchLike } from '../lib/proxy';
import { RateLimiter } from '../lib/ratelimit';
import {
  CLOCK_SKEW_MS,
  NONCE_TTL_MS,
  NonceStore,
  SESSION_TTL_MS,
  SIWS_STATEMENT,
  bearerToken,
  checkSession,
  issueNonce,
  issueSession,
  nonceIsValid,
  parseSiwsMessage,
  sessionSecret,
  siwsConfig,
  type NoncePayload,
} from '../lib/siws';

const KEY = 'FAKE-test-key-not-real-7f3a9c';
const ENV: Env = { COINGECKO_API_KEY: KEY, COINGECKO_PLAN: 'pro' };
const NOW = Date.parse('2026-12-08T23:30:00Z');
const DOMAIN = 'tailguard-api.vercel.app';

/** The SIWS text exactly as MWA's SignInWithSolana.Payload.toV1Message lays it out. */
function siwsText(p: Partial<NoncePayload> & { domain: string; address: string; notBefore?: string; requestId?: string; resources?: string[] }): string {
  let text = `${p.domain} wants you to sign in with your Solana account:\n${p.address}`;
  if (p.statement) text += `\n\n${p.statement}`;
  const fields: string[] = [];
  if (p.uri) fields.push(`URI: ${p.uri}`);
  if (p.version) fields.push(`Version: ${p.version}`);
  if (p.chainId) fields.push(`Chain ID: ${p.chainId}`);
  if (p.nonce) fields.push(`Nonce: ${p.nonce}`);
  if (p.issuedAt) fields.push(`Issued At: ${p.issuedAt}`);
  if (p.expirationTime) fields.push(`Expiration Time: ${p.expirationTime}`);
  if (p.notBefore) fields.push(`Not Before: ${p.notBefore}`);
  if (p.requestId) fields.push(`Request ID: ${p.requestId}`);
  if (p.resources?.length) fields.push('Resources:', ...p.resources.map((r) => `- ${r}`));
  if (fields.length) text += `\n\n${fields.join('\n')}`;
  return text;
}

function keypair(): { address: string; privateKey: KeyObject } {
  const { publicKey, privateKey } = generateKeyPairSync('ed25519');
  const x = publicKey.export({ format: 'jwk' }).x as string;
  return { address: base58Encode(Buffer.from(x, 'base64url')), privateKey };
}

const limiter = () => new RateLimiter(10_000);

async function api(
  path: string,
  init: RequestInit = {},
  { env = ENV, now = NOW, nonceStore = new NonceStore(), fetchImpl }: { env?: Env; now?: number; nonceStore?: NonceStore; fetchImpl?: FetchLike } = {},
) {
  const headers = new Headers(init.headers);
  headers.set('x-real-ip', '203.0.113.9');
  const calls: string[] = [];
  const mock: FetchLike =
    fetchImpl ??
    (async (url) => {
      calls.push(url);
      return new Response(JSON.stringify({ data: 'ok' }), { status: 200, headers: { 'content-type': 'application/json' } });
    });
  const res = await handle(new Request(`https://${DOMAIN}${path}`, { ...init, headers }), env, mock, {
    rateLimiter: limiter(),
    now: () => now,
    nonceStore,
  });
  const text = await res.text();
  return { res, text, calls, body: text ? (JSON.parse(text) as Record<string, unknown>) : null };
}

/** Gets a nonce, signs it like a wallet would and returns the verify body. */
async function signedBody(
  opts: { env?: Env; now?: number; mutate?: (p: NoncePayload & { address: string }) => Record<string, unknown>; signer?: KeyObject } = {},
) {
  const { address, privateKey } = keypair();
  const nonce = await api('/api/siws/nonce', {}, { env: opts.env, now: opts.now });
  assert.equal(nonce.res.status, 200);
  const payload = { ...(nonce.body as unknown as NoncePayload), address };
  const fields = opts.mutate ? opts.mutate(payload) : payload;
  const message = Buffer.from(siwsText(fields as Parameters<typeof siwsText>[0]), 'utf8');
  const signature = sign(null, message, opts.signer ?? privateKey);
  return { address, message, signature, payload };
}

function verifyInit(body: unknown): RequestInit {
  return { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) };
}

describe('base58', () => {
  test('round-trips addresses and keeps leading zero bytes', () => {
    const zeros = base58Decode('11111111111111111111111111111111');
    assert.deepEqual(zeros, new Uint8Array(32));
    for (const address of ['So11111111111111111111111111111111111111112', 'GT22s89nU4iWFkNXj1Bw6uYhJJWDRPpShHt4Bk8f99Te', '86xCnPeV69n6t3DnyGvkKobf9FdN2H9oiVDdaMpo2MMY']) {
      const bytes = decodeAddress(address);
      assert.ok(bytes, address);
      assert.equal(bytes.length, 32);
      assert.equal(base58Encode(bytes), address);
    }
    assert.equal(base58Encode(new Uint8Array([0, 0, 1])), '112');
  });

  test('rejects characters outside the alphabet and wrong lengths', () => {
    for (const bad of ['0OIl', 'abc!', '', 'So1111111111111111111111111111111111111111O']) assert.equal(decodeAddress(bad), null, bad);
    assert.equal(decodeAddress('1111'), null);
  });
});

describe('SIWS message parsing (MWA layout)', () => {
  const address = 'So11111111111111111111111111111111111111112';

  test('reads every field, the statement and resources', () => {
    const text = siwsText({
      domain: DOMAIN,
      address,
      statement: SIWS_STATEMENT,
      uri: `https://${DOMAIN}`,
      version: '1',
      chainId: 'solana:mainnet',
      nonce: 'abc12345',
      issuedAt: '2026-12-08T23:30:00Z',
      expirationTime: '2026-12-08T23:40:00Z',
      notBefore: '2026-12-08T23:30:00Z',
      requestId: 'r1',
      resources: ['https://a.example/1', 'https://b.example/2'],
    });
    assert.deepEqual(parseSiwsMessage(text), {
      domain: DOMAIN,
      address,
      statement: SIWS_STATEMENT,
      uri: `https://${DOMAIN}`,
      version: '1',
      chainId: 'solana:mainnet',
      nonce: 'abc12345',
      issuedAt: '2026-12-08T23:30:00Z',
      expirationTime: '2026-12-08T23:40:00Z',
      notBefore: '2026-12-08T23:30:00Z',
      requestId: 'r1',
      resources: ['https://a.example/1', 'https://b.example/2'],
    });
  });

  test('works without a statement and with a trailing newline', () => {
    const parsed = parseSiwsMessage(`${siwsText({ domain: DOMAIN, address, nonce: 'abc12345' })}\n`);
    assert.equal(parsed?.statement, undefined);
    assert.equal(parsed?.nonce, 'abc12345');
  });

  test('rejects other texts, repeated fields and text after the fields', () => {
    assert.equal(parseSiwsMessage('hello'), null);
    assert.equal(parseSiwsMessage(`${DOMAIN} wants you to sign in with your Ethereum account:\n${address}`), null);
    assert.equal(parseSiwsMessage(`${siwsText({ domain: DOMAIN, address, nonce: 'abc12345' })}\nNonce: other123`), null);
    assert.equal(parseSiwsMessage(`${siwsText({ domain: DOMAIN, address, nonce: 'abc12345' })}\nsurprise`), null);
    assert.equal(parseSiwsMessage(`${siwsText({ domain: DOMAIN, address, resources: ['x'] })}\nnot a resource`), null);
  });
});

describe('nonce', () => {
  const secret = sessionSecret(ENV) as Buffer;
  const config = siwsConfig(ENV);

  test('payload fields, alphanumeric nonce and a 10-minute life', () => {
    const p = issueNonce(secret, config, NOW);
    assert.equal(p.domain, DOMAIN);
    assert.equal(p.uri, `https://${DOMAIN}`);
    assert.equal(p.statement, SIWS_STATEMENT);
    assert.equal(p.version, '1');
    assert.equal(p.chainId, 'solana:mainnet');
    assert.match(p.nonce, /^[A-Za-z0-9]{8,}$/);
    assert.equal(p.issuedAt, '2026-12-08T23:30:00Z');
    assert.equal(Date.parse(p.expirationTime) - Date.parse(p.issuedAt), NONCE_TTL_MS);
    assert.ok(nonceIsValid(secret, p.nonce, p.issuedAt, p.expirationTime, DOMAIN));
  });

  test('the MAC binds the times, the domain and the secret', () => {
    const p = issueNonce(secret, config, NOW);
    assert.ok(!nonceIsValid(secret, p.nonce, p.issuedAt, '2026-12-09T23:40:00Z', DOMAIN));
    assert.ok(!nonceIsValid(secret, p.nonce, '2026-12-08T23:31:00Z', p.expirationTime, DOMAIN));
    assert.ok(!nonceIsValid(secret, p.nonce, p.issuedAt, p.expirationTime, 'evil.example'));
    assert.ok(!nonceIsValid(Buffer.alloc(32, 7), p.nonce, p.issuedAt, p.expirationTime, DOMAIN));
    const flipped = p.nonce.slice(0, 63) + (p.nonce.endsWith('0') ? '1' : '0');
    assert.ok(!nonceIsValid(secret, flipped, p.issuedAt, p.expirationTime, DOMAIN));
  });

  test('GET /api/siws/nonce answers no-store; POST is 405; no secret is 503', async () => {
    const ok = await api('/api/siws/nonce');
    assert.equal(ok.res.status, 200);
    assert.equal(ok.res.headers.get('cache-control'), 'no-store');
    assert.equal(ok.calls.length, 0);
    const secretHex = (sessionSecret(ENV) as Buffer).toString('hex');
    assert.ok(!ok.text.includes(KEY) && !ok.text.includes(secretHex));
    const post = await api('/api/siws/nonce', { method: 'POST', body: '{}' });
    assert.equal(post.res.status, 405);
    assert.equal(post.res.headers.get('allow'), 'GET');
    const off = await api('/api/siws/nonce', {}, { env: {} });
    assert.equal(off.res.status, 503);
    assert.equal(off.body?.error, 'not_configured');
  });

  test('SIWS_DOMAIN changes the domain and URI', async () => {
    const { body } = await api('/api/siws/nonce', {}, { env: { ...ENV, SIWS_DOMAIN: 'Staging.Example.com' } });
    assert.equal(body?.domain, 'staging.example.com');
    assert.equal(body?.uri, 'https://staging.example.com');
  });

  test('the secret: SESSION_SECRET when long enough, else derived from the CoinGecko key', () => {
    const derived = sessionSecret({ COINGECKO_API_KEY: KEY });
    assert.ok(derived && derived.length === 32);
    assert.ok(!derived.toString('utf8').includes(KEY));
    assert.deepEqual(sessionSecret({ COINGECKO_API_KEY: ` ${KEY} ` }), derived);
    assert.deepEqual(sessionSecret({ COINGECKO_API_KEY: KEY, SESSION_SECRET: 'short' }), derived);
    assert.deepEqual(sessionSecret({ SESSION_SECRET: 's'.repeat(32) }), Buffer.from('s'.repeat(32)));
    assert.equal(sessionSecret({}), null);
  });
});

describe('POST /api/siws/verify', () => {
  test('a wallet-signed message earns a 12 h session that opens a gated route', async () => {
    const store = new NonceStore();
    const { address, message, signature } = await signedBody();
    const res = await api('/api/siws/verify', verifyInit({ address, signedMessage: message.toString('base64'), signature: signature.toString('base64') }), { nonceStore: store });
    assert.equal(res.res.status, 200, res.text);
    assert.equal(res.res.headers.get('cache-control'), 'no-store');
    assert.equal(res.body?.address, address);
    assert.equal(Date.parse(res.body?.expiresAt as string), Math.floor((NOW + SESSION_TTL_MS) / 1000) * 1000);
    const session = res.body?.session as string;
    assert.match(session, /^v1\./);
    const gated = await api(`/api/cg/onchain/wallets/${address}/balances`, { headers: { authorization: `Bearer ${session}` } });
    assert.equal(gated.res.status, 200);
    assert.equal(gated.res.headers.get('cache-control'), 'private, max-age=30');
  });

  test('accepts the signed-payload form (message || signature) and URL-safe base64', async () => {
    const { message, signature } = await signedBody();
    const payload = Buffer.concat([message, signature]);
    const res = await api('/api/siws/verify', verifyInit({ signedMessage: payload.toString('base64url'), signature: payload.toString('base64') }));
    assert.equal(res.res.status, 200, res.text);
  });

  test('accepts "mainnet" as the chain and a message without optional fields', async () => {
    const { message, signature } = await signedBody({
      mutate: (p) => ({ domain: p.domain, address: p.address, chainId: 'mainnet', nonce: p.nonce, issuedAt: p.issuedAt, expirationTime: p.expirationTime }),
    });
    const res = await api('/api/siws/verify', verifyInit({ signedMessage: message.toString('base64'), signature: signature.toString('base64') }));
    assert.equal(res.res.status, 200, res.text);
  });

  // [name, how to change the signed fields, expected status, expected error]
  const failures: Array<[string, (p: NoncePayload & { address: string }) => Record<string, unknown>, number, string]> = [
    ['another domain', (p) => ({ ...p, domain: 'evil.example' }), 401, 'wrong_domain'],
    ['another URI', (p) => ({ ...p, uri: 'https://evil.example' }), 401, 'wrong_domain'],
    ['devnet', (p) => ({ ...p, chainId: 'solana:devnet' }), 401, 'wrong_chain'],
    ['a made-up nonce', (p) => ({ ...p, nonce: 'a'.repeat(64) }), 401, 'bad_nonce'],
    ['a short nonce', (p) => ({ ...p, nonce: 'abc12345' }), 401, 'bad_nonce'],
    ['no nonce', (p) => ({ ...p, nonce: undefined }), 401, 'bad_nonce'],
    ['a stretched expiry', (p) => ({ ...p, expirationTime: '2026-12-31T00:00:00Z' }), 401, 'bad_nonce'],
    ['no address line', (p) => ({ ...p, address: 'not-an-address' }), 400, 'bad_request'],
  ];
  for (const [name, mutate, status, error] of failures) {
    test(`rejects ${name} with ${status} ${error}`, async () => {
      const { message, signature } = await signedBody({ mutate });
      const res = await api('/api/siws/verify', verifyInit({ signedMessage: message.toString('base64'), signature: signature.toString('base64') }));
      assert.equal(res.res.status, status, res.text);
      assert.equal(res.body?.error, error);
      assert.equal(res.body?.session, undefined);
    });
  }

  test('rejects a signature from another key (the key comes from the message address only)', async () => {
    const other = keypair();
    const { address, message, signature } = await signedBody({ signer: other.privateKey });
    const res = await api('/api/siws/verify', verifyInit({ address: other.address, signedMessage: message.toString('base64'), signature: signature.toString('base64') }));
    assert.equal(res.res.status, 401);
    assert.equal(res.body?.error, 'invalid_signature');
    assert.notEqual(address, other.address);
  });

  test('rejects a changed message (signature over different bytes)', async () => {
    const { message, signature } = await signedBody();
    const changed = Buffer.from(message.toString('utf8').replace('costs nothing', 'costs a lot'), 'utf8');
    const res = await api('/api/siws/verify', verifyInit({ signedMessage: changed.toString('base64'), signature: signature.toString('base64') }));
    assert.equal(res.res.status, 401);
    assert.equal(res.body?.error, 'invalid_signature');
  });

  test('expired, not yet valid and reused requests', async () => {
    const { message, signature } = await signedBody();
    const body = verifyInit({ signedMessage: message.toString('base64'), signature: signature.toString('base64') });
    const late = await api('/api/siws/verify', body, { now: NOW + NONCE_TTL_MS + CLOCK_SKEW_MS + 1000 });
    assert.equal(late.res.status, 401);
    assert.equal(late.body?.error, 'siws_expired');
    const early = await api('/api/siws/verify', body, { now: NOW - CLOCK_SKEW_MS - 1000 });
    assert.equal(early.res.status, 401);
    assert.equal(early.body?.error, 'siws_expired');
    const store = new NonceStore();
    const first = await api('/api/siws/verify', body, { nonceStore: store });
    assert.equal(first.res.status, 200);
    const again = await api('/api/siws/verify', body, { nonceStore: store });
    assert.equal(again.res.status, 409);
    assert.equal(again.body?.error, 'nonce_used');
  });

  test('bad bodies are 400, big ones 413, GET is 405, no secret is 503', async () => {
    for (const raw of ['not json', '[]', '{}', '{"signedMessage":"%%%","signature":"AAAA"}', JSON.stringify({ signedMessage: 'aGVsbG8=', signature: 'AAAA' })]) {
      const res = await api('/api/siws/verify', { method: 'POST', body: raw });
      assert.equal(res.res.status, 400, raw);
      assert.equal(res.body?.error, 'bad_request');
    }
    const notSiws = await api('/api/siws/verify', verifyInit({ signedMessage: Buffer.from('hello').toString('base64'), signature: Buffer.alloc(64).toString('base64') }));
    assert.equal(notSiws.body?.error, 'bad_request');
    const big = await api('/api/siws/verify', { method: 'POST', body: JSON.stringify({ signedMessage: 'A'.repeat(9000), signature: 'A' }) });
    assert.equal(big.res.status, 413);
    const get = await api('/api/siws/verify');
    assert.equal(get.res.status, 405);
    assert.equal(get.res.headers.get('allow'), 'POST');
    const { message, signature } = await signedBody();
    const off = await api('/api/siws/verify', verifyInit({ signedMessage: message.toString('base64'), signature: signature.toString('base64') }), { env: {} });
    assert.equal(off.res.status, 503);
    assert.equal(off.body?.error, 'not_configured');
  });

  test('POST stays 405 everywhere else', async () => {
    for (const path of ['/api/health', '/api/cg/simple/price?ids=solana&vs_currencies=usd', '/api/seeker/sgt', '/api/nope']) {
      const res = await api(path, { method: 'POST', body: '{}' });
      assert.equal(res.res.status, 405, path);
    }
  });
});

describe('session token', () => {
  const secret = sessionSecret(ENV) as Buffer;
  const address = '86xCnPeV69n6t3DnyGvkKobf9FdN2H9oiVDdaMpo2MMY';

  test('round trip, expiry and tampering', () => {
    const { token } = issueSession(secret, address, NOW);
    assert.deepEqual(checkSession(secret, token, NOW + 1000), { ok: true, address, expiresAtMs: Math.floor((NOW + SESSION_TTL_MS) / 1000) * 1000 });
    assert.deepEqual(checkSession(secret, token, NOW + SESSION_TTL_MS + 1000), { ok: false, reason: 'expired' });
    const [v, , exp, mac] = token.split('.');
    assert.deepEqual(checkSession(secret, [v, 'So11111111111111111111111111111111111111112', exp, mac].join('.'), NOW), { ok: false, reason: 'bad_mac' });
    assert.deepEqual(checkSession(secret, [v, address, String(Number(exp) + 3600), mac].join('.'), NOW), { ok: false, reason: 'bad_mac' });
    assert.deepEqual(checkSession(Buffer.alloc(32, 1), token, NOW), { ok: false, reason: 'bad_mac' });
    for (const bad of ['', 'v1', 'v2.a.b.c', `v1.${address}.x.${mac}`, `v1.nope.${exp}.${mac}`, `${token}.extra`]) {
      assert.equal(checkSession(secret, bad, NOW).ok, false, bad);
    }
  });

  test('bearer header parsing', () => {
    assert.equal(bearerToken('Bearer abc.def'), 'abc.def');
    assert.equal(bearerToken('bearer   abc '), 'abc');
    assert.equal(bearerToken('Basic abc'), null);
    assert.equal(bearerToken(null), null);
    assert.equal(bearerToken('Bearer a b'), null);
  });
});
