package app.tailguard.domain

/**
 * Wallet X-ray: every holding's value on screen next to an ESTIMATE of what selling it would return.
 *
 * - Deep assets (native SOL and the quote assets in [KnownAssets.QUOTE_ASSETS]) count at screen value.
 * - The largest other holdings (up to [CHECKED_HOLDINGS], each worth at least [MIN_CHECK_VALUE_USD]) get the
 *   full Tailguard check: the same four calls and [RiskEngine] verdict as a scanned token, and the exit value
 *   from [ExitEstimator] (pools against the quote assets only: SOL, stablecoins, wrapped BTC).
 * - Every other holding gets a quick estimate from CoinGecko's `total_reserve_in_usd` for the token (all its
 *   pools, any pair), with the same constant-product formula. It needs no extra call but is optimistic, so it is
 *   labelled as a quick estimate.
 * Holdings without a price or a reserve show "unknown" and are left out of the totals (and counted).
 */
data class WalletHolding(
    /** The token mint; native SOL is mapped to wrapped SOL. */
    val mint: String,
    val native: Boolean,
    val symbol: String,
    val name: String?,
    val coingeckoCoinId: String?,
    val balance: Double?,
    val priceUsd: Double?,
    /** Value at the screen price (balance × price), as CoinGecko reports it. */
    val valueUsd: Double?,
    val change24hPct: Double?,
    /** CoinGecko's total reserve for this token across all of its pools, in USD. */
    val totalReserveUsd: Double?,
)

data class WalletBalances(
    val address: String,
    /** CoinGecko's total for the whole wallet (all holdings, not only the listed ones). */
    val totalValueUsd: Double?,
    val totalHoldings: Int,
    /** The largest holdings first (one page). */
    val holdings: List<WalletHolding>,
    val fetchedAtMs: Long,
    val stale: Boolean,
)

/** The SKR (Seeker) market card. */
data class SkrMarket(
    val priceUsd: Double,
    val change24hPct: Double?,
    val marketCapUsd: Double?,
    val volume24hUsd: Double?,
    val totalReserveUsd: Double?,
    val fetchedAtMs: Long,
    val stale: Boolean,
)

/** A public address anyone can try the X-ray on (the Fake Wallet and new wallets hold nothing). */
object SampleWallet {
    const val ADDRESS = "86xCnPeV69n6t3DnyGvkKobf9FdN2H9oiVDdaMpo2MMY"
    const val LABEL = "Sample wallet (public address, not yours)"
}

object WalletXray {
    const val CHECKED_HOLDINGS = 8
    const val MIN_CHECK_VALUE_USD = 1.0

    enum class ExitMethod { DEEP_ASSET, POOLS, QUICK }

    data class Exit(val receiveUsd: Double, val impactPct: Double, val method: ExitMethod, val confidence: ExitEstimator.Confidence?)

    sealed interface Check {
        data class Done(
            val verdict: RiskEngine.Verdict,
            val score: Int,
            val headline: String,
            /** From the quote-asset pools; null when there is no such pool (no honest estimate). */
            val exit: Exit?,
            val noDeepPool: Boolean,
        ) : Check

        data class Failed(val reason: String) : Check
    }

    data class Row(val holding: WalletHolding, val deepAsset: Boolean, val exit: Exit?, val check: Check?)

    data class Summary(
        val screenTotalUsd: Double?,
        val totalHoldings: Int,
        val listedCount: Int,
        /** Screen value of the holdings that aren't listed (CoinGecko's total minus the listed ones). */
        val notListedValueUsd: Double?,
        /** Screen value of the listed holdings that have an exit estimate... */
        val estimatedScreenUsd: Double,
        /** ...and what selling them would return (estimate). */
        val estimatedExitUsd: Double,
        val unknownCount: Int,
        val checkedCount: Int,
        val riskyCount: Int,
    ) {
        val haircutPct: Double? get() = if (estimatedScreenUsd > 0) 100.0 * (1.0 - estimatedExitUsd / estimatedScreenUsd) else null
    }

