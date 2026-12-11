package app.tailguard.domain

import kotlin.math.roundToInt

/**
 * Turns a [TokenSnapshot] into a list of plain-language signals and one verdict.
 *
 * Every signal adds risk points; the verdict comes from the total, with two "critical" signals that make it
 * High risk on their own. Missing data is never treated as good: it becomes an UNKNOWN signal, and too many
 * unknowns give "Not enough data" instead of a reassuring verdict. The weights and thresholds are listed in
 * [Weights] and [Thresholds] so the README can quote them.
 */
object RiskEngine {

    enum class Level { GOOD, INFO, WARN, BAD, UNKNOWN }

    enum class Verdict(val label: String) {
        HIGH_RISK("High risk"),
        CAUTION("Caution"),
        LOWER_RISK("Lower risk"),
        NOT_ENOUGH_DATA("Not enough data"),
    }

    data class Signal(
        val id: String,
        val title: String,
        val level: Level,
        val detail: String,
        val points: Int = 0,
        /** Critical signals make the verdict High risk regardless of the score. */
        val critical: Boolean = false,
    )

    data class Report(
        val verdict: Verdict,
        val score: Int,
        val headline: String,
        val signals: List<Signal>,
        val unknownCount: Int,
    )

    object Weights {
        const val HONEYPOT = 60
        const val SELL_BLOCK = 25
        const val FREEZE = 30
        const val FREEZE_ESTABLISHED = 5
        const val MINT = 15
        const val MINT_ESTABLISHED = 5
        const val GT_SCORE_LOW = 15
        const val GT_SCORE_MID = 7
        const val CONCENTRATION_HIGH = 15
        const val CONCENTRATION_MID = 7
        const val DEV_HIGH = 10
        const val DEV_MID = 5
        const val AGE_DAY = 10
        const val AGE_WEEK = 5
        const val LIQUIDITY_NONE = 20
        const val LIQUIDITY_LOW = 20
        const val LIQUIDITY_MID = 10
        const val ONE_SIDED = 10
        const val THIN_TRADING = 5
        const val LAUNCHPAD = 10
    }

    object Thresholds {
        const val HIGH_RISK_SCORE = 45
        const val CAUTION_SCORE = 20
        /** This many unknown core signals (out of 8) means "Not enough data" unless the score is already high. */
        const val MAX_UNKNOWN_CORE = 4
        const val GT_SCORE_LOW = 30.0
        const val GT_SCORE_OK = 60.0
        const val TOP10_HIGH = 70.0
        const val TOP10_MID = 40.0
        const val DEV_HIGH = 10.0
        const val DEV_MID = 2.0
        const val LIQUIDITY_LOW_USD = 10_000.0
        const val LIQUIDITY_OK_USD = 100_000.0
        const val DAY_SEC = 86_400L
        const val WEEK_SEC = 7 * 86_400L
        const val MIN_BUYS_FOR_SELL_CHECK = 20
        const val ONE_SIDED_RATIO = 0.2
        const val THIN_TRADING_TX = 10
    }

    /** Signals that, when unknown, count toward "Not enough data". */
    private val CORE_IDS = setOf("honeypot", "freeze", "mint", "gt_score", "holders", "developer", "pool_age", "liquidity")

    fun assess(token: TokenSnapshot, nowEpochSec: Long): Report {
        val established = token.gtVerified == true && token.coingeckoCoinId != null
        val signals = listOf(
            honeypot(token),
            freeze(token, established),
            mint(token, established),
            gtScore(token),
            holders(token),
            developer(token),
            poolAge(token, nowEpochSec),
            liquidity(token),
            buysVsSells(token),
            launchpad(token),
            community(token),
        ).filterNotNull()

        val score = signals.sumOf { it.points }
        val unknownCore = signals.count { it.level == Level.UNKNOWN && it.id in CORE_IDS }
        val verdict = when {
            signals.any { it.critical } -> Verdict.HIGH_RISK
            score >= Thresholds.HIGH_RISK_SCORE -> Verdict.HIGH_RISK
            !token.infoAvailable && !token.marketAvailable -> Verdict.NOT_ENOUGH_DATA
            unknownCore >= Thresholds.MAX_UNKNOWN_CORE -> Verdict.NOT_ENOUGH_DATA
            score >= Thresholds.CAUTION_SCORE -> Verdict.CAUTION
            else -> Verdict.LOWER_RISK
        }
        return Report(
            verdict = verdict,
            score = score,
            headline = headline(verdict, signals, unknownCore),
            signals = signals.sortedWith(compareBy({ order(it.level) }, { -it.points })),
            unknownCount = signals.count { it.level == Level.UNKNOWN },
        )
    }

