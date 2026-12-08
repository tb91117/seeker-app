/**
 * Tailguard API: request handling, kept free of Vercel and Node specifics so it can be tested
 * with a mocked fetch. `api/index.ts` (Vercel) and `scripts/dev.ts` (local) both call `handle`.
 *
 * Routes:
 *   GET  /api/health        -> { ok, plan, keyConfigured, upstream, siws, sgtRpc }   (never a secret)
 *   GET  /api/cg/<path>     -> allowlisted CoinGecko call (see routes.ts); paid-plan routes need a session
 *   GET  /api/siws/nonce    -> a Sign In With Solana payload with a server-issued nonce (siws.ts)
 *   POST /api/siws/verify   -> checks the signed SIWS message, returns a 12 h session token
 *   GET  /api/seeker/sgt    -> Seeker Genesis Token check for the signed-in address (sgt.ts)
 *
 * The CoinGecko key is read from the environment, added as a request header on the server, and
 * never written to a response or a log line. Upstream response headers are dropped, except
 * content-type.
 */
import { RateLimiter } from './ratelimit';
import {
  MAX_PRICE_ADDRESSES,
  ROUTES,
  SAMPLE_WALLETS,
  SOLANA_ADDRESS,
  type CacheTimes,
  type PathParam,
  type Route,
  type Rule,
} from './routes';
import { DEFAULT_SOLANA_RPC, RpcError, checkSgt } from './sgt';
import {
  MAX_VERIFY_BODY_BYTES,
  NonceStore,
  bearerToken,
  checkSession,
  isoSeconds,
  issueNonce,
  sessionSecret,
  siwsConfig,
  verifySignIn,
} from './siws';

export interface Env {
  /** CoinGecko API key. Optional: without it the proxy calls the public, keyless API. */
  COINGECKO_API_KEY?: string;
  /** `pro` for paid plans (Analyst and up), `demo` (default) for the free Demo key. */
  COINGECKO_PLAN?: string;
  /** Best-effort per-IP limit for /api/cg/*, /api/siws/* and /api/seeker/* in one function instance (default 60). */
  RATE_LIMIT_PER_MINUTE?: string;
  /** Optional HMAC secret for SIWS nonces and sessions (at least 32 characters); else derived from the CoinGecko key. */
  SESSION_SECRET?: string;
  /** The SIWS domain (default tailguard-api.vercel.app). */
  SIWS_DOMAIN?: string;
  /** Optional mainnet RPC URL for the SGT check (it may contain a key, so it is never logged). */
  SOLANA_RPC_URL?: string;
}

export type FetchLike = (input: string, init?: RequestInit) => Promise<Response>;

export interface HandleOptions {
  /** Rate limiter to use; defaults to one shared limiter per process. */
  rateLimiter?: RateLimiter;
  /** Upstream timeout in milliseconds (default 10 000). */
  timeoutMs?: number;
  /** Clock for SIWS and sessions (tests). */
  now?: () => number;
  /** Used-nonce memory; defaults to one per process (best effort). */
  nonceStore?: NonceStore;
  /** Timeout for the whole SGT check in milliseconds (default 8 000). */
  rpcTimeoutMs?: number;
}

export const PRO_BASE = 'https://pro-api.coingecko.com/api/v3';
export const PUBLIC_BASE = 'https://api.coingecko.com/api/v3';
export const DEFAULT_RATE_LIMIT = 60;

/** Query parameter set by the vercel.json rewrite (see there); never sent upstream. */
export const ROUTE_PARAM = '__route';

/** Plan names that use the Pro API host. `pro` is the documented value; the rest are forgiving aliases. */
const PRO_PLANS = new Set(['pro', 'analyst', 'basic', 'lite', 'enterprise', 'paid']);

const MAX_PATH_LENGTH = 2048;
const SAFE_SEGMENT = /^[A-Za-z0-9_,]+$/;
const TIMEFRAMES = ['minute', 'hour', 'day'];

export interface Upstream {
  plan: 'pro' | 'demo';
  base: string;
  /** Header name and value to send, or null when calling without a key. */
  auth: { header: string; value: string } | null;
}

