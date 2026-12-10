package app.tailguard.domain

import kotlinx.serialization.Serializable
import kotlin.math.abs

/**
 * Watchlist rules and their evaluation (plain Kotlin, unit-tested).
 *
 * Each watched token keeps reference values: the price and liquidity when it was added (or at the last alert of
 * that kind) and the risk checks as they were. An alert fires once per real change, not on every background
 * check, and the reference then moves to the new value.
 */
@Serializable
data class WatchRules(
    /** Alert when the price moves at least this many percent, up or down, from the reference. Null = off. */
    val priceMovePct: Double? = DEFAULT_PRICE_MOVE_PCT,
    /** Alert when liquidity (CoinGecko's total reserve across the token's pools) falls this many percent below its high. Null = off. */
    val liquidityDropPct: Double? = DEFAULT_LIQUIDITY_DROP_PCT,
    /** Alert when the verdict gets worse or a check turns red: holder concentration, mint or freeze authority, a sell block. */
    val riskWorsens: Boolean = true,
    /** Alert when sellers outnumber buyers [SELL_PRESSURE_RATIO] to 1 over 24 hours (at least [SELL_PRESSURE_MIN_TRADES] trades). */
    val sellPressure: Boolean = true,
) {
    val needsFullCheck: Boolean get() = riskWorsens || sellPressure
    val anyOn: Boolean get() = priceMovePct != null || liquidityDropPct != null || riskWorsens || sellPressure

    companion object {
        const val DEFAULT_PRICE_MOVE_PCT = 20.0
        const val DEFAULT_LIQUIDITY_DROP_PCT = 30.0
        const val SELL_PRESSURE_RATIO = 2.0
        const val SELL_PRESSURE_MIN_TRADES = 20
    }
}

/** The values new data is compared with. */
@Serializable
data class WatchRefs(
    val priceUsd: Double? = null,
    /** The highest liquidity seen since the token was added or since the last liquidity alert. */
    val reserveUsd: Double? = null,
    val verdict: RiskEngine.Verdict? = null,
    /** Signal id -> level at the last full check. */
    val levels: Map<String, RiskEngine.Level> = emptyMap(),
    val sellPressure: Boolean? = null,
)

/** What the last check saw (shown in the watchlist and the widget). */
@Serializable
data class WatchLast(
    val priceUsd: Double? = null,
    val reserveUsd: Double? = null,
    val change24hPct: Double? = null,
    val verdict: RiskEngine.Verdict? = null,
    val headline: String? = null,
)

@Serializable
data class WatchItem(
    val mint: String,
    val symbol: String,
    val name: String? = null,
    val addedAtMs: Long,
    val rules: WatchRules = WatchRules(),
    val refs: WatchRefs = WatchRefs(),
    val last: WatchLast = WatchLast(),
    /** Last price/liquidity check and last full risk check (epoch ms; 0 = never). */
    val lastCheckMs: Long = 0,
    val lastFullCheckMs: Long = 0,
    /** The latest alert's title, for the watchlist and the widget. */
    val lastAlert: String? = null,
    val lastAlertMs: Long = 0,
    /** Why the last check couldn't read this token, if it failed. */
    val lastError: String? = null,
)

/** One price/liquidity reading from the batch price endpoint. */
data class WatchQuote(val priceUsd: Double?, val reserveUsd: Double?, val change24hPct: Double?)

data class WatchAlert(val mint: String, val symbol: String, val kind: Kind, val title: String, val text: String) {
    enum class Kind { PRICE, LIQUIDITY, RISK, SELL_PRESSURE }
}

object WatchEvaluator {

    /** Signals whose turn to red (BAD) raises a risk alert. GeckoTerminal community reports are INFO only. */
    private val ALERT_SIGNALS = setOf("honeypot", "freeze", "mint", "gt_score", "holders", "developer", "liquidity", "buys_sells", "launchpad")

    /** The state a new watch starts from: the risk card the user is looking at. Price and liquidity fill in on the first check. */
    fun start(snapshot: TokenSnapshot, report: RiskEngine.Report, rules: WatchRules, nowMs: Long): WatchItem = WatchItem(
        mint = snapshot.address,
        symbol = snapshot.displaySymbol,
        name = snapshot.name,
        addedAtMs = nowMs,
        rules = rules,
        refs = WatchRefs(
            priceUsd = snapshot.priceUsd,
            // Filled by the first batch-price reading, so later readings compare like with like.
            reserveUsd = null,
            verdict = report.verdict.takeUnless { it == RiskEngine.Verdict.NOT_ENOUGH_DATA },
            levels = report.signals.associate { it.id to it.level },
            sellPressure = sellPressure(snapshot),
        ),
        last = WatchLast(priceUsd = snapshot.priceUsd, reserveUsd = snapshot.totalReserveUsd, verdict = report.verdict, headline = report.headline),
        lastFullCheckMs = nowMs,
    )

    /** True when sellers outnumber buyers 2 to 1 over 24 h with enough trades to mean something; null without trade data. */
    fun sellPressure(snapshot: TokenSnapshot): Boolean? {
        val counts = snapshot.pools.mapNotNull { it.tx24h }
        if (counts.isEmpty()) return null
        val buys = counts.sumOf { it.buys }
        val sells = counts.sumOf { it.sells }
        if (buys + sells < WatchRules.SELL_PRESSURE_MIN_TRADES) return false
        return sells >= buys * WatchRules.SELL_PRESSURE_RATIO
    }

    data class Result(val item: WatchItem, val alerts: List<WatchAlert>)