    private fun order(level: Level) = when (level) {
        Level.BAD -> 0
        Level.WARN -> 1
        Level.UNKNOWN -> 2
        Level.INFO -> 3
        Level.GOOD -> 4
    }

    private fun headline(verdict: Verdict, signals: List<Signal>, unknownCore: Int): String {
        val worst = signals.filter { it.level == Level.BAD || it.level == Level.WARN }
            .sortedWith(compareBy({ !it.critical }, { -it.points }))
            .take(2)
            .map { it.title.replaceFirstChar { c -> c.lowercase() } } // keep acronyms such as "GT"
        return when (verdict) {
            Verdict.HIGH_RISK -> "High risk: ${worst.joinToString(" and ").ifEmpty { "several warning signs" }}."
            Verdict.CAUTION -> "Caution: ${worst.joinToString(" and ").ifEmpty { "some warning signs" }}."
            Verdict.NOT_ENOUGH_DATA -> "Not enough data: $unknownCore key checks are unknown, so treat this token as unproven."
            Verdict.LOWER_RISK -> if (worst.isEmpty()) {
                "Lower risk on the checks available. Still check what you are buying."
            } else {
                "Lower risk overall; note ${worst.joinToString(" and ")}."
            }
        }
    }

    private fun honeypot(t: TokenSnapshot): Signal = when (t.honeypot) {
        TriState.YES -> Signal("honeypot", "Flagged as a honeypot", Level.BAD, "The data source flags this token as a honeypot: buyers may not be able to sell.", Weights.HONEYPOT, critical = true)
        TriState.NO -> Signal("honeypot", "Not flagged as a honeypot", Level.GOOD, "The data source's honeypot check found no sell block.")
        TriState.UNKNOWN -> Signal("honeypot", "Honeypot check unknown", Level.UNKNOWN, "The data source has no honeypot result for this token.")
    }

    private fun freeze(t: TokenSnapshot, established: Boolean): Signal = when (t.freezeAuthority) {
        TriState.YES -> if (established) {
            Signal("freeze", "Freeze authority on", Level.INFO, "The issuer can freeze token accounts. That is normal for regulated stablecoins and some listed tokens.", Weights.FREEZE_ESTABLISHED)
        } else {
            Signal("freeze", "Freeze authority on", Level.BAD, "Someone can freeze holders' token accounts, which can stop you from selling.", Weights.FREEZE)
        }
        TriState.NO -> Signal("freeze", "Freeze authority off", Level.GOOD, "No one can freeze your tokens.")
        TriState.UNKNOWN -> Signal("freeze", "Freeze authority unknown", Level.UNKNOWN, "Not reported for this token.")
    }

    private fun mint(t: TokenSnapshot, established: Boolean): Signal = when (t.mintAuthority) {
        TriState.YES -> if (established) {
            Signal("mint", "Mint authority on", Level.INFO, "The issuer can create more tokens. Common for listed tokens with a known issuer, but it can dilute holders.", Weights.MINT_ESTABLISHED)
        } else {
            Signal("mint", "Mint authority on", Level.WARN, "Someone can create more tokens at any time and dilute holders.", Weights.MINT)
        }
        TriState.NO -> Signal("mint", "Mint authority off", Level.GOOD, "The supply can't be increased.")
        TriState.UNKNOWN -> Signal("mint", "Mint authority unknown", Level.UNKNOWN, "Not reported for this token.")
    }

    private fun gtScore(t: TokenSnapshot): Signal {
        val score = t.gtScore ?: return Signal("gt_score", "GT Score unknown", Level.UNKNOWN, "GeckoTerminal has no trust score for this token.")
        val shown = score.roundToInt()
        return when {
            score < Thresholds.GT_SCORE_LOW -> Signal("gt_score", "Low GT Score ($shown/100)", Level.BAD, "GeckoTerminal's trust score (pools, transactions, age, info, holders) is low.", Weights.GT_SCORE_LOW)
            score < Thresholds.GT_SCORE_OK -> Signal("gt_score", "Middling GT Score ($shown/100)", Level.WARN, "GeckoTerminal's trust score (pools, transactions, age, info, holders) is middling.", Weights.GT_SCORE_MID)
            else -> Signal("gt_score", "GT Score $shown/100", Level.GOOD, "GeckoTerminal's trust score is ${if (t.gtVerified == true) "good and the token info is verified" else "good"}.")
        }
    }

