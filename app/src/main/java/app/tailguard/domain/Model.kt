package app.tailguard.domain

/**
 * Plain Kotlin models for one scanned token, built from CoinGecko on-chain (GeckoTerminal) data.
 * Nothing here touches Android, so the risk engine and the exit math run in plain JVM unit tests.
 */

/** Yes / no / not known. The data often says "unknown"; Tailguard shows that instead of guessing. */
enum class TriState {
    YES, NO, UNKNOWN;

    companion object {
        fun parse(value: String?): TriState = when (value?.trim()?.lowercase()) {
            "yes", "true" -> YES
            "no", "false" -> NO
            else -> UNKNOWN
        }
    }
}

/** A launchpad (for example pump.fun) bonding curve the token may still trade on. */
data class LaunchpadState(
    val graduationPercentage: Double?,
    val completed: Boolean?,
)

data class TxCounts(val buys: Int, val sells: Int) {
    val total: Int get() = buys + sells
}

data class PoolSnapshot(
    val address: String,
    val name: String,
    val dexId: String?,
    val baseTokenAddress: String?,
    val quoteTokenAddress: String?,
    /** Both sides of the pool together, in USD. */
    val reserveUsd: Double?,
    val createdAtEpochSec: Long?,
    val volume24hUsd: Double?,
    val tx24h: TxCounts?,
    val priceChange24hPct: Double?,
    /** GeckoTerminal community "suspicious" reports, when the data includes them. */
    val suspiciousReports: Int?,
) {
    /** The token on the other side of the pool from [tokenAddress], or null if the pool doesn't hold it. */
    fun counterpartOf(tokenAddress: String): String? = when (tokenAddress) {
        baseTokenAddress -> quoteTokenAddress
        quoteTokenAddress -> baseTokenAddress
        else -> null
    }
}

data class HolderSnapshot(
    val rank: Int,
    val address: String,
    /** For example "LP" for a liquidity pool account. */
    val label: String?,
    val percentage: Double?,
    val valueUsd: Double?,
)

data class TokenSnapshot(
    val address: String,
    val name: String?,
    val symbol: String?,
    val decimals: Int?,
    val imageUrl: String?,
    val coingeckoCoinId: String?,
    val priceUsd: Double?,
    val fdvUsd: Double?,
    val marketCapUsd: Double?,
    val volume24hUsd: Double?,
    val totalReserveUsd: Double?,
    val gtScore: Double?,
    val gtVerified: Boolean?,
    val holdersCount: Long?,
    /** Share of supply held by the 10 largest accounts (token info; can include pools and exchanges). */
    val top10SharePct: Double?,
    val mintAuthority: TriState,
    val freezeAuthority: TriState,
    val honeypot: TriState,
    val developerHoldingPct: Double?,
    val launchpad: LaunchpadState?,
    val pools: List<PoolSnapshot>,
    /** Top holders with labels; null when that data isn't available. */
    val topHolders: List<HolderSnapshot>?,
    /** False when the token info call failed (security fields are then all unknown). */
    val infoAvailable: Boolean,
    /** False when neither the token nor the pools call returned market data. */
    val marketAvailable: Boolean,
) {
    val displaySymbol: String get() = symbol?.takeIf { it.isNotBlank() } ?: "${address.take(4)}…"
    val displayName: String get() = name?.takeIf { it.isNotBlank() } ?: displaySymbol
}

/** Assets deep enough to count as "real money" on the other side of a pool. */
object KnownAssets {
    const val WSOL = "So11111111111111111111111111111111111111112"
    const val USDC = "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"
    const val USDT = "Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB"

    /** SKR, the Seeker / Solana Mobile token (CoinGecko id `seeker`). */
    const val SKR = "SKRbvo6Gf7GondiT3BbTfuRDPqLWei4j2Qy2NPGZhW3"

    /**
     * Quote assets: SOL, major stablecoins, large liquid-staking SOL tokens and the two big wrapped BTCs (pump.fun now
     * pairs some launches with WBTC; WBTC and cbBTC had $4.1M and $8.8M in Solana pools on 2026-12-11).
     */
    val QUOTE_ASSETS: Set<String> = setOf(
        WSOL,
        USDC,
        USDT,
        "2b1kV6DkPAnxd5ixfnxCpjxmKwqjjaYmCZfHsFu24GXo", // PYUSD
        "mSoLzYCxHdYgdzU16g5QSh3i5K3z3KZK7ytfqcJm7So", // mSOL
        "J1toso1uCk3RLmjorhTtrVwY9HJ7X8V9yYac6Y7kGCPn", // JitoSOL
        "bSo13r4TkiE4KumL71LsHTPpL2euBYLFx6h9HP3piy1", // bSOL
        "jupSoLaHXQiZZTSfEWMTRRgpnyFm8f6sZdosWBjx93v", // JupSOL
        "3NZ9JMVBmGAqocybic2c7LQCJScmgsAZ6vQqTDzcqmJh", // WBTC (Wormhole)
        "cbbtcf3aa214zXHbiAZQwf4122FBYbraNdFqgw4iMij", // cbBTC (Coinbase)
    )

    fun isQuoteAsset(address: String?): Boolean = address != null && address in QUOTE_ASSETS
}
