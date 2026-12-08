/**
 * Sign In With Solana (SIWS) for the Tailguard app, and the short-lived session token it earns.
 *
 * Flow:
 *   1. GET  /api/siws/nonce  -> a server-issued payload (domain, statement, uri, version, chainId,
 *      nonce, issuedAt, expirationTime). The app hands it to the wallet (Seeker Connect `signIn`).
 *   2. The wallet builds the SIWS text from the payload, adds the address and signs it.
 *   3. POST /api/siws/verify {signedMessage, signature} -> checks, then a session token (12 h).
 *
 * Nothing is stored server-side: the nonce carries an HMAC over its own issue and expiry times, and
 * the session token carries an HMAC over its address and expiry. "Single use" of a nonce is
 * best effort only: used nonces are remembered in memory per function instance until they expire,
 * so another instance could accept the same signed message again within its 10-minute life. That
 * replay would only re-prove what the signer already proved (they own the address).
 *
 * The public key always comes from the address line inside the signed message, never from a
 * separate field the client sends.
 *
 * The signing secret: SESSION_SECRET if set (at least 32 characters), otherwise a key derived with
 * HKDF-SHA256 from COINGECKO_API_KEY (info "tailguard-session-v1"), so a deploy needs no extra
 * setting. The derived key reveals nothing about the API key. Neither value is ever logged or sent.
 */
import { createHmac, createPublicKey, hkdfSync, randomBytes, timingSafeEqual, verify as cryptoVerify } from 'node:crypto';
import { decodeAddress } from './base58';

export interface SiwsEnv {
  SESSION_SECRET?: string;
  COINGECKO_API_KEY?: string;
  /** The domain wallets show and sign (default tailguard-api.vercel.app, the app's identity URI host). */
  SIWS_DOMAIN?: string;
}

export const DEFAULT_SIWS_DOMAIN = 'tailguard-api.vercel.app';
export const SIWS_STATEMENT = 'Sign in to Tailguard. This proves you own this address. It costs nothing and moves no funds.';
export const SIWS_VERSION = '1';
export const SIWS_CHAIN_ID = 'solana:mainnet';
const ACCEPTED_CHAIN_IDS = new Set(['solana:mainnet', 'mainnet']);

/** How long a sign-in request (nonce) is valid. */
export const NONCE_TTL_MS = 10 * 60 * 1000;
/** How long a session token is valid. */
export const SESSION_TTL_MS = 12 * 60 * 60 * 1000;
/** Allowed clock difference between the server, the phone and the wallet. */
export const CLOCK_SKEW_MS = 60 * 1000;
/** Largest verify body accepted. */
export const MAX_VERIFY_BODY_BYTES = 8 * 1024;
const MAX_MESSAGE_BYTES = 4 * 1024;
const MIN_SECRET_LENGTH = 32;

const HEADER_SUFFIX = ' wants you to sign in with your Solana account:';
const FIELD_LINE = /^(URI|Version|Chain ID|Nonce|Issued At|Expiration Time|Not Before|Request ID): (.*)$/;
const NONCE_FORMAT = /^[0-9a-f]{64}$/;
const ISO_INSTANT = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,9})?(Z|[+-]\d{2}:\d{2})$/;

export interface SiwsConfig {
  domain: string;
  uri: string;
}

export function siwsConfig(env: SiwsEnv): SiwsConfig {
  const configured = (env.SIWS_DOMAIN ?? '').trim().toLowerCase();
  const domain = /^[a-z0-9.-]{1,253}(:\d{1,5})?$/.test(configured) ? configured : DEFAULT_SIWS_DOMAIN;
  return { domain, uri: `https://${domain}` };
}

/** The HMAC key for nonces and sessions, or null when neither SESSION_SECRET nor a CoinGecko key is set. */
export function sessionSecret(env: SiwsEnv): Buffer | null {
  const explicit = (env.SESSION_SECRET ?? '').trim();
  if (explicit.length >= MIN_SECRET_LENGTH) return Buffer.from(explicit, 'utf8');
  const apiKey = (env.COINGECKO_API_KEY ?? '').trim();
  if (!apiKey) return null;
  return Buffer.from(hkdfSync('sha256', Buffer.from(apiKey, 'utf8'), Buffer.from('tailguard', 'utf8'), 'tailguard-session-v1', 32));
}