    /**
     * Holder concentration. With the labelled top-holders list, liquidity-pool accounts ("LP") are left out,
     * because tokens sitting in a pool aren't a whale that can dump. Otherwise the token info's top-10 share
     * is used, which can include pools and exchanges (said so in the detail).
     */
    private fun holders(t: TokenSnapshot): Signal {
        val list = t.topHolders?.takeIf { it.isNotEmpty() }
        val (share, detailSource) = when {
            list != null -> {
                val nonPool = list.sortedBy { it.rank }.filterNot { it.label.equals("LP", ignoreCase = true) }.take(10)
                val sum = nonPool.mapNotNull { it.percentage }.sum()
                sum to "the 10 largest holders outside liquidity pools"
            }
            t.top10SharePct != null -> t.top10SharePct to "the 10 largest accounts (this can include pools and exchanges)"
            else -> return Signal("holders", "Holder concentration unknown", Level.UNKNOWN, "No holder distribution is available for this token yet.")
        }
        val pct = formatPct(share)
        return when {
            share >= Thresholds.TOP10_HIGH -> Signal("holders", "Top 10 hold $pct", Level.BAD, "$pct of the supply is held by $detailSource. A few wallets can crash the price.", Weights.CONCENTRATION_HIGH)
            share >= Thresholds.TOP10_MID -> Signal("holders", "Top 10 hold $pct", Level.WARN, "$pct of the supply is held by $detailSource.", Weights.CONCENTRATION_MID)
            else -> Signal("holders", "Top 10 hold $pct", Level.GOOD, "$pct of the supply is held by $detailSource.")
        }
    }

    private fun developer(t: TokenSnapshot): Signal {
        val pct = t.developerHoldingPct ?: return Signal("developer", "Developer holding unknown", Level.UNKNOWN, "The creator's wallet or balance isn't reported for this token.")
        val shown = formatPct(pct)
        return when {
            pct >= Thresholds.DEV_HIGH -> Signal("developer", "Developer holds $shown", Level.BAD, "The creator's wallet still holds $shown of the supply.", Weights.DEV_HIGH)
            pct >= Thresholds.DEV_MID -> Signal("developer", "Developer holds $shown", Level.WARN, "The creator's wallet still holds $shown of the supply.", Weights.DEV_MID)
            else -> Signal("developer", "Developer holds $shown", Level.GOOD, "The creator's wallet holds little or none of the supply.")
        }
    }

    private fun poolAge(t: TokenSnapshot, nowEpochSec: Long): Signal {
        val oldest = t.pools.mapNotNull { it.createdAtEpochSec }.minOrNull()
            ?: return Signal("pool_age", "Pool age unknown", Level.UNKNOWN, "No pool creation time is available.")
        val age = (nowEpochSec - oldest).coerceAtLeast(0)
        val shown = formatAge(age)
        return when {
            age < Thresholds.DAY_SEC -> Signal("pool_age", "Trading for only $shown", Level.BAD, "The oldest pool is $shown old. Most rugs happen in the first hours.", Weights.AGE_DAY)
            age < Thresholds.WEEK_SEC -> Signal("pool_age", "Trading for $shown", Level.WARN, "The oldest pool is $shown old.", Weights.AGE_WEEK)
            else -> Signal("pool_age", "Trading for $shown", Level.GOOD, "The oldest pool is $shown old.")
        }
    }

