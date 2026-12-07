package app.tailguard

/**
 * How Tailguard identifies itself to wallets (shown on the wallet's consent screen).
 *
 * [IDENTITY_URI] is the deployed backend's https domain. Wallets verify an app against it with Digital Asset
 * Links: https://docs.solanamobile.com/android-native/using_mobile_wallet_adapter. Until the backend serves
 * `/.well-known/assetlinks.json` with this app's package name and signing-certificate SHA-256, wallets still
 * show "Verification failed", which is expected.
 */
object AppIdentity {
    const val NAME = "Tailguard"

    /** The Tailguard backend (Vercel), the same host the app reads its data from in release builds. */
    const val IDENTITY_URI = "https://tailguard-api.vercel.app"

    /** Relative to [IDENTITY_URI]. */
    const val ICON_URI = "favicon.ico"
}
