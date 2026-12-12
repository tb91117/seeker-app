# Tailguard server

A small backend for the Tailguard Android app, deployed on Vercel. It does three jobs:

- It calls the CoinGecko API for the app, so the CoinGecko API key stays on the server. The key is
  never in the APK, never in this repo, and never in a response.
- It verifies Sign In With Solana (SIWS) and issues a short session token. The paid-plan CoinGecko
  endpoints need that token, so strangers who find the URL can't spend the quota.
- It checks whether the signed-in wallet holds a Seeker Genesis Token (SGT).

- TypeScript, no framework, no runtime dependencies.
- One Vercel Function (`api/index.ts`); the logic is in `lib/` and is tested with a mocked fetch.

## Endpoints

All are `GET` except `POST /api/siws/verify`. Other methods get `405`.

| Endpoint | What it returns |
|---|---|
| `GET /api/health` | `{ ok, plan, keyConfigured, upstream, siws, sgtRpc }`. Shows whether a key and a sign-in secret are set (`siws: true/false`) and whether a custom RPC is set (`sgtRpc: "default"/"custom"`), never the values. |
| `GET /api/cg/<path>` | The CoinGecko answer for an allowlisted `<path>` (status and JSON passed through). Paid-plan paths need a session (below). |
| `GET /api/siws/nonce` | A SIWS payload for the wallet: `{ domain, statement, uri, version, chainId, nonce, issuedAt, expirationTime }`, valid 10 minutes. |
| `POST /api/siws/verify` | Body `{ "signedMessage": "<base64>", "signature": "<base64>", "address": "<optional>" }`. Answers `{ address, session, expiresAt }` (12 hours). |
| `GET /api/seeker/sgt` | With `Authorization: Bearer <session>`: `{ address, status: "found" \| "not_found", mint, checkedAt, source: "solana-rpc" }` for the signed-in address. |

The allowlist (network is always `solana`). Cache times are for Vercel's CDN (`s-maxage`, then
`stale-while-revalidate`):

| `<path>` | Main query parameters | Cache |
|---|---|---|
| `onchain/wallets/{address}/balances` | `networks=solana` (added if missing), `sort`, `token_type`, `value_usd_min`, `reserve_in_usd_min`, `page`, `per_page` | 30 s + 60 s |
| `onchain/wallets/{address}/pnl` | `networks=solana` (added if missing), `sort`, `page`, `per_page` | 120 s + 240 s |
| `onchain/networks/solana/tokens/{mint}/info` | none | 300 s + 600 s |
| `onchain/networks/solana/tokens/{mint}` | `include=top_pools`, `include_composition`, `include_inactive_source` | 60 s + 120 s |
| `onchain/networks/solana/tokens/{mint}/pools` | `include`, `page` (1–10), `sort`, `include_gt_community_data`, `include_inactive_source` | 60 s + 120 s |
| `onchain/networks/solana/tokens/{mint}/top_holders` | `holders` (1–40 or `max`), `include_pnl_details` | 300 s + 600 s |
| `onchain/networks/solana/tokens/{mint}/trades` | `trade_volume_in_usd_greater_than`, `trading_period`, `include_anomalous`, `cursor`, `per_page` | 30 s + 60 s |
| `onchain/networks/solana/pools/{pool}` | `include`, `include_volume_breakdown`, `include_composition` | 30 s + 60 s |
| `onchain/networks/solana/pools/{pool}/ohlcv/{minute\|hour\|day}` | `aggregate` (minute 1/5/15, hour 1/4/12, day 1), `before_timestamp`, `limit` (1–1000), `currency`, `token`, `include_empty_intervals` | 60 s + 120 s |
| `onchain/networks/solana/pools/{pool}/trades` | `trade_volume_in_usd_greater_than`, `token`, `trading_period`, `include_anomalous`, `cursor`, `per_page` | 30 s + 60 s |
| `onchain/simple/networks/solana/token_price/{mint,mint,...}` (max 30) | `include_market_cap`, `mcap_fdv_fallback`, `include_24hr_vol`, `include_24hr_price_change`, `include_total_reserve_in_usd`, `include_inactive_source` | 30 s + 60 s |
| `onchain/networks/solana/trending_pools` | `include`, `page` (1–10), `duration`, `include_gt_community_data` | 120 s + 240 s |
| `onchain/networks/solana/new_pools` | `include`, `page` (1–10), `include_gt_community_data` | 60 s + 120 s |
| `onchain/search/pools` | `query` (required, max 100 characters), `network=solana` (added if missing), `include`, `page` (1–10) | 120 s + 240 s |
| `simple/price` | `ids` and `vs_currencies` (both required), `include_market_cap`, `include_24hr_vol`, `include_24hr_change`, `include_last_updated_at`, `precision` | 30 s + 60 s |