/** ISO 8601 without milliseconds ("2026-12-08T23:30:00Z"), the most widely accepted form. */
export function isoSeconds(ms: number): string {
  return new Date(Math.floor(ms / 1000) * 1000).toISOString().replace('.000Z', 'Z');
}

function hmac(secret: Buffer, text: string): Buffer {
  return createHmac('sha256', secret).update(text, 'utf8').digest();
}

function nonceMac(secret: Buffer, random: string, issuedAt: string, expirationTime: string, domain: string): string {
  return hmac(secret, `siws-nonce|v1|${random}|${issuedAt}|${expirationTime}|${domain}`).subarray(0, 16).toString('hex');
}

export interface NoncePayload {
  domain: string;
  statement: string;
  uri: string;
  version: string;
  chainId: string;
  nonce: string;
  issuedAt: string;
  expirationTime: string;
}

export function issueNonce(secret: Buffer, config: SiwsConfig, nowMs: number, random: Buffer = randomBytes(16)): NoncePayload {
  const issuedAt = isoSeconds(nowMs);
  const expirationTime = isoSeconds(nowMs + NONCE_TTL_MS);
  const rand = random.toString('hex');
  return {
    domain: config.domain,
    statement: SIWS_STATEMENT,
    uri: config.uri,
    version: SIWS_VERSION,
    chainId: SIWS_CHAIN_ID,
    nonce: rand + nonceMac(secret, rand, issuedAt, expirationTime, config.domain),
    issuedAt,
    expirationTime,
  };
}

/** True when the nonce was issued by this server for exactly these times and domain. */
export function nonceIsValid(secret: Buffer, nonce: string, issuedAt: string, expirationTime: string, domain: string): boolean {
  if (!NONCE_FORMAT.test(nonce)) return false;
  const expected = Buffer.from(nonceMac(secret, nonce.slice(0, 32), issuedAt, expirationTime, domain), 'hex');
  const given = Buffer.from(nonce.slice(32), 'hex');
  return given.length === expected.length && timingSafeEqual(given, expected);
}

export interface SiwsMessage {
  domain: string;
  address: string;
  statement?: string;
  uri?: string;
  version?: string;
  chainId?: string;
  nonce?: string;
  issuedAt?: string;
  expirationTime?: string;
  notBefore?: string;
  requestId?: string;
  resources: string[];
}

const FIELD_KEYS: Readonly<Record<string, keyof SiwsMessage>> = {
  URI: 'uri',
  Version: 'version',
  'Chain ID': 'chainId',
  Nonce: 'nonce',
  'Issued At': 'issuedAt',
  'Expiration Time': 'expirationTime',
  'Not Before': 'notBefore',
  'Request ID': 'requestId',
};

/**
 * Parses the SIWS text the way MWA's SignInWithSolana.Payload builds it (mobile-wallet-adapter-common
 * 2.1.1, toV1Message): "<domain> wants you to sign in with your Solana account:\n<address>", then
 * optionally "\n\n<statement>", then "\n\n" and one "Key: value" line per field, and "Resources:"
 * followed by "- <uri>" lines. Returns null for anything that doesn't fit.
 */
export function parseSiwsMessage(text: string): SiwsMessage | null {
  const lines = text.replace(/\r\n/g, '\n').split('\n');
  const header = lines[0] ?? '';
  if (!header.endsWith(HEADER_SUFFIX)) return null;
  const domain = header.slice(0, -HEADER_SUFFIX.length);
  const address = (lines[1] ?? '').trim();
  if (!domain || !address) return null;
  const message: SiwsMessage = { domain, address, resources: [] };
  const statement: string[] = [];
  let seenField = false;
  let inResources = false;
  for (const line of lines.slice(2)) {
    if (line === '') continue;
    if (inResources) {
      if (!line.startsWith('- ')) return null;
      message.resources.push(line.slice(2));
      continue;
    }
    if (line === 'Resources:') {
      inResources = true;
      seenField = true;
      continue;
    }
    const field = FIELD_LINE.exec(line);
    if (field) {
      const key = FIELD_KEYS[field[1] as string] as keyof SiwsMessage;
      if (message[key] !== undefined) return null; // a repeated field
      (message as unknown as Record<string, string>)[key] = field[2] as string;
      seenField = true;
      continue;
    }
    if (seenField) return null; // free text after the fields
    statement.push(line);
  }
  if (statement.length > 0) message.statement = statement.join('\n');
  return message;
}

