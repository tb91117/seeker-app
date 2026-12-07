package app.tailguard

import app.tailguard.data.Mappers
import app.tailguard.data.PoolListResponse
import app.tailguard.data.TailguardJson
import app.tailguard.data.TokenInfoResponse
import app.tailguard.data.TokenResponse
import app.tailguard.data.TopHoldersResponse
import app.tailguard.domain.TokenSnapshot
import java.time.Instant

/**
 * Recorded responses (2026-12-07 ~08:06–08:08 UTC) from the Tailguard backend
 * (https://tailguard-api.vercel.app/api/cg/...), which passes CoinGecko's on-chain (GeckoTerminal) JSON
 * through unchanged. No API key is in these files; the backend adds it server-side.
 *
 * - `skr`: Seeker (SKR), an established token: verified, 20 pools, mint authority on.
 * - `qbtc`: a pump.fun memecoin about 15 hours old, one PumpSwap pool with ~$26k.
 * - `nexus`: a pump.fun token minutes old, still on the bonding curve, ~$1.4k in the pool.
 * - `usdc`: USDC, a deep quote asset with freeze and mint authority (regulated issuer).
 *
 * Each has `-info`, `-token` (`?include=top_pools`), `-pools` (`?include_gt_community_data=true&page=1`)
 * and `-holders` (`/top_holders?holders=10`).
 */
object Fixtures {
    const val SKR = "SKRbvo6Gf7GondiT3BbTfuRDPqLWei4j2Qy2NPGZhW3"
    const val QBTC = "6XEE4YaxNArfMdh9KMqen9UgpwuMSCydY2mB5o31pump"
    const val NEXUS = "HDT72fRhm1hxAS64uk1UAXrNyzpwPf3bNr7VQgT2pump"
    const val USDC = "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"

    /** QBTC's PumpSwap pool (QBTC / SOL). */
    const val QBTC_POOL = "8XCYgR5xjribxgmvmLeGD6xtKXwLHfVE9A9bYcJSQUHa"

    /** About when the fixtures were recorded. */
    val RECORDED_AT: Long = Instant.parse("2026-12-07T08:08:00Z").epochSecond

    val NAMES = mapOf(SKR to "skr", QBTC to "qbtc", NEXUS to "nexus", USDC to "usdc")

    fun text(name: String): String =
        checkNotNull(Fixtures::class.java.getResource("/fixtures/$name.json")) { "missing fixture $name" }.readText()

    fun snapshot(mint: String): TokenSnapshot {
        val n = NAMES.getValue(mint)
        return Mappers.snapshot(
            mint = mint,
            info = TailguardJson.decodeFromString(TokenInfoResponse.serializer(), text("$n-info")),
            token = TailguardJson.decodeFromString(TokenResponse.serializer(), text("$n-token")),
            pools = TailguardJson.decodeFromString(PoolListResponse.serializer(), text("$n-pools")),
            holders = TailguardJson.decodeFromString(TopHoldersResponse.serializer(), text("$n-holders")),
        )
    }
}