The exact rules are in `lib/routes.ts`. Addresses must be Solana base58 (32–44 characters). An
unknown path is `404`. A bad address, an unknown query parameter or an out-of-range value is `400`.
Neither calls CoinGecko. Errors are JSON: `{ "error": "<code>", "message": "<text>" }`.

Wallet balances, wallet PnL, top holders and token trades need a paid key (Analyst or above). The
other endpoints work with a free Demo key. Without any key only some work. On Dec 7, `simple/price`
and `trending_pools` answered keyless, but token info returned CoinGecko's `401`.

There is also a best-effort rate limit: 60 requests per minute per IP for `/api/cg/*`, `/api/siws/*`
and `/api/seeker/*`, counted in memory in each function instance. Answers served from Vercel's cache
don't count.

## Sign-in and the session gate

The paid-plan paths (`onchain/wallets/{address}/balances`, `onchain/wallets/{address}/pnl`,
`.../tokens/{mint}/top_holders`, `.../tokens/{mint}/trades`) need `Authorization: Bearer <session>`.

- No header: `401 {"error":"sign_in_required"}`. A bad or expired token: `401 {"error":"session_invalid"}`.
- Their answers carry `Cache-Control: private, max-age=<the path's s-maxage>`, so only the phone caches
  them and the CDN never hands them to anyone else.
- One exception: the balances of the app's sample public wallet
  (`86xCnPeV69n6t3DnyGvkKobf9FdN2H9oiVDdaMpo2MMY`, `SAMPLE_WALLETS` in `lib/routes.ts`) are open and
  keep the public CDN cache, so the sample X-ray works without signing in.
- Anyone can still make a keypair and sign in, so the gate raises the bar against casual quota use;
  it doesn't make the data private. The data is public on-chain data anyway.

Sign-in (`lib/siws.ts`):

1. `GET /api/siws/nonce` gives the payload. The app passes it to the wallet (Seeker Connect `signIn`).
2. The wallet writes the SIWS text (`<domain> wants you to sign in with your Solana account:`, the
   address, the statement, then `URI`, `Version`, `Chain ID`, `Nonce`, `Issued At`,
   `Expiration Time`) and signs it with ed25519.
3. `POST /api/siws/verify` checks the domain and URI (`SIWS_DOMAIN`), the chain (`solana:mainnet` or
   `mainnet`), that the nonce was issued here for exactly those times (an HMAC inside the nonce, so no
   storage), that the request hasn't expired (60 s clock skew allowed), and the signature. The public
   key comes only from the address line of the signed message. A "signed payload" (message followed by
   the 64-byte signature) is accepted too.
4. The answer is a session token `v1.<address>.<expiry>.<HMAC>` that expires after 12 hours.

Errors are `{error, message}`: `400 bad_request` (body, base64 or message unreadable), `401
wrong_domain`, `401 wrong_chain`, `401 bad_nonce`, `401 siws_expired`, `401 invalid_signature`, `409
nonce_used`, `413 payload_too_large` (over 8 KB), `503 not_configured`.

Single use of a nonce is best effort: used nonces are remembered in memory per function instance until
they expire. Another instance could accept the same signed message again within its 10 minutes; that
would only prove again what the signer already proved.

The HMAC secret is `SESSION_SECRET` if it is set (at least 32 characters). Otherwise it is derived with
HKDF-SHA256 from `COINGECKO_API_KEY` (info `tailguard-session-v1`), so a deploy needs no extra setting.
The derived key reveals nothing about the API key. Rotating either value signs everyone out. Without
both, sign-in answers `503 not_configured`.

## Seeker Genesis Token check

`GET /api/seeker/sgt` (`lib/sgt.ts`) checks the signed-in address only; it never takes an address from
the query. It uses the same method as Solana Mobile's own `@solana-mobile/skr-genesis-token` 1.0.1:

