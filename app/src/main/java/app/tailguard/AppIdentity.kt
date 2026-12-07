package app.tailguard

/**
 * How Tailguard identifies itself to wallets (shown on the wallet's consent screen).
 *
 * TODO(identity-uri): [IDENTITY_URI] is a PLACEHOLDER until the backend domain exists. Set it to that
 * https domain and host a Digital Asset Links file there (/.well-known/assetlinks.json) so wallets can
 * verify the app: https://docs.solanamobile.com/android-native/using_mobile_wallet_adapter
 * Until then wallets show "Verification failed" for the app, which is expected.
 */
object AppIdentity {
    const val NAME = "Tailguard"

    /** PLACEHOLDER (reserved .example domain): replace with the backend's https domain once it exists. */
    const val IDENTITY_URI = "https://tailguard.example"

    /** Relative to [IDENTITY_URI]. */
    const val ICON_URI = "favicon.ico"
}