/** Picks the CoinGecko host and key header from the environment. */
export function upstreamFor(env: Env): Upstream {
  const key = (env.COINGECKO_API_KEY ?? '').trim();
  const plan = PRO_PLANS.has((env.COINGECKO_PLAN ?? '').trim().toLowerCase()) ? 'pro' : 'demo';
  if (!key) return { plan, base: PUBLIC_BASE, auth: null };
  return plan === 'pro'
    ? { plan, base: PRO_BASE, auth: { header: 'x-cg-pro-api-key', value: key } }
    : { plan, base: PUBLIC_BASE, auth: { header: 'x-cg-demo-api-key', value: key } };
}

let sharedLimiter: RateLimiter | undefined;
let sharedNonces: NonceStore | undefined;

function limiterFor(env: Env): RateLimiter {
  if (!sharedLimiter) {
    const configured = Number.parseInt(env.RATE_LIMIT_PER_MINUTE ?? '', 10);
    sharedLimiter = new RateLimiter(configured > 0 ? configured : DEFAULT_RATE_LIMIT);
  }
  return sharedLimiter;
}

const SIGN_IN_PATHS = new Set(['siws/nonce', 'siws/verify', 'seeker/sgt']);

export async function handle(
  request: Request,
  env: Env,
  fetchImpl: FetchLike = fetch,
  options: HandleOptions = {},
): Promise<Response> {
  const upstream = upstreamFor(env);
  try {
    const url = new URL(request.url, 'http://localhost');
    const path = apiPath(url);
    // GET only, except POST for the SIWS verify call.
    if (path === 'siws/verify') {
      if (request.method !== 'POST') return jsonError(405, 'method_not_allowed', 'Use POST.', { allow: 'POST' });
    } else if (request.method !== 'GET') {
      return jsonError(405, 'method_not_allowed', 'Only GET is supported.', { allow: 'GET' });
    }
    if (path === 'health') {
      return json(200, {
        ok: true,
        plan: upstream.plan,
        keyConfigured: upstream.auth !== null,
        upstream: new URL(upstream.base).host,
        siws: sessionSecret(env) !== null,
        sgtRpc: (env.SOLANA_RPC_URL ?? '').trim() ? 'custom' : 'default',
      });
    }
    const isCg = path !== null && path.startsWith('cg/');
    if (path === null || (!isCg && !SIGN_IN_PATHS.has(path))) {
      return jsonError(404, 'not_found', 'Unknown endpoint. Try /api/health or /api/cg/<path>.');
    }
    const limiter = options.rateLimiter ?? limiterFor(env);
    const verdict = limiter.check(clientIp(request));
    if (!verdict.allowed) {
      return jsonError(429, 'rate_limited', `Too many requests. The limit is ${limiter.limit} per minute.`, {
        'retry-after': String(verdict.retryAfterSeconds),
      });
    }
    const nowMs = (options.now ?? Date.now)();
    if (path === 'siws/nonce') return nonceResponse(env, nowMs);
    if (path === 'siws/verify') return await verifyResponse(request, env, nowMs, options.nonceStore ?? (sharedNonces ??= new NonceStore()));
    if (path === 'seeker/sgt') return await sgtResponse(request, env, fetchImpl, nowMs, options.rpcTimeoutMs ?? 8000);
    const gate = (route: Route, pathValues: Readonly<Record<string, string>>): Response | 'public' | 'private' => {
      if (!route.gated) return 'public';
      if (route.id === 'wallet_balances' && SAMPLE_WALLETS.has(pathValues.address ?? '')) return 'public';
      const session = requireSession(request, env, nowMs);
      return session instanceof Response ? session : 'private';
    };
    return await proxy(path.slice('cg/'.length), url.searchParams, upstream, fetchImpl, options.timeoutMs ?? 10_000, gate);
  } catch (error) {
    console.error('tailguard: unexpected error:', describe(error, upstream));
    return jsonError(500, 'internal_error', 'Unexpected server error.');
  }
}

const NOT_CONFIGURED = 'Sign-in is not configured on this server.';

/** The signed-in address from `Authorization: Bearer <session>`, or the 401/503 answer to send. */
function requireSession(request: Request, env: Env, nowMs: number): { address: string } | Response {
  const token = bearerToken(request.headers.get('authorization'));
  if (!token) {
    return jsonError(401, 'sign_in_required', 'Sign in with your wallet to load this data.', { 'www-authenticate': 'Bearer' });
  }
  const secret = sessionSecret(env);
  if (!secret) return jsonError(503, 'not_configured', NOT_CONFIGURED);
  const check = checkSession(secret, token, nowMs);
  if (!check.ok) {
    return jsonError(
      401,
      'session_invalid',
      check.reason === 'expired' ? 'Your sign-in has expired. Sign in again.' : 'This sign-in is not valid. Sign in again.',
      { 'www-authenticate': 'Bearer error="invalid_token"' },
    );
  }
  return { address: check.address };
}