1. `getTokenAccountsByOwner(owner, {programId: Token-2022})`, skipping empty accounts;
2. `getMultipleAccounts` for those mints (base64);
3. a mint is an SGT when its `TokenGroupMember` extension names the SGT group
   `GT22s89nU4iWFkNXj1Bw6uYhJJWDRPpShHt4Bk8f99Te` and its `MetadataPointer` points at that same address.

The RPC is `SOLANA_RPC_URL` if set (it may contain a key, so it is never logged or returned), otherwise
the public `https://api.mainnet-beta.solana.com`. The whole check has an 8 s timeout. RPC trouble is
`502 {"error":"rpc_unavailable"}`. An emulator wallet holds no SGT, so it answers `not_found`. Answers
are cached privately for 5 minutes.

`npx tsx scripts/sgt-check.ts <address>` runs the same check for any public address from your PC.

`/.well-known/assetlinks.json` links the app (`app.tailguard`) to this domain, the app's wallet
identity URI, so wallets can verify it (Digital Asset Links, relation
`delegate_permission/common.handle_all_urls`). It lists the SHA-256 of each signing certificate in
`lib/assetlinks.ts`: the release certificate that signs the published APKs (`CN=Tailguard`, SHA-256
`8F:EA:7B:65:…:46:A7`) and the debug certificate of the build PC. The Solana Mobile verifier accepts only a `200` with
`Content-Type: application/json` exactly (no charset) and follows no redirects. Vercel's static hosting
adds `; charset=utf-8` to `.json` files, so `vercel.json` rewrites the path to a small function,
`api/assetlinks.ts`, that sets the header itself.

## Run it locally

Needs Node.js 24.

```sh
cd server
npm install --include=dev   # dev dependencies (tsx, typescript) are all it needs
npm test                    # unit tests (mocked CoinGecko and RPC)
npm run typecheck
npm run dev                 # http://127.0.0.1:3300
npm run e2e -- http://127.0.0.1:3300    # sign-in, gate and SGT check against a running server
```

`npm run e2e` makes a throwaway keypair, signs in, and calls the gated routes with and without the
session. It prints statuses and timings only. Locally without a CoinGecko key the paid routes answer
CoinGecko's `401`; sign-in needs `SESSION_SECRET` then (any random 32+ characters).

- The Android emulator reaches the dev server at `http://10.0.2.2:3300`.
- The dev server reads settings from the process environment only. It never loads a `.env` file.
  Without `COINGECKO_API_KEY` it calls the public keyless API.
- To use another port or listen on your network (for a real phone), set `TAILGUARD_PORT` or
  `TAILGUARD_HOST=0.0.0.0`.

Try it:

```sh
curl http://127.0.0.1:3300/api/health
curl "http://127.0.0.1:3300/api/cg/simple/price?ids=solana,seeker&vs_currencies=usd"
```

## Deploy on Vercel

1. In Vercel, choose **Add New → Project** and import the GitHub repo `tb91117/seeker-app`.
2. Set **Root Directory** to `server` and **Framework Preset** to **Other**. Leave the build and
   output settings empty.
3. Under **Environment Variables**, add:
   - `COINGECKO_API_KEY`: the CoinGecko key. Turn on **Sensitive**.
   - `COINGECKO_PLAN`: `pro` (the hackathon's Analyst key uses the Pro API).
   - Optional: `SESSION_SECRET` (32+ random characters, **Sensitive**), `SIWS_DOMAIN` (if the domain
     isn't `tailguard-api.vercel.app`), `SOLANA_RPC_URL` (a mainnet RPC such as Helius, **Sensitive**).
4. Click **Deploy**. Then open `https://<project>.vercel.app/api/health`. It should show
   `"plan":"pro","keyConfigured":true`.

`vercel.json` sends every `/api/...` request to the one function. The static files in `public/` are
served as they are: the landing page (`/`), the privacy policy (`/privacy`) and the terms of use (`/terms`).
The app links to the last two, and the Solana dApp Store needs each on its own public HTTPS page.

## The key stays on the server

- The key is read from the environment on the server and sent to CoinGecko in a request header.
- Responses never include it. `/api/health` reports only `keyConfigured: true/false`.
- Upstream headers are dropped, except `content-type`. Upstream redirects are not followed.
- Client headers are not passed to CoinGecko.
- If CoinGecko ever echoed the key, it would be replaced with `[redacted]`.
- The session secret and a custom RPC URL are never logged or returned either.
- Tests check all of this.
- Keep real keys out of git. `.env` files are ignored here; `.env.example` lists the names only.