    fun isDeepAsset(h: WalletHolding): Boolean = h.native || KnownAssets.isQuoteAsset(h.mint)

    /** The holdings that get the full check: the largest non-deep holdings worth at least $1. */
    fun toCheck(balances: WalletBalances): List<WalletHolding> = balances.holdings
        .filter { !isDeepAsset(it) && (it.valueUsd ?: 0.0) >= MIN_CHECK_VALUE_USD }
        .sortedByDescending { it.valueUsd ?: 0.0 }
        .distinctBy { it.mint }
        .take(CHECKED_HOLDINGS)

    /** Quick estimate from the token's total reserve (all pools, any pair): optimistic, so confidence LOW. */
    fun quickExit(h: WalletHolding): Exit? {
        val value = h.valueUsd?.takeIf { it.isFinite() && it >= 0 } ?: return null
        if (isDeepAsset(h)) return Exit(value, 0.0, ExitMethod.DEEP_ASSET, null)
        val depth = h.totalReserveUsd?.takeIf { it.isFinite() && it > 0 } ?: return null
        if (value == 0.0) return Exit(0.0, 0.0, ExitMethod.QUICK, ExitEstimator.Confidence.LOW)
        return Exit(value * depth / (depth + value), 100.0 * value / (depth + value), ExitMethod.QUICK, ExitEstimator.Confidence.LOW)
    }

    /** The full check of one holding from its scanned snapshot. */
    fun check(h: WalletHolding, snapshot: TokenSnapshot, nowEpochSec: Long): Check.Done {
        val report = RiskEngine.assess(snapshot, nowEpochSec)
        val value = h.valueUsd?.takeIf { it.isFinite() && it >= 0 }
        val probe = ExitEstimator.estimate(snapshot, value ?: 1.0)
        val exit = when (probe) {
            is ExitEstimator.Estimate -> value?.let { Exit(probe.receiveUsd, probe.impactPct, ExitMethod.POOLS, probe.confidence) }
            ExitEstimator.DeepAsset -> value?.let { Exit(it, 0.0, ExitMethod.DEEP_ASSET, null) }
            is ExitEstimator.NoLiquidity -> null
        }
        return Check.Done(report.verdict, report.score, report.headline, exit, noDeepPool = probe is ExitEstimator.NoLiquidity)
    }

    fun rows(balances: WalletBalances, checks: Map<String, Check>): List<Row> = balances.holdings.map { h ->
        val check = checks[h.mint]
        val deep = isDeepAsset(h)
        val exit = when {
            deep -> quickExit(h)
            check is Check.Done -> check.exit
            else -> quickExit(h)
        }
        Row(h, deep, exit, check)
    }

    fun summarize(balances: WalletBalances, rows: List<Row>): Summary {
        val withExit = rows.filter { it.exit != null && it.holding.valueUsd != null }
        val listedValue = rows.sumOf { it.holding.valueUsd ?: 0.0 }
        val done = rows.mapNotNull { it.check as? Check.Done }
        return Summary(
            screenTotalUsd = balances.totalValueUsd,
            totalHoldings = maxOf(balances.totalHoldings, rows.size),
            listedCount = rows.size,
            notListedValueUsd = balances.totalValueUsd?.let { (it - listedValue).coerceAtLeast(0.0) },
            estimatedScreenUsd = withExit.sumOf { it.holding.valueUsd!! },
            estimatedExitUsd = withExit.sumOf { it.exit!!.receiveUsd },
            unknownCount = rows.count { it.exit == null && (it.holding.valueUsd ?: 0.0) > 0.0 },
            checkedCount = done.size,
            riskyCount = done.count { it.verdict == RiskEngine.Verdict.HIGH_RISK || it.verdict == RiskEngine.Verdict.CAUTION || it.noDeepPool },
        )
    }
}
