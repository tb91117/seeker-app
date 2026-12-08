/**
 * Runs the server's Seeker Genesis Token check for any public address, straight against an RPC
 * (no session needed; local diagnostics only):
 *
 *   npx tsx scripts/sgt-check.ts <owner address> [rpc url]
 *
 * The default RPC is the public mainnet endpoint. A custom URL is used but not printed.
 */
import { DEFAULT_SOLANA_RPC, checkSgt } from '../lib/sgt';

const owner = process.argv[2] ?? '';
const rpc = process.argv[3] ?? process.env.SOLANA_RPC_URL ?? DEFAULT_SOLANA_RPC;
const started = Date.now();
checkSgt(owner, rpc, fetch, 15_000)
  .then((result) => {
    console.log(`${owner}: ${result.status}${result.mint ? ` mint=${result.mint} member=${result.memberNumber}` : ''} (${Date.now() - started} ms, ${rpc === DEFAULT_SOLANA_RPC ? 'public RPC' : 'custom RPC'})`);
  })
  .catch((error: unknown) => {
    console.log(`${owner}: check failed (${error instanceof Error ? error.message : 'error'}) after ${Date.now() - started} ms`);
    process.exitCode = 1;
  });
