# Solana dApp Store pack (prepared, not published)

Everything the [Solana dApp Publisher Portal](https://publish.solanamobile.com) asks for a new app, checked against
Solana Mobile's docs on 2026-12-12 ([submit a new app](https://docs.solanamobile.com/dapp-store/submit-new-app),
[listing page guidelines](https://docs.solanamobile.com/dapp-store/listing-page-guidelines)). Publishing needs the
publisher's own account, KYC and a wallet with a little SOL, so it is a separate decision.

## Files

| Asset | File | Rule |
|---|---|---|
| App icon | [`icon-512.png`](icon-512.png) | 512 x 512, no transparency |
| Banner | [`banner-1200x600.png`](banner-1200x600.png) | 1200 x 600 |
| Screenshots (7) | [`screenshots/`](screenshots) | 4 to 8, all the same size (1080 x 1920, portrait 9:16), PNG under 3 MB each |
| Release APK | `tailguard-1.0.apk` on the [GitHub release](https://github.com/tb91117/seeker-app/releases/latest) | release build signed with its own key (not a debug build), supports arm64-v8a, under 2 GB |

Screenshots: 01 Wallet X-ray, 02 risk card (scan before you buy), 03 new pools pre-screened, 04 exit estimate and
chart, 05 watch rules, 06 home-screen widget, 07 sign-in and the Seeker card.

## Listing texts

- **App name** (25 characters max): `Tailguard`
- **Package name** (must match the APK, can't change later): `app.tailguard`
- **Short description** (50 max, 48 used): `Exit estimates and risk checks for Solana tokens`
- **Long description:**

  > The price on screen isn't what you can sell for. Tailguard shows what your Solana tokens would really sell for,
  > and checks a token before you buy it.
  >
  > Wallet X-ray: connect with Seeker or any Mobile Wallet Adapter wallet and sign in with Solana. Each holding gets a
  > risk verdict and an estimate of what it would sell for through its pools, next to the price on screen. A sample
  > public wallet works without signing in.
  >
  > Scan before you buy: share a link from any app, paste an address, scan a QR code or tap the "Scan copied" Quick
  > Settings tile. The risk card checks honeypot status, mint and freeze authority, GT Score, top-10 holders,
  > developer holdings, pool age, liquidity and buys against sells, and shows what $100, $1k, $10k or your own
  > amount would return, with a price chart. Anything the data can't tell is shown as unknown.
  >
  > Watch and alert: rules for price moves, liquidity drops, worsening risk and sell pressure, checked in the
  > background, with notifications that open the risk card or Jupiter. Explore trending and brand-new pools, each
  > pre-screened for red flags. A home-screen widget shows your wallet's exit value and riskiest holding.
  >
  > Seeker extras: an SKR card and a Seeker Genesis Token check.
  >
  > Tailguard reads public data only: it never asks for your seed phrase and never moves funds. Verdicts and exit
  > values are estimates, not financial advice. Data provided by CoinGecko.

- **What's new in 1.0:** `First release: Wallet X-ray, risk cards with exit estimates and price charts, Explore,
  watchlist alerts, home-screen widget, Quick Settings tile, QR scan, Sign in with Solana, SKR card and Seeker Genesis
  Token check.`

## Links and contacts

| Field | Value |
|---|---|
| Website (about the app) | https://tailguard-api.vercel.app |
| Privacy policy (own HTTPS page) | https://tailguard-api.vercel.app/privacy |
| Terms of use (own HTTPS page) | https://tailguard-api.vercel.app/terms |
| Support e-mail, contact e-mail | the publisher's choice, entered in the portal |

## APK facts

- `versionCode` 1, `versionName` 1.0, min SDK 26, target SDK 37. Every update needs a higher `versionCode`.
- Signing certificate `CN=Tailguard, O=Tailguard`, SHA-256
  `8F:EA:7B:65:A7:A9:75:87:BD:46:DA:48:10:FE:C1:FF:1D:BC:B7:A1:54:6B:67:3D:DF:43:76:84:46:29:46:A7`
  (also in [assetlinks.json](https://tailguard-api.vercel.app/.well-known/assetlinks.json)). The dApp Store needs
  this same key for every update, and its own key if the app is ever on Google Play too.
- Check: `apksigner verify --print-certs tailguard-1.0.apk`.

## Publishing steps (for the publisher, when they decide to)

1. Sign up at https://publish.solanamobile.com (e-mail), choose an individual profile, and finish KYC.
2. Connect a publisher wallet used only for publishing, with a small amount of SOL (saving the app mints an App
   NFT and each release is published on-chain; keep this wallet, every later release needs it).
3. Add a dApp: the texts and links above, the icon, banner and screenshots from this folder.
4. Add a release: upload `tailguard-1.0.apk`, paste "What's new", approve the wallet transactions, submit.
5. Review usually takes 3 to 4 business days.
