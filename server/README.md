# Tailguard server

A small backend for the Tailguard Android app, deployed on Vercel. Today it does one job: it calls
the CoinGecko API for the app, so the CoinGecko API key stays on the server. The key is never in the
APK, never in this repo, and never in a response.

- TypeScript, no framework, no runtime dependencies.
- One Vercel Function (`api/index.ts`); the logic is in `lib/` and is tested with a mocked fetch.

## Endpoints

All are `GET`. Other methods get `405`.

| Endpoint | What it returns |
|---|---|
| `/api/health` | `{ ok, plan, keyConfigured, upstream }`. Shows whether a key is set, never the key. |
| `/api/cg/<path>` | The CoinGecko answer for an allowlisted `<path>` (status and JSON passed through). |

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

There is also a best-effort rate limit: 60 requests per minute per IP for `/api/cg/*`, counted in
memory in each function instance. Answers served from Vercel's cache don't count.

`/.well-known/assetlinks.json` links the app (`app.tailguard`) to this domain, the app's wallet
identity URI, so wallets can verify it (Digital Asset Links, relation
`delegate_permission/common.handle_all_urls`). It lists the SHA-256 of each signing certificate in
`lib/assetlinks.ts`: today the debug certificate of the build PC; add the release certificate's
fingerprint when the release key exists. The Solana Mobile verifier accepts only a `200` with
`Content-Type: application/json` exactly (no charset) and follows no redirects. Vercel's static hosting
adds `; charset=utf-8` to `.json` files, so `vercel.json` rewrites the path to a small function,
`api/assetlinks.ts`, that sets the header itself.

## Run it locally

Needs Node.js 24.

```sh
cd server
npm install
npm test            # unit tests (mocked CoinGecko)
npm run typecheck
npm run dev         # http://127.0.0.1:3300
```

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
4. Click **Deploy**. Then open `https://<project>.vercel.app/api/health`. It should show
   `"plan":"pro","keyConfigured":true`.

`vercel.json` sends every `/api/...` request to the one function. The static files in `public/` are
served as they are.

## The key stays on the server

- The key is read from the environment on the server and sent to CoinGecko in a request header.
- Responses never include it. `/api/health` reports only `keyConfigured: true/false`.
- Upstream headers are dropped, except `content-type`. Upstream redirects are not followed.
- Client headers are not passed to CoinGecko.
- If CoinGecko ever echoed the key, it would be replaced with `[redacted]`.
- Tests check all of this.
- Keep real keys out of git. `.env` files are ignored here; `.env.example` lists the names only.