function nonceResponse(env: Env, nowMs: number): Response {
  const secret = sessionSecret(env);
  if (!secret) return jsonError(503, 'not_configured', NOT_CONFIGURED);
  return json(200, issueNonce(secret, siwsConfig(env), nowMs));
}

/** Reads at most `max` bytes of the body as UTF-8; null when it is longer. */
async function readBody(request: Request, max: number): Promise<string | null> {
  if (!request.body) return '';
  const reader = request.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    total += value.byteLength;
    if (total > max) {
      await reader.cancel().catch(() => undefined);
      return null;
    }
    chunks.push(value);
  }
  return Buffer.concat(chunks).toString('utf8');
}

async function verifyResponse(request: Request, env: Env, nowMs: number, nonces: NonceStore): Promise<Response> {
  const secret = sessionSecret(env);
  if (!secret) return jsonError(503, 'not_configured', NOT_CONFIGURED);
  const tooLarge = () => jsonError(413, 'payload_too_large', `The body may be at most ${MAX_VERIFY_BODY_BYTES} bytes.`);
  if (Number(request.headers.get('content-length') ?? '0') > MAX_VERIFY_BODY_BYTES) return tooLarge();
  const raw = await readBody(request, MAX_VERIFY_BODY_BYTES);
  if (raw === null) return tooLarge();
  let body: unknown;
  try {
    body = JSON.parse(raw);
  } catch {
    return jsonError(400, 'bad_request', 'The body must be JSON: {"signedMessage": "<base64>", "signature": "<base64>"}.');
  }
  const result = verifySignIn(body, secret, siwsConfig(env), nowMs, nonces);
  if ('error' in result) return jsonError(result.status, result.error, result.message);
  return json(200, result);
}

async function sgtResponse(request: Request, env: Env, fetchImpl: FetchLike, nowMs: number, timeoutMs: number): Promise<Response> {
  const session = requireSession(request, env, nowMs);
  if (session instanceof Response) return session;
  const custom = (env.SOLANA_RPC_URL ?? '').trim();
  const rpcUrl = /^https:\/\/[^\s]+$/.test(custom) ? custom : DEFAULT_SOLANA_RPC;
  try {
    const result = await checkSgt(session.address, rpcUrl, fetchImpl, timeoutMs);
    return json(
      200,
      { address: session.address, status: result.status, mint: result.mint, checkedAt: isoSeconds(nowMs), source: 'solana-rpc' },
      { 'cache-control': 'private, max-age=300' },
    );
  } catch (error) {
    // Never log the RPC URL: a custom one may carry a key.
    console.error('tailguard: SGT check failed:', error instanceof RpcError ? error.message : 'unexpected error');
    return jsonError(502, 'rpc_unavailable', 'Could not check the Seeker Genesis Token right now. Try again later.');
  }
}

/**
 * The part of the path after `/api/`. On Vercel every `/api/<rest>` request is rewritten to the one
 * function at `/api` (vercel.json); the rewrite also passes `<rest>` as `__route`, in case the
 * function sees the rewritten URL instead of the original one. `__route` is always removed.
 */
function apiPath(url: URL): string | null {
  const fromRewrite = url.searchParams.get(ROUTE_PARAM);
  url.searchParams.delete(ROUTE_PARAM);
  const p = url.pathname;
  if (p.startsWith('/api/') && p !== '/api/' && p !== '/api/index') return p.slice('/api/'.length);
  return fromRewrite;
}

/** Client IP for rate limiting. Vercel sets these headers itself; clients can't spoof them there. */
function clientIp(request: Request): string {
  const real = request.headers.get('x-real-ip')?.trim();
  if (real) return real;
  return request.headers.get('x-forwarded-for')?.split(',')[0]?.trim() || 'unknown';
}

type Matched = { route: Route; pathValues: Record<string, string>; upstreamPath: string };
type Failure = { status: number; error: string; message: string };

