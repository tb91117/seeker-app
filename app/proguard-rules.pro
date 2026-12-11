# Tailguard release build: R8 with minify and resource shrinking (app/build.gradle.kts).
#
# No project rules are needed so far. Checked on 2026-12-11 with the R8 build on an API 35 emulator: home, risk
# card, price chart (all ranges, touch readout), Explore (both lists, open a card and back), Wallet X-ray, the
# watchlist job and alerts, the home-screen widget, the "Scan copied" tile, QR picture import and the wallet
# sign-in, with no crash.
# - kotlinx.serialization: the library's bundled rules keep the serializers of @Serializable classes, and the app
#   always calls Foo.serializer() directly (no reflective lookups).
# - CameraX, ZXing core, OkHttp and Seeker Connect ship their own consumer rules or need none.
# - The activity, JobService, TileService and widget receiver are manifest classes, which AAPT's rules keep.
#
# Add a rule here only together with the class that failed and the screen where it broke.
