package app.tailguard.domain

/** The two Explore lists: CoinGecko's trending Solana pools (24 h) and the newest Solana pools. */
enum class ExploreList(val label: String, val description: String) {
    TRENDING("Trending", "Solana pools trending on GeckoTerminal over the last 24 hours."),
    NEW("New pools", "The newest Solana pools, minutes to hours old. Most new tokens fail; check before you buy."),
}

/** One token in an Explore list, taken from the pool it trades in. */
data class ExploreRow(
    /** Position in CoinGecko's list (1 = first). */
    val rank: Int,
    val tokenAddress: String,
    val symbol: String,
    val name: String?,
    /** The other side of the pool, e.g. "SOL". */
    val quoteSymbol: String?,
    val dexName: String?,
    val priceUsd: Double?,
    /** Only when the token is the pool's base token (GeckoTerminal reports these for the base side). */
    val fdvUsd: Double?,
    val change24hPct: Double?,
    val pool: PoolSnapshot,
    val preScreen: PreScreen.Result,
)

/**
 * A quick pre-screen of one pool from the pool data alone, for the Explore lists. It sees only the pool's age,
 * liquidity, 24 h trades, dex and community reports. The full risk card adds the token's mint and freeze
 * authority, holders, developer holding, honeypot check and GT Score, so the labels never say "safe" and the
 * screen says what was left out. Points and thresholds are the risk engine's ([RiskEngine.Weights]).
 */
object PreScreen {

    enum class Level(val label: String) {
        RED_FLAGS("Red flags"),
        CAUTION("Caution"),
        NO_POOL_FLAGS("No pool red flags"),
    }

    data class Flag(val text: String, val points: Int, val critical: Boolean = false)

    data class Result(val level: Level, val score: Int, val flags: List<Flag>) {
        /** The flags that add risk, worst first. */
        val warnings: List<Flag> get() = flags.filter { it.points > 0 }.sortedWith(compareBy({ !it.critical }, { -it.points }))
    }

    /** Dex ids whose pools are launchpad bonding curves (the token hasn't graduated to a normal pool yet). */
    private val LAUNCHPAD_HINTS = listOf("pump-fun", "launchlab", "moonshot", "-dbc", "bonding")

    fun isLaunchpad(dexId: String?): Boolean = dexId != null && LAUNCHPAD_HINTS.any { dexId.contains(it, ignoreCase = true) }

    fun assess(pool: PoolSnapshot, tokenAddress: String, nowEpochSec: Long): Result {
        val w = RiskEngine.Weights
        val t = RiskEngine.Thresholds
        val flags = mutableListOf<Flag>()

        pool.createdAtEpochSec?.let { created ->
            val age = (nowEpochSec - created).coerceAtLeast(0)
            val shown = RiskEngine.formatAge(age)
            when {
                age < t.DAY_SEC -> flags += Flag("Pool only $shown old", w.AGE_DAY)
                age < t.WEEK_SEC -> flags += Flag("Pool $shown old", w.AGE_WEEK)
            }
        }

        val counterpart = pool.counterpartOf(tokenAddress)
        val reserve = pool.reserveUsd
        when {
            !KnownAssets.isQuoteAsset(counterpart) -> flags += Flag("Not paired with SOL, a stablecoin or BTC", w.LIQUIDITY_NONE)
            reserve == null -> flags += Flag("Liquidity unknown", 0)
            reserve < t.LIQUIDITY_LOW_USD -> flags += Flag("Very low liquidity (${Money.usdCompact(reserve)})", w.LIQUIDITY_LOW)
            reserve < t.LIQUIDITY_OK_USD -> flags += Flag("Low liquidity (${Money.usdCompact(reserve)})", w.LIQUIDITY_MID)
        }

        pool.tx24h?.let { tx ->
            when {
                tx.buys >= t.MIN_BUYS_FOR_SELL_CHECK && tx.sells == 0 ->
                    flags += Flag("No sells in 24h (${tx.buys} buys)", w.SELL_BLOCK, critical = true)
                tx.buys >= t.MIN_BUYS_FOR_SELL_CHECK && tx.sells < tx.buys * t.ONE_SIDED_RATIO ->
                    flags += Flag("Few sells: ${tx.buys} buys, ${tx.sells} sells in 24h", w.ONE_SIDED)
                tx.total < t.THIN_TRADING_TX -> flags += Flag(RiskEngine.tradeCount(tx.total, "in 24h"), w.THIN_TRADING)
            }
        }

        if (isLaunchpad(pool.dexId)) flags += Flag("Still on a launchpad curve", w.LAUNCHPAD)

        pool.suspiciousReports?.takeIf { it > 0 }?.let { n ->
            flags += Flag("$n suspicious report${if (n == 1) "" else "s"} (unverified)", 0)
        }

        val score = flags.sumOf { it.points }
        val level = when {
            flags.any { it.critical } || score >= t.HIGH_RISK_SCORE -> Level.RED_FLAGS
            score >= t.CAUTION_SCORE -> Level.CAUTION
            else -> Level.NO_POOL_FLAGS
        }
        return Result(level, score, flags)
    }
}