async function proxy(
  cgPath: string,
  params: URLSearchParams,
  upstream: Upstream,
  fetchImpl: FetchLike,
  timeoutMs: number,
  gate: (route: Route, pathValues: Readonly<Record<string, string>>) => Response | 'public' | 'private',
): Promise<Response> {
  const matched = matchRoute(cgPath);
  if ('error' in matched) return jsonError(matched.status, matched.error, matched.message);
  const access = gate(matched.route, matched.pathValues);
  if (access instanceof Response) return access;
  const query = validateQuery(matched.route, matched.pathValues, params);
  if (!(query instanceof Map)) return jsonError(query.status, query.error, query.message);

  const queryString = [...query].map(([k, v]) => `${k}=${encodeURIComponent(v).replace(/%2C/g, ',')}`).join('&');
  const target = `${upstream.base}/${matched.upstreamPath}${queryString ? `?${queryString}` : ''}`;
  const headers: Record<string, string> = { accept: 'application/json' };
  if (upstream.auth) headers[upstream.auth.header] = upstream.auth.value;

  let status: number;
  let contentType: string;
  let body: string;
  try {
    // redirect: 'manual' so the key header is never replayed to another host.
    const res = await fetchImpl(target, {
      method: 'GET',
      headers,
      redirect: 'manual',
      signal: AbortSignal.timeout(timeoutMs),
    });
    status = res.status;
    contentType = res.headers.get('content-type') ?? '';
    body = await res.text();
  } catch (error) {
    const timedOut = error instanceof Error && (error.name === 'TimeoutError' || error.name === 'AbortError');
    console.error(`tailguard: upstream call failed (${matched.route.id}):`, describe(error, upstream));
    return timedOut
      ? jsonError(504, 'upstream_timeout', 'CoinGecko did not answer in time.')
      : jsonError(502, 'upstream_unreachable', 'Could not reach CoinGecko.');
  }

  if (status < 200 || status === 204 || status === 205 || (status >= 300 && status < 400)) {
    return jsonError(502, 'upstream_bad_response', `CoinGecko answered with HTTP ${status}.`);
  }
  if (!/json/i.test(contentType)) {
    return status >= 400
      ? jsonError(status, 'upstream_error', `CoinGecko answered with HTTP ${status}.`)
      : jsonError(502, 'upstream_bad_response', 'CoinGecko answered with something other than JSON.');
  }
  // Belt and braces: CoinGecko has no reason to echo the key, but never pass it on if it does.
  if (upstream.auth && body.includes(upstream.auth.value)) body = body.split(upstream.auth.value).join('[redacted]');

  return new Response(body, {
    status,
    headers: {
      'content-type': contentType,
      'cache-control':
        status !== 200 ? 'no-store' : access === 'private' ? privateCacheControl(matched.route.cache) : cacheControl(matched.route.cache),
      'x-content-type-options': 'nosniff',
    },
  });
}

export function cacheControl(cache: CacheTimes): string {
  return `public, s-maxage=${cache.sMaxAge}, stale-while-revalidate=${cache.swr}`;
}

/** Gated (signed-in) answers: only the phone may cache them, never the CDN. */
export function privateCacheControl(cache: CacheTimes): string {
  return `private, max-age=${cache.sMaxAge}`;
}

/** Finds the allowlisted route for a CoinGecko path and validates its path parameters. */
export function matchRoute(cgPath: string): Matched | Failure {
  const notAllowed: Failure = { status: 404, error: 'not_allowed', message: 'This CoinGecko path is not on the allowlist.' };
  if (cgPath.length > MAX_PATH_LENGTH) return { status: 414, error: 'path_too_long', message: 'The path is too long.' };
  const segments: string[] = [];
  for (const raw of cgPath.split('/')) {
    const segment = safeDecode(raw);
    if (segment === null || !SAFE_SEGMENT.test(segment)) return notAllowed;
    segments.push(segment);
  }
  for (const route of ROUTES) {
    if (route.path.length !== segments.length) continue;
    const pathValues: Record<string, string> = {};
    const fits = route.path.every((part, i) => {
      const segment = segments[i] as string;
      if (part.startsWith('{')) {
        pathValues[part.slice(1, -1)] = segment;
        return true;
      }
      return part === segment;
    });
    if (!fits) continue;
    for (const [name, kind] of Object.entries(route.pathParams ?? {})) {
      const problem = checkPathParam(kind, pathValues[name] ?? '');
      if (problem) return { status: 400, error: 'bad_path_param', message: `${name}: ${problem}` };
    }
    return { route, pathValues, upstreamPath: segments.join('/') };
  }
  return notAllowed;
}

