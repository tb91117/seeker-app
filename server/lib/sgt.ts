/**
 * Seeker Genesis Token (SGT) check against a Solana mainnet RPC, without dependencies.
 *
 * Same method as Solana Mobile's own package, @solana-mobile/skr-genesis-token 1.0.1
 * (https://github.com/solana-mobile/skr-js/tree/main/packages/skr-genesis-token, dist/index.js read
 * on 2026-12-08; docs: https://docs.solanamobile.com/marketing/engaging-seeker-users):
 *   1. getTokenAccountsByOwner(owner, {programId: Token-2022}, {commitment: confirmed, encoding: jsonParsed}),
 *      skipping accounts whose amount is "0", one entry per mint;
 *   2. getMultipleAccounts(mints, base64) in batches of 100; the account must be owned by Token-2022;
 *   3. the raw mint is an SGT when its account type (byte 165) is "mint", its TokenGroupMember extension
 *      (TLV type 23, 72 bytes) names the SGT group GT22s89nU4iWFkNXj1Bw6uYhJJWDRPpShHt4Bk8f99Te, and its
 *      MetadataPointer extension (type 18, 64 bytes) points at that same address.
 * Group membership can only be added by the group's update authority, so a look-alike token can't pass.
 *
 * An emulator or a fresh wallet holds no SGT: that is "not_found", not an error.
 */
import { decodeAddress } from './base58';
import type { FetchLike } from './proxy';

export const SGT_GROUP_ADDRESS = 'GT22s89nU4iWFkNXj1Bw6uYhJJWDRPpShHt4Bk8f99Te';
export const TOKEN_2022_PROGRAM = 'TokenzQdBNbLqP5VEhdkAS6EPFLC1PHnBqCXEpPxuEb';
export const DEFAULT_SOLANA_RPC = 'https://api.mainnet-beta.solana.com';

const ACCOUNT_TYPE_OFFSET = 165;
const ACCOUNT_TYPE_MINT = 1;
const EXTENSIONS_OFFSET = 166;
const EXT_METADATA_POINTER = 18;
const EXT_TOKEN_GROUP_MEMBER = 23;
const EXT_UNINITIALIZED = 0;
const METADATA_POINTER_LENGTH = 64;
const TOKEN_GROUP_MEMBER_LENGTH = 72;
const MINTS_PER_BATCH = 100;
/** Token accounts checked at most (a wallet with thousands of Token-2022 accounts is cut here). */
const MAX_MINTS = 300;

const SGT_GROUP_BYTES = decodeAddress(SGT_GROUP_ADDRESS) as Uint8Array;

export class RpcError extends Error {
  override name = 'RpcError';
}

export interface SgtResult {
  status: 'found' | 'not_found';
  /** The SGT mint with the lowest member number, or null. */
  mint: string | null;
  memberNumber: string | null;
}

function sameBytes(data: Uint8Array, start: number, expected: Uint8Array): boolean {
  if (start + expected.length > data.length) return false;
  for (let i = 0; i < expected.length; i++) if (data[start + i] !== expected[i]) return false;
  return true;
}

/** The SGT member number if this raw Token-2022 mint is a Seeker Genesis Token, else null. */
export function sgtMemberNumber(mintData: Uint8Array): bigint | null {
  if (mintData.length < EXTENSIONS_OFFSET || mintData[ACCOUNT_TYPE_OFFSET] !== ACCOUNT_TYPE_MINT) return null;
  const view = new DataView(mintData.buffer, mintData.byteOffset, mintData.byteLength);
  let groupOk = false;
  let metadataOk = false;
  let memberNumber: bigint | null = null;
  let offset = EXTENSIONS_OFFSET;
  while (offset + 4 <= mintData.length) {
    const type = view.getUint16(offset, true);
    const length = view.getUint16(offset + 2, true);
    const start = offset + 4;
    const end = start + length;
    if (type === EXT_UNINITIALIZED || end > mintData.length) break;
    if (type === EXT_METADATA_POINTER && length === METADATA_POINTER_LENGTH) {
      metadataOk = sameBytes(mintData, start + 32, SGT_GROUP_BYTES);
    } else if (type === EXT_TOKEN_GROUP_MEMBER && length === TOKEN_GROUP_MEMBER_LENGTH) {
      groupOk = sameBytes(mintData, start + 32, SGT_GROUP_BYTES);
      memberNumber = view.getBigUint64(start + 64, true);
    }
    offset = end;
  }
  return groupOk && metadataOk && memberNumber !== null ? memberNumber : null;
}

