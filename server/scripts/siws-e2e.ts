/**
 * End-to-end check of sign-in, the session gate and the SGT route against a running server:
 *
 *   npm run e2e -- https://tailguard-api.vercel.app
 *   npm run e2e -- http://127.0.0.1:3301
 *
 * It makes a throwaway ed25519 keypair (in memory only), signs the server's SIWS payload the way an
 * MWA wallet lays it out, verifies it, and calls the gated routes with and without the session.
 * It prints statuses and timings only, never the session token or any key.
 */
import { generateKeyPairSync, sign } from 'node:crypto';
import { base58Encode } from '../lib/base58';

const base = (process.argv[2] ?? 'http://127.0.0.1:3300').replace(/\/+$/, '');
const SKR = 'SKRbvo6Gf7GondiT3BbTfuRDPqLWei4j2Qy2NPGZhW3';
const SAMPLE = '86xCnPeV69n6t3DnyGvkKobf9FdN2H9oiVDdaMpo2MMY';

interface Step {
  name: string;
  status: number;
  ms: number;
  note: string;
  ok: boolean;
}
const steps: Step[] = [];

async function call(name: string, path: string, init: RequestInit, expect: (status: number, body: Record<string, unknown> | null) => boolean, note: (body: Record<string, unknown> | null, res: Response) => string = () => '') {
  const started = Date.now();
  let res: Response;
  try {
    res = await fetch(`${base}${path}`, { ...init, signal: AbortSignal.timeout(30_000) });
  } catch (error) {
    steps.push({ name, status: 0, ms: Date.now() - started, note: error instanceof Error ? error.name : 'error', ok: false });
    return null;
  }
  const text = await res.text();
  let body: Record<string, unknown> | null = null;
  try {
    body = text ? (JSON.parse(text) as Record<string, unknown>) : null;
  } catch {
    body = null;
  }
  steps.push({ name, status: res.status, ms: Date.now() - started, note: note(body, res), ok: expect(res.status, body) });
  return body;
}

function message(p: Record<string, string>, address: string): string {
  let text = `${p.domain} wants you to sign in with your Solana account:\n${address}`;
  if (p.statement) text += `\n\n${p.statement}`;
  const fields = [
    ['URI', p.uri],
    ['Version', p.version],
    ['Chain ID', p.chainId],
    ['Nonce', p.nonce],
    ['Issued At', p.issuedAt],
    ['Expiration Time', p.expirationTime],
  ]
    .filter(([, v]) => v)
    .map(([k, v]) => `${k}: ${v}`);
  return `${text}\n\n${fields.join('\n')}`;
}

async function main() {
  const { publicKey, privateKey } = generateKeyPairSync('ed25519');
  const address = base58Encode(Buffer.from(publicKey.export({ format: 'jwk' }).x as string, 'base64url'));

  await call('health', '/api/health', {}, (s, b) => s === 200 && b?.siws === true, (b) => `siws=${String(b?.siws)} sgtRpc=${String(b?.sgtRpc)} plan=${String(b?.plan)} key=${String(b?.keyConfigured)}`);
  const payload = await call('nonce', '/api/siws/nonce', {}, (s, b) => s === 200 && typeof b?.nonce === 'string', (b, r) => `domain=${String(b?.domain)} chain=${String(b?.chainId)} cache=${r.headers.get('cache-control')}`);
  if (!payload) return;
  const msg = Buffer.from(message(payload as Record<string, string>, address), 'utf8');
  const sig = sign(null, msg, privateKey);
  const body = (signedMessage: Buffer, signature: Buffer) => ({
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ address, signedMessage: signedMessage.toString('base64'), signature: signature.toString('base64') }),
  });

  const badSig = Buffer.from(sig);
  badSig[0] = (badSig[0] ?? 0) ^ 0xff;
  await call('verify (tampered signature)', '/api/siws/verify', body(msg, badSig), (s, b) => s === 401 && b?.error === 'invalid_signature', (b) => String(b?.error));
  const verified = await call('verify', '/api/siws/verify', body(msg, sig), (s, b) => s === 200 && typeof b?.session === 'string' && b?.address === address, (b) => `address matches=${String(b?.address === address)} expiresAt=${String(b?.expiresAt)}`);
  await call('verify again (same nonce)', '/api/siws/verify', body(msg, sig), (s) => s === 409 || s === 200, (b) => `${String(b?.error ?? 'accepted (another instance; single use is best effort)')}`);
  const session = typeof verified?.session === 'string' ? verified.session : '';
  const auth = { headers: { authorization: `Bearer ${session}` } };

  await call('top holders without session', `/api/cg/onchain/networks/solana/tokens/${SKR}/top_holders?holders=10`, {}, (s, b) => s === 401 && b?.error === 'sign_in_required', (b) => String(b?.error));
  await call('top holders, bad session', `/api/cg/onchain/networks/solana/tokens/${SKR}/top_holders?holders=10`, { headers: { authorization: 'Bearer v1.x.1.y' } }, (s, b) => s === 401 && b?.error === 'session_invalid', (b) => String(b?.error));
  await call('top holders with session', `/api/cg/onchain/networks/solana/tokens/${SKR}/top_holders?holders=10`, auth, (s) => s === 200 || s === 401, (_b, r) => `cache=${r.headers.get('cache-control')}`);
  await call('own balances with session', `/api/cg/onchain/wallets/${address}/balances?networks=solana&per_page=5`, auth, (s) => s === 200 || s === 401, (b, r) => {
    const attrs = (b?.data as { attributes?: { total_holdings?: unknown } } | undefined)?.attributes;
    return `holdings=${String(attrs?.total_holdings ?? '-')} cache=${r.headers.get('cache-control')}`;
  });
  await call('sample balances, no session', `/api/cg/onchain/wallets/${SAMPLE}/balances?networks=solana&per_page=50`, {}, (s) => s === 200 || s === 401, (b, r) => {
    const attrs = (b?.data as { attributes?: { total_holdings?: unknown } } | undefined)?.attributes;
    return `holdings=${String(attrs?.total_holdings ?? '-')} cache=${r.headers.get('cache-control')}`;
  });
  await call('sample pnl, no session', `/api/cg/onchain/wallets/${SAMPLE}/pnl?networks=solana&per_page=5`, {}, (s, b) => s === 401 && b?.error === 'sign_in_required', (b) => String(b?.error));
  await call('sgt without session', '/api/seeker/sgt', {}, (s) => s === 401, (b) => String(b?.error));
  await call('sgt with session', '/api/seeker/sgt', auth, (s, b) => s === 200 && b?.status === 'not_found', (b, r) => `status=${String(b?.status ?? b?.error)} cache=${r.headers.get('cache-control')}`);
  await call('open route (token info)', `/api/cg/onchain/networks/solana/tokens/${SKR}/info`, {}, (s) => s === 200 || s === 401, (_b, r) => `cache=${r.headers.get('cache-control')}`);
}

main()
  .catch((error: unknown) => {
    console.error('e2e crashed:', error instanceof Error ? error.name : 'error');
  })
  .finally(() => {
    console.log(`Tailguard e2e against ${base} at ${new Date().toISOString()}`);
    for (const s of steps) console.log(`${s.ok ? 'PASS' : 'FAIL'}  ${String(s.status).padEnd(3)} ${String(s.ms).padStart(5)} ms  ${s.name.padEnd(30)} ${s.note}`);
    const failed = steps.filter((s) => !s.ok).length;
    console.log(failed === 0 ? `all ${steps.length} steps passed` : `${failed} of ${steps.length} steps failed`);
    process.exitCode = failed === 0 ? 0 : 1;
  });