function checkPathParam(kind: PathParam, value: string): string | null {
  switch (kind) {
    case 'address':
      return SOLANA_ADDRESS.test(value) ? null : 'must be a Solana base58 address (32 to 44 characters)';
    case 'mints': {
      const items = value.split(',');
      if (items.length > MAX_PRICE_ADDRESSES) return `at most ${MAX_PRICE_ADDRESSES} addresses per call`;
      return items.every((item) => SOLANA_ADDRESS.test(item))
        ? null
        : 'must be comma-separated Solana base58 addresses';
    }
    case 'timeframe':
      return TIMEFRAMES.includes(value) ? null : `must be one of ${TIMEFRAMES.join(', ')}`;
  }
}

/** Checks every query parameter against the route's allowlist; returns the upstream query. */
export function validateQuery(
  route: Route,
  pathValues: Readonly<Record<string, string>>,
  params: URLSearchParams,
): Map<string, string> | Failure {
  const bad = (message: string): Failure => ({ status: 400, error: 'bad_query', message });
  const query = new Map<string, string>();
  for (const [name, value] of params) {
    const shown = JSON.stringify(name.slice(0, 40));
    if (!Object.hasOwn(route.query, name)) return bad(`Query parameter ${shown} is not allowed on this endpoint.`);
    if (query.has(name)) return bad(`Query parameter ${shown} is repeated.`);
    const problem = checkRule(route.query[name] as Rule, value);
    if (problem) return bad(`Query parameter ${shown} ${problem}.`);
    query.set(name, value);
  }
  for (const name of route.required ?? []) {
    if (!query.has(name)) return bad(`Query parameter "${name}" is required.`);
  }
  for (const [name, value] of Object.entries(route.defaults ?? {})) {
    if (!query.has(name)) query.set(name, value);
  }
  const problem = route.check?.(pathValues, query);
  return problem ? bad(problem) : query;
}

function checkRule(rule: Rule, value: string): string | null {
  if (value === '') return 'must not be empty';
  switch (rule.type) {
    case 'bool':
      return value === 'true' || value === 'false' ? null : 'must be true or false';
    case 'enum':
      return rule.values.includes(value) ? null : `must be one of ${rule.values.join(', ')}`;
    case 'int': {
      const n = Number(value);
      return /^\d{1,10}$/.test(value) && n >= rule.min && n <= rule.max
        ? null
        : `must be a whole number from ${rule.min} to ${rule.max}`;
    }
    case 'decimal': {
      const n = Number(value);
      return /^\d{1,12}(\.\d{1,8})?$/.test(value) && n >= rule.min && n <= rule.max
        ? null
        : `must be a number from ${rule.min} to ${rule.max}`;
    }
    case 'enumList': {
      const items = value.split(',');
      return items.every((item) => rule.values.includes(item)) && new Set(items).size === items.length
        ? null
        : `must be a comma-separated list of ${rule.values.join(', ')}`;
    }
    case 'list': {
      const items = value.split(',');
      if (items.length > rule.max) return `may list at most ${rule.max} values`;
      return items.every((item) => rule.item.test(item)) ? null : 'has an invalid value';
    }
    case 'text':
      // eslint-disable-next-line no-control-regex
      return value.length <= rule.maxLength && !/[\u0000-\u001f\u007f]/.test(value)
        ? null
        : `must be at most ${rule.maxLength} characters of plain text`;
    case 'pattern':
      return rule.pattern.test(value) ? null : 'has an invalid value';
    case 'tokenSide':
      return value === 'base' || value === 'quote' || SOLANA_ADDRESS.test(value)
        ? null
        : 'must be base, quote or a Solana token address';
  }
}

function safeDecode(segment: string): string | null {
  try {
    return decodeURIComponent(segment);
  } catch {
    return null;
  }
}

/** A log-safe description of an error: its name and message, with the key masked. */
function describe(error: unknown, upstream: Upstream): string {
  const text = error instanceof Error ? `${error.name}: ${error.message}` : 'non-Error thrown';
  return upstream.auth ? text.split(upstream.auth.value).join('[redacted]') : text;
}

function json(status: number, body: unknown, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      'content-type': 'application/json; charset=utf-8',
      'cache-control': 'no-store',
      'x-content-type-options': 'nosniff',
      ...headers,
    },
  });
}

function jsonError(status: number, error: string, message: string, headers: Record<string, string> = {}): Response {
  return json(status, { error, message }, headers);
}