    private fun liquidity(t: TokenSnapshot): Signal {
        if (KnownAssets.isQuoteAsset(t.address)) {
            return Signal("liquidity", "Deep liquidity", Level.GOOD, "A major Solana asset traded across many pools and venues.")
        }
        if (t.pools.isEmpty()) {
            return if (t.marketAvailable) {
                Signal("liquidity", "No liquid pool found", Level.BAD, "No trading pool was found for this token.", Weights.LIQUIDITY_NONE)
            } else {
                Signal("liquidity", "Liquidity unknown", Level.UNKNOWN, "Pool data couldn't be loaded.")
            }
        }
        val usable = ExitEstimator.usablePools(t)
        if (usable.isEmpty()) {
            return Signal("liquidity", "No SOL, stablecoin or BTC pool", Level.BAD, "None of the ${t.pools.size} pools pairs it with SOL, a major stablecoin or wrapped BTC, so selling for real money is hard.", Weights.LIQUIDITY_NONE)
        }
        val reserve = usable.sumOf { it.reserveUsd ?: 0.0 }
        val shown = Money.usdCompact(reserve)
        return when {
            reserve < Thresholds.LIQUIDITY_LOW_USD -> Signal("liquidity", "Very low liquidity ($shown)", Level.BAD, "Only $shown (both sides) sits in pools against SOL, stablecoins or BTC. Small sales move the price a lot.", Weights.LIQUIDITY_LOW)
            reserve < Thresholds.LIQUIDITY_OK_USD -> Signal("liquidity", "Low liquidity ($shown)", Level.WARN, "$shown (both sides) sits in pools against SOL, stablecoins or BTC.", Weights.LIQUIDITY_MID)
            else -> Signal("liquidity", "Liquidity $shown", Level.GOOD, "$shown (both sides) sits in pools against SOL, stablecoins or BTC.")
        }
    }

    private fun buysVsSells(t: TokenSnapshot): Signal? {
        val counts = t.pools.mapNotNull { it.tx24h }
        if (counts.isEmpty()) return null
        val buys = counts.sumOf { it.buys }
        val sells = counts.sumOf { it.sells }
        return when {
            buys >= Thresholds.MIN_BUYS_FOR_SELL_CHECK && sells == 0 -> Signal("buys_sells", "No sells in 24h", Level.BAD, "$buys buys and no sells in the last 24 hours: a typical sign that selling is blocked.", Weights.SELL_BLOCK, critical = true)
            buys >= Thresholds.MIN_BUYS_FOR_SELL_CHECK && sells < buys * Thresholds.ONE_SIDED_RATIO -> Signal("buys_sells", "Few sells in 24h", Level.WARN, "$buys buys but only $sells sells in the last 24 hours.", Weights.ONE_SIDED)
            buys + sells < Thresholds.THIN_TRADING_TX -> Signal("buys_sells", "Very little trading", Level.WARN, "${tradeCount(buys + sells, "in the last 24 hours")}.", Weights.THIN_TRADING)
            else -> Signal("buys_sells", "Buys and sells both flowing", Level.GOOD, "$buys buys and $sells sells in the last 24 hours.")
        }
    }

    private fun launchpad(t: TokenSnapshot): Signal? {
        val lp = t.launchpad ?: return null
        if (lp.completed != false) return null
        val progress = lp.graduationPercentage?.let { " (${formatPct(it)} to graduation)" }.orEmpty()
        return Signal("launchpad", "Still on a launchpad curve", Level.WARN, "The token hasn't graduated from its launchpad bonding curve yet$progress.", Weights.LAUNCHPAD)
    }

    private fun community(t: TokenSnapshot): Signal? {
        val reports = t.pools.mapNotNull { it.suspiciousReports }
        if (reports.isEmpty()) return null
        val total = reports.sum()
        if (total == 0) return null
        return Signal("community", "$total suspicious report${if (total == 1) "" else "s"}", Level.INFO, "GeckoTerminal users reported this token's pools as suspicious $total time${if (total == 1) "" else "s"}. Reports are unverified.")
    }

    internal fun formatPct(value: Double): String = when {
        value >= 10 -> "${value.roundToInt()}%"
        value >= 1 -> "%.1f%%".format(java.util.Locale.US, value)
        else -> "%.2f%%".format(java.util.Locale.US, value)
    }

    /** "No trades in …", "Only 1 trade in …", "Only 7 trades in …". */
    internal fun tradeCount(n: Int, span: String): String = when (n) {
        0 -> "No trades $span"
        1 -> "Only 1 trade $span"
        else -> "Only $n trades $span"
    }

    internal fun formatAge(seconds: Long): String {
        fun unit(n: Long, name: String) = "$n $name${if (n == 1L) "" else "s"}"
        val day = Thresholds.DAY_SEC
        return when {
            seconds < 3_600 -> unit((seconds / 60).coerceAtLeast(1), "minute")
            seconds < day -> unit(seconds / 3_600, "hour")
            seconds < 60 * day -> unit(seconds / day, "day")
            seconds < 730 * day -> unit(seconds / (30 * day), "month")
            else -> unit(seconds / (365 * day), "year")
        }
    }
}