export type VerifyFailure = { status: number; error: string; message: string };
export type VerifySuccess = { address: string; session: string; expiresAt: string };

/** Remembers used nonces until they expire (best effort, one instance). */
export class NonceStore {
  private readonly used = new Map<string, number>();
  constructor(private readonly maxEntries = 10_000) {}

  /** Returns false if the nonce was already used; otherwise records it. */
  claim(nonce: string, expiresAtMs: number, nowMs: number): boolean {
    if (this.used.has(nonce)) return false;
    if (this.used.size >= this.maxEntries) {
      for (const [key, until] of this.used) if (until < nowMs) this.used.delete(key);
      while (this.used.size >= this.maxEntries) {
        const oldest = this.used.keys().next().value;
        if (oldest === undefined) break;
        this.used.delete(oldest);
      }
    }
    this.used.set(nonce, expiresAtMs);
    return true;
  }
}

/** Standard or URL-safe base64, padded or not. Null if it isn't base64. */
export function decodeBase64(value: unknown): Buffer | null {
  if (typeof value !== 'string' || value.length === 0 || value.length > 16_384) return null;
  const normal = value.replace(/-/g, '+').replace(/_/g, '/');
  if (!/^[A-Za-z0-9+/]+={0,2}$/.test(normal)) return null;
  const unpadded = normal.replace(/=+$/, '');
  if (unpadded.length % 4 === 1) return null;
  return Buffer.from(unpadded, 'base64');
}

function ed25519Verify(publicKey: Uint8Array, message: Buffer, signature: Buffer): boolean {
  try {
    const key = createPublicKey({
      key: { kty: 'OKP', crv: 'Ed25519', x: Buffer.from(publicKey).toString('base64url') },
      format: 'jwk',
    });
    return cryptoVerify(null, message, key, signature);
  } catch {
    return false;
  }
}

function parseInstant(value: string | undefined): number | null {
  if (value === undefined || !ISO_INSTANT.test(value)) return null;
  const ms = Date.parse(value);
  return Number.isFinite(ms) ? ms : null;
}