interface RpcOptions {
  url: string;
  fetchImpl: FetchLike;
  /** Deadline for the whole check (epoch ms). */
  deadlineMs: number;
}

async function rpc(options: RpcOptions, method: string, params: unknown[]): Promise<unknown> {
  const remaining = options.deadlineMs - Date.now();
  if (remaining <= 0) throw new RpcError('timeout');
  let res: Response;
  try {
    res = await options.fetchImpl(options.url, {
      method: 'POST',
      headers: { 'content-type': 'application/json', accept: 'application/json' },
      body: JSON.stringify({ jsonrpc: '2.0', id: 1, method, params }),
      redirect: 'manual',
      signal: AbortSignal.timeout(remaining),
    });
  } catch (error) {
    const timedOut = error instanceof Error && (error.name === 'TimeoutError' || error.name === 'AbortError');
    throw new RpcError(timedOut ? 'timeout' : 'unreachable');
  }
  if (res.status !== 200) throw new RpcError(`HTTP ${res.status}`);
  let json: unknown;
  try {
    json = await res.json();
  } catch {
    throw new RpcError('not JSON');
  }
  const body = json as { result?: unknown; error?: { code?: unknown } };
  if (body.error !== undefined || body.result === undefined) {
    throw new RpcError(`RPC error ${typeof body.error?.code === 'number' ? body.error.code : ''}`.trim());
  }
  return body.result;
}

/** Checks whether `owner` holds a Seeker Genesis Token. Throws RpcError when the RPC can't answer. */
export async function checkSgt(owner: string, url: string, fetchImpl: FetchLike, timeoutMs = 8000): Promise<SgtResult> {
  const options: RpcOptions = { url, fetchImpl, deadlineMs: Date.now() + timeoutMs };
  const accounts = (await rpc(options, 'getTokenAccountsByOwner', [
    owner,
    { programId: TOKEN_2022_PROGRAM },
    { commitment: 'confirmed', encoding: 'jsonParsed' },
  ])) as { value?: Array<{ account?: { data?: { parsed?: { info?: { mint?: unknown; tokenAmount?: { amount?: unknown } } } } } }> };
  if (!Array.isArray(accounts?.value)) throw new RpcError('unexpected getTokenAccountsByOwner result');
  const mints: string[] = [];
  for (const entry of accounts.value) {
    const info = entry?.account?.data?.parsed?.info;
    const mint = info?.mint;
    const amount = info?.tokenAmount?.amount;
    if (typeof mint !== 'string' || !decodeAddress(mint) || amount === '0' || mints.includes(mint)) continue;
    mints.push(mint);
    if (mints.length >= MAX_MINTS) break;
  }
  const found: Array<{ mint: string; memberNumber: bigint }> = [];
  for (let start = 0; start < mints.length; start += MINTS_PER_BATCH) {
    const batch = mints.slice(start, start + MINTS_PER_BATCH);
    const result = (await rpc(options, 'getMultipleAccounts', [batch, { commitment: 'confirmed', encoding: 'base64' }])) as {
      value?: Array<{ owner?: unknown; data?: unknown } | null>;
    };
    if (!Array.isArray(result?.value)) throw new RpcError('unexpected getMultipleAccounts result');
    batch.forEach((mint, i) => {
      const account = result.value?.[i];
      if (!account || account.owner !== TOKEN_2022_PROGRAM || !Array.isArray(account.data)) return;
      const [data, encoding] = account.data as unknown[];
      if (typeof data !== 'string' || encoding !== 'base64') return;
      const memberNumber = sgtMemberNumber(Buffer.from(data, 'base64'));
      if (memberNumber !== null) found.push({ mint, memberNumber });
    });
  }
  found.sort((a, b) => (a.memberNumber < b.memberNumber ? -1 : a.memberNumber > b.memberNumber ? 1 : 0));
  const first = found[0];
  return first
    ? { status: 'found', mint: first.mint, memberNumber: first.memberNumber.toString() }
    : { status: 'not_found', mint: null, memberNumber: null };
}
