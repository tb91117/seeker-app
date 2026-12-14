# Tailguard

**The price on screen isn't what you can sell for.**

Tailguard is a native Android app for Solana, made for the Seeker phone. It shows what your tokens would really sell
for, and it checks a token before you buy it: who holds it, whether its mint and freeze authorities are still on, how
deep its pools are, and whether anyone is managing to sell.

- **Download:** [Tailguard 1.0 APK](https://github.com/tb91117/seeker-app/releases/latest) (GitHub release, signed
  release build, Android 8.0+)
- **Demo video (2:49):** [tailguard-api.vercel.app/demo](https://tailguard-api.vercel.app/demo)
- **Website, privacy policy and terms:** [tailguard-api.vercel.app](https://tailguard-api.vercel.app),
  [privacy](https://tailguard-api.vercel.app/privacy), [terms](https://tailguard-api.vercel.app/terms)
- Built for the Solana Mobile and CoinGecko "Long Tail" hackathon, Seeker Mobile Apps track (December 2026).

<p>
  <img src="docs/screenshots/wallet-xray.png" width="200" alt="Wallet X-ray: on screen $178,429, if sold now about $151,131 (-11.9%)" />
  <img src="docs/screenshots/risk-card.png" width="200" alt="Risk card: High risk, very low liquidity; selling $10k returns about $623" />
  <img src="docs/screenshots/explore-new-pools.png" width="200" alt="Explore: new pools with Red flags and Caution pills" />
  <img src="docs/screenshots/sign-in-with-solana.png" width="200" alt="Sign in with Solana in the wallet: Verification successful" />
</p>

## What it does

| | |
|---|---|
| **Wallet X-ray** | Connect with Seeker (or any Mobile Wallet Adapter wallet) and sign in with Solana. Your wallet's screen value sits next to an estimate of what it would sell for through its pools. The 8 largest holdings get a full risk check and a pool-based exit estimate; the rest get a quick estimate from their liquidity. A labelled public **sample wallet** works without signing in. |
| **Scan before you buy** | Share a link from any app (GeckoTerminal, DexScreener, Birdeye, Solscan, Raydium, pump.fun, Jupiter), paste a mint address, scan a QR code (camera or a saved picture, Solana Pay links too) or tap the **"Scan copied"** Quick Settings tile. |
| **Risk card** | A verdict in one sentence (**Lower risk**, **Caution**, **High risk** or **Not enough data**, never "safe"), then the checks: honeypot, mint and freeze authority, GT Score, top-10 holders (outside liquidity pools), developer holdings, pool age, liquidity against SOL, stablecoins or BTC, 24 h buys against sells, launchpad curve and community reports. What a sale of $100, $1k, $10k or your own amount would return, the largest sale within 5% price impact, a price chart (24H, 7D, 30D) and the top pools. Anything the data can't tell is shown as unknown. |
| **Watch and alert** | Rules per token: price moves, liquidity drops from its high, risk gets worse, sell pressure. Checked in the background about every 15 minutes; a notification opens the risk card or "Sell on Jupiter". |
| **Explore** | Trending and brand-new Solana pools, each pre-screened for red flags from the pool data (age, liquidity, one-sided trading, launchpad curve). |
| **Home screen** | A widget with your wallet's exit value, its riskiest holding and the latest alert. |
| **Seeker extras** | An SKR card (price, liquidity, your SKR) and a **Seeker Genesis Token** check that the server runs for the signed-in wallet. |

Tailguard reads public data only. It never asks for a seed phrase and never moves funds: signing in asks the wallet to
sign a text message. Verdicts and exit values are estimates, not financial advice.

## Try it

**On a phone:** install the APK from the [release](https://github.com/tb91117/seeker-app/releases/latest) (allow
installs from your browser or file manager). Tap a sample token (SKR, BONK, JUP) or "Sample wallet" right away, or
**Connect with Seeker** to sign in with your wallet.

**On an emulator:** install the [Fake Wallet](https://github.com/solana-mobile/mobile-wallet-adapter/releases) (Solana
Mobile's test wallet) and the Tailguard APK, then tap **Connect with Seeker** and approve **Sign in** in the Fake
Wallet. The wallet shows "Verification successful" (the app's identity is verified through Digital Asset Links), and
Tailguard shows "Signed in" once the server has checked the signature. A fresh Fake Wallet holds nothing, so use
**Sample wallet** to see a full X-ray; the Seeker Genesis Token check honestly says "not found" there.

The APK is signed with Tailguard's release key. Check it with `apksigner verify --print-certs tailguard-1.0.apk`; the
certificate's SHA-256 is
`8F:EA:7B:65:A7:A9:75:87:BD:46:DA:48:10:FE:C1:FF:1D:BC:B7:A1:54:6B:67:3D:DF:43:76:84:46:29:46:A7`, the same as in
[assetlinks.json](https://tailguard-api.vercel.app/.well-known/assetlinks.json).

## How CoinGecko API is used

CoinGecko data drives every screen. The app never holds a key: it calls the Tailguard server (`server/`), an
allowlisted proxy that adds the CoinGecko API key on the server, caches answers at the edge and rate-limits callers.
Every screen that shows the data says so ("Data provided by CoinGecko", with links to the CoinGecko API and the token
on GeckoTerminal).

| Feature | CoinGecko endpoint (on-chain / GeckoTerminal data, through `/api/cg/`) |
|---|---|
| Risk card: security checks | `GET /onchain/networks/solana/tokens/{mint}/info` (mint and freeze authority, honeypot, GT Score, holder distribution) |
| Risk card: price, FDV, market cap, launchpad | `GET /onchain/networks/solana/tokens/{mint}?include=top_pools` |
| Risk card: liquidity, buys and sells, pool age, exit estimate | `GET /onchain/networks/solana/tokens/{mint}/pools?include_gt_community_data=true` |
| Risk card: top-10 holders (signed in) | `GET /onchain/networks/solana/tokens/{mint}/top_holders?holders=10` |
| Shared pool links | `GET /onchain/networks/solana/pools/{pool}` |
| Price chart | `GET /onchain/networks/solana/pools/{pool}/ohlcv/{minute\|hour}?currency=usd&token={mint}` |
| Wallet X-ray | `GET /onchain/wallets/{address}/balances?networks=solana` (signed in, or the sample wallet) |
| Watchlist, widget and SKR card | `GET /onchain/simple/networks/solana/token_price/{mints}?include_total_reserve_in_usd=true&include_24hr_price_change=true` (up to 30 tokens per call) |
| Explore | `GET /onchain/networks/solana/trending_pools`, `GET /onchain/networks/solana/new_pools` |

The wallet, holders and trades endpoints are on CoinGecko's paid plan, so the server serves them only to a wallet
that signed in. Everything else is cached at the edge for 30 seconds to 5 minutes, so many phones share one upstream
call. Details: [server/README.md](server/README.md).

## How Solana Mobile is used

- **Seeker Connect** (`com.solanamobile:seeker-connect` 0.2.0, on Mobile Wallet Adapter) connects the wallet and signs
  in, with the `SeekerConnectButton`. On a Seeker it opens the phone's own wallet; elsewhere any MWA wallet.
- **Sign In With Solana, verified on the server:** the server issues the sign-in payload with a one-time nonce
  (`/api/siws/nonce`), Seeker Connect's `signIn` has the wallet sign it in one approval, and the server checks the
  ed25519 signature, domain, chain (`solana:mainnet`), nonce and expiry before it issues a 12-hour session
  (`/api/siws/verify`). The session unlocks the wallet's own X-ray and the holders data.
- **App identity:** the dApp identity is `https://tailguard-api.vercel.app`, which serves
  [`/.well-known/assetlinks.json`](https://tailguard-api.vercel.app/.well-known/assetlinks.json) with the release
  certificate, so wallets show the app as verified.
- **Seeker Genesis Token:** `/api/seeker/sgt` checks the signed-in wallet on Solana mainnet with the same method as
  Solana Mobile's `@solana-mobile/skr-genesis-token` (Token-2022 group member of the SGT group) and the app shows a
  "Seeker verified" badge. **SKR** has its own card.
- **Mainnet, read-only:** holdings and token data come from mainnet; the app signs no transactions.
- **Solana dApp Store ready:** release signing with its own key, listing assets and texts in [`dapp-store/`](dapp-store),
  and public website, privacy and terms pages. Not published yet.

## How the numbers are made

**Risk verdict** (`app/src/main/java/app/tailguard/domain/RiskEngine.kt`): each check adds risk points (honeypot 60,
freeze authority 30, liquidity 20, buys-without-sells 25, mint authority 15, top-10 share 15, GT Score 15, developer 10,
pool age 10, launchpad 10). A honeypot or a sell block is High risk on its own; 45 points or more is High risk, 20 or
more Caution, below that Lower risk. If four of the eight core checks are unknown, the verdict is Not enough data.

**Exit estimate** (`domain/ExitEstimator.kt`): pools paired with SOL, a stablecoin or BTC are treated as
constant-product pools with depth L (half the reserve); selling V dollars returns about V·L / (L + V). Swap fees and
price moves are left out, and pools that claim more value than the whole token are ignored. Checked against live
Jupiter quotes for six tokens at $100, $1k and $10k: never more than about 0.1% above Jupiter, within about one
percentage point for typical pools, and more pessimistic where routes use venues GeckoTerminal doesn't list or a
launchpad curve. It errs on the safe side, and the card says how confident it is.

## Build and run

The repo has two parts: the Android app (`app/`, Kotlin, Jetpack Compose) and the server (`server/`, TypeScript on
Vercel, no runtime dependencies).

### Server

Needs Node.js 24. The settings are listed in [`.env.example`](.env.example) (the same file is in `server/`); the
server reads them from the environment.

```sh
cd server
npm install --include=dev
npm test                 # unit tests with a mocked CoinGecko and RPC
npm run dev              # http://127.0.0.1:3300 (the emulator reaches it at http://10.0.2.2:3300)
```

Deploy: import the repo in Vercel with **Root Directory** `server`, add `COINGECKO_API_KEY` (Sensitive) and
`COINGECKO_PLAN` (`pro` for a paid key, `demo` for a free Demo key), then deploy. Steps and every variable:
[server/README.md](server/README.md).

### App

Needs JDK 21 and the Android SDK (compile SDK 37). Min SDK 26 (Android 8.0), target SDK 37.

```sh
./gradlew testDebugUnitTest assembleDebug     # unit tests and a debug APK (app/build/outputs/apk/debug/)
./gradlew assembleDebug -Ptailguard.apiBaseUrl=http://10.0.2.2:3300   # debug build against a local server
./gradlew assembleRelease                     # unsigned release APK (R8 and resource shrinking)
```

Release builds always use the deployed server. Sign a release APK with your own key, for example
`apksigner sign --ks my-release.jks --out tailguard.apk app/build/outputs/apk/release/app-release-unsigned.apk`
(an APK signed with another key won't match the app identity in `assetlinks.json`, so wallets show it as unverified).
The [Release APK](.github/workflows/release-apk.yml) workflow builds the unsigned release APK in the cloud.

## Tests

- **App:** 136 unit tests (risk engine, exit estimate, link parsing, data mapping on recorded CoinGecko fixtures,
  caching, sign-in proofs, wallet X-ray, watch rules, widget model, QR decoding, chart series, Explore pre-screen) and
  an instrumented smoke test, which also runs on an API 26 emulator in the cloud
  ([workflow](.github/workflows/emulator-smoke.yml)).
- **Server:** 140 tests (allowlist and validation, key never leaked, cache headers, sign-in, the session gate, SGT
  parsing, assetlinks.json, the public pages) and an end-to-end script for a running server (`npm run e2e`).
- **Release check** ([workflow](.github/workflows/release-check.yml)): installs the published APK on a fresh API 35
  emulator with two builds of the Fake Wallet, opens a risk card, signs in with Solana (the wallet shows the app as
  verified, the server verifies the signature), runs the Seeker Genesis Token check and the sample X-ray, then
  "Delete my data". Both passed for 1.0.
- **By hand:** every screen on an emulator against the live server, including the release build, the wallet flow with
  the Fake Wallet, the widget, the tile, the QR import and alerts; numbers compared with GeckoTerminal for five tokens.

## Privacy

No accounts, no ads, no analytics. Scanned addresses and, after sign-in, your public wallet address go through the
Tailguard server to CoinGecko. Everything the app keeps stays on the phone, and **About Tailguard → Delete my data**
wipes it. Full policy: [tailguard-api.vercel.app/privacy](https://tailguard-api.vercel.app/privacy).

## Limits, honestly

- Alerts come from background checks about every 15 minutes, which Android may delay; they are not instant push alerts.
- Exit values are estimates from pool reserves, not quotes. Verdicts depend on CoinGecko's data, which can be missing
  (shown as unknown) or a few minutes old.
- The wallet X-ray shows the 50 largest holdings and checks the 8 largest in full. Staked SKR isn't included.
- An emulator wallet holds no Seeker Genesis Token, so that check only says "found" on a real Seeker wallet.
- The paid CoinGecko plan behind the wallet and holders data runs until December 31, 2026. After that, the server can
  move to a free Demo key, and the wallet X-ray and holders data stop until a paid key is set.

## What was built when

Everything here was built during the hackathon. The first commit (December 7, 2026, UTC) is Solana Mobile's official
`kotlin-compose-minimal` template, created with the `solana-mobile` CLI; the commit history shows each day's work after it.

---

Data provided by [CoinGecko](https://www.coingecko.com/en/api).