/** Checks a signed SIWS message (the parsed JSON body of /api/siws/verify) and issues a session. */
export function verifySignIn(
  body: unknown,
  secret: Buffer,
  config: SiwsConfig,
  nowMs: number,
  nonces: NonceStore,
): VerifySuccess | VerifyFailure {
  const fail = (status: number, error: string, message: string): VerifyFailure => ({ status, error, message });
  if (typeof body !== 'object' || body === null || Array.isArray(body)) {
    return fail(400, 'bad_request', 'Send JSON: {"signedMessage": "<base64>", "signature": "<base64>"}.');
  }
  const fields = body as Record<string, unknown>;
  let messageBytes = decodeBase64(fields.signedMessage);
  let signature = decodeBase64(fields.signature);
  if (!messageBytes || !signature) return fail(400, 'bad_request', 'signedMessage and signature must be base64 strings.');
  // Some wallets return a "signed payload" (message || signature) instead of a bare signature.
  if (signature.length > 64) signature = signature.subarray(signature.length - 64);
  if (signature.length !== 64) return fail(400, 'bad_request', 'The signature must be 64 bytes (ed25519).');
  if (messageBytes.length > 64 && messageBytes.subarray(messageBytes.length - 64).equals(signature)) {
    messageBytes = messageBytes.subarray(0, messageBytes.length - 64);
  }
  if (messageBytes.length === 0 || messageBytes.length > MAX_MESSAGE_BYTES) return fail(400, 'bad_request', 'The signed message is empty or too long.');
  let text: string;
  try {
    text = new TextDecoder('utf-8', { fatal: true }).decode(messageBytes);
  } catch {
    return fail(400, 'bad_request', 'The signed message is not UTF-8 text.');
  }
  const message = parseSiwsMessage(text);
  if (!message) return fail(400, 'bad_request', 'The signed message is not a Sign In With Solana message.');
  const publicKey = decodeAddress(message.address);
  if (!publicKey) return fail(400, 'bad_request', 'The signed message does not contain a Solana address.');

  if (message.domain.toLowerCase() !== config.domain) return fail(401, 'wrong_domain', `The message must be for ${config.domain}.`);
  if (message.uri !== undefined && message.uri !== config.uri) return fail(401, 'wrong_domain', `The message URI must be ${config.uri}.`);
  if (message.chainId !== undefined && !ACCEPTED_CHAIN_IDS.has(message.chainId)) {
    return fail(401, 'wrong_chain', 'The message must be for Solana mainnet.');
  }
  const { nonce, issuedAt, expirationTime } = message;
  if (nonce === undefined || issuedAt === undefined || expirationTime === undefined) {
    return fail(401, 'bad_nonce', 'The message needs the nonce, issue time and expiry from /api/siws/nonce.');
  }
  if (!nonceIsValid(secret, nonce, issuedAt, expirationTime, config.domain)) {
    return fail(401, 'bad_nonce', 'This sign-in request was not issued by this server. Start again.');
  }
  const issuedMs = parseInstant(issuedAt);
  const expiresMs = parseInstant(expirationTime);
  if (issuedMs === null || expiresMs === null) return fail(401, 'bad_nonce', 'The message times are not valid.');
  if (nowMs > expiresMs + CLOCK_SKEW_MS) return fail(401, 'siws_expired', 'This sign-in request has expired. Start again.');
  if (issuedMs > nowMs + CLOCK_SKEW_MS) return fail(401, 'siws_expired', 'This sign-in request is not valid yet. Check the phone clock.');
  if (message.notBefore !== undefined) {
    const notBeforeMs = parseInstant(message.notBefore);
    if (notBeforeMs === null || notBeforeMs > nowMs + CLOCK_SKEW_MS) return fail(401, 'siws_expired', 'This sign-in request is not valid yet.');
  }
  if (!ed25519Verify(publicKey, messageBytes, signature)) {
    return fail(401, 'invalid_signature', 'The signature does not match the address in the message.');
  }
  if (!nonces.claim(nonce, expiresMs + CLOCK_SKEW_MS, nowMs)) {
    return fail(409, 'nonce_used', 'This sign-in request was already used. Start again.');
  }
  const session = issueSession(secret, message.address, nowMs);
  return { address: message.address, session: session.token, expiresAt: session.expiresAt };
}

function sessionMac(secret: Buffer, address: string, expSec: number): string {
  return hmac(secret, `session|v1|${address}|${expSec}`).toString('base64url');
}

export function issueSession(secret: Buffer, address: string, nowMs: number): { token: string; expiresAt: string } {
  const expSec = Math.floor((nowMs + SESSION_TTL_MS) / 1000);
  return { token: `v1.${address}.${expSec}.${sessionMac(secret, address, expSec)}`, expiresAt: isoSeconds(expSec * 1000) };
}

export type SessionCheck = { ok: true; address: string; expiresAtMs: number } | { ok: false; reason: 'malformed' | 'bad_mac' | 'expired' };

export function checkSession(secret: Buffer, token: string, nowMs: number): SessionCheck {
  const parts = token.split('.');
  if (parts.length !== 4 || parts[0] !== 'v1') return { ok: false, reason: 'malformed' };
  const [, address, exp, mac] = parts as [string, string, string, string];
  if (!decodeAddress(address) || !/^\d{1,12}$/.test(exp) || !/^[A-Za-z0-9_-]{43}$/.test(mac)) return { ok: false, reason: 'malformed' };
  const expSec = Number(exp);
  const expected = Buffer.from(sessionMac(secret, address, expSec), 'base64url');
  const given = Buffer.from(mac, 'base64url');
  if (given.length !== expected.length || !timingSafeEqual(given, expected)) return { ok: false, reason: 'bad_mac' };
  if (expSec * 1000 <= nowMs) return { ok: false, reason: 'expired' };
  return { ok: true, address, expiresAtMs: expSec * 1000 };
}

/** "Bearer <token>" from an Authorization header, or null. */
export function bearerToken(header: string | null): string | null {
  if (!header) return null;
  const match = /^Bearer\s+(\S{1,512})\s*$/i.exec(header.trim());
  return match ? (match[1] as string) : null;
}