    /**
     * Compares new data with the item's references. [quote] comes from the cheap batch price call; [full] is a
     * fresh full scan (null when none ran this time). Returns the updated item and the alerts to show.
     */
    fun evaluate(
        item: WatchItem,
        quote: WatchQuote?,
        full: Pair<TokenSnapshot, RiskEngine.Report>?,
        nowMs: Long,
    ): Result {
        val rules = item.rules
        var refs = item.refs
        val alerts = mutableListOf<WatchAlert>()
        val symbol = item.symbol

        val price = quote?.priceUsd ?: full?.first?.priceUsd
        if (price != null && price > 0) {
            val ref = refs.priceUsd
            val limit = rules.priceMovePct
            if (ref == null || ref <= 0) {
                refs = refs.copy(priceUsd = price)
            } else if (limit != null) {
                val move = 100.0 * (price - ref) / ref
                if (abs(move) >= limit) {
                    val dir = if (move > 0) "up" else "down"
                    alerts += WatchAlert(
                        item.mint, symbol, WatchAlert.Kind.PRICE,
                        "$symbol price $dir ${Money.pct(abs(move))}",
                        "Now \$${Money.price(price)}, was \$${Money.price(ref)}. Source: CoinGecko API.",
                    )
                    refs = refs.copy(priceUsd = price)
                }
            }
        }

        val reserve = quote?.reserveUsd
        if (reserve != null && reserve >= 0) {
            val ref = refs.reserveUsd
            val limit = rules.liquidityDropPct
            when {
                ref == null || ref <= 0 -> refs = refs.copy(reserveUsd = reserve)
                limit != null && 100.0 * (ref - reserve) / ref >= limit -> {
                    val drop = 100.0 * (ref - reserve) / ref
                    alerts += WatchAlert(
                        item.mint, symbol, WatchAlert.Kind.LIQUIDITY,
                        "$symbol liquidity down ${Money.pct(drop)}",
                        "Its pools now hold ${Money.usdCompact(reserve)}, down from ${Money.usdCompact(ref)}. Selling moves the price more now. Source: CoinGecko API.",
                    )
                    refs = refs.copy(reserveUsd = reserve)
                }
                // Track the high, so a later drop counts from the peak (a pulled pool after a pump still alerts).
                reserve > ref -> refs = refs.copy(reserveUsd = reserve)
            }
        }

        if (full != null) {
            val (snapshot, report) = full
            if (rules.riskWorsens) {
                val refVerdict = refs.verdict
                val worse = refVerdict != null && rank(report.verdict) != null && rank(report.verdict)!! > (rank(refVerdict) ?: Int.MAX_VALUE)
                val turnedRed = report.signals.filter {
                    it.id in ALERT_SIGNALS && it.level == RiskEngine.Level.BAD && refs.levels[it.id] != null && refs.levels[it.id] != RiskEngine.Level.BAD
                }
                if (worse || turnedRed.isNotEmpty()) {
                    val title = if (worse) "$symbol is now ${report.verdict.label}" else "$symbol: ${turnedRed.first().title}"
                    val news = turnedRed.joinToString("; ") { it.title }.takeIf { it.isNotEmpty() }?.let { " New: $it." }.orEmpty()
                    alerts += WatchAlert(item.mint, symbol, WatchAlert.Kind.RISK, title, report.headline + news)
                }
            }
            val pressure = sellPressure(snapshot)
            if (rules.sellPressure && pressure == true && refs.sellPressure != true) {
                val counts = snapshot.pools.mapNotNull { it.tx24h }
                alerts += WatchAlert(
                    item.mint, symbol, WatchAlert.Kind.SELL_PRESSURE,
                    "$symbol: sellers outnumber buyers",
                    "${counts.sumOf { it.sells }} sells and ${counts.sumOf { it.buys }} buys in the last 24 hours. Source: CoinGecko API (GeckoTerminal).",
                )
            }
            refs = refs.copy(
                verdict = report.verdict.takeUnless { it == RiskEngine.Verdict.NOT_ENOUGH_DATA } ?: refs.verdict,
                levels = refs.levels + report.signals.filter { it.level != RiskEngine.Level.UNKNOWN }.associate { it.id to it.level },
                sellPressure = pressure ?: refs.sellPressure,
            )
        }

        val last = WatchLast(
            priceUsd = price ?: item.last.priceUsd,
            reserveUsd = reserve ?: item.last.reserveUsd,
            change24hPct = quote?.change24hPct ?: item.last.change24hPct,
            verdict = full?.second?.verdict ?: item.last.verdict,
            headline = full?.second?.headline ?: item.last.headline,
        )
        val updated = item.copy(
            refs = refs,
            last = last,
            lastCheckMs = if (quote != null || full != null) nowMs else item.lastCheckMs,
            lastFullCheckMs = if (full != null) nowMs else item.lastFullCheckMs,
            lastAlert = alerts.lastOrNull()?.title ?: item.lastAlert,
            lastAlertMs = if (alerts.isNotEmpty()) nowMs else item.lastAlertMs,
            lastError = if (quote == null && full == null) item.lastError else null,
        )
        return Result(updated, alerts)
    }

    /** Lower is better; "Not enough data" has no rank (it is neither better nor worse). */
    fun rank(verdict: RiskEngine.Verdict): Int? = when (verdict) {
        RiskEngine.Verdict.LOWER_RISK -> 0
        RiskEngine.Verdict.CAUTION -> 1
        RiskEngine.Verdict.HIGH_RISK -> 2
        RiskEngine.Verdict.NOT_ENOUGH_DATA -> null
    }
}

/** A link to Jupiter's swap page with the token on the sell side. Tailguard only opens the link; it signs nothing. */
object Jupiter {
    fun sellUrl(mint: String): String {
        val buy = if (mint == KnownAssets.USDC) KnownAssets.WSOL else KnownAssets.USDC
        return "https://jup.ag/swap/$mint-$buy"
    }
}
