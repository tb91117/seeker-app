package app.tailguard.domain

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The last finished wallet X-ray, kept for the home-screen widget. */
@Serializable
data class XraySnapshot(
    val address: String,
    val sample: Boolean,
    val screenTotalUsd: Double? = null,
    val estimatedScreenUsd: Double,
    val estimatedExitUsd: Double,
    val haircutPct: Double? = null,
    val checkedCount: Int,
    val riskyCount: Int,
    val riskiestMint: String? = null,
    val riskiestSymbol: String? = null,
    val riskiestVerdict: RiskEngine.Verdict? = null,
    val riskiestImpactPct: Double? = null,
    val riskiestNoDeepPool: Boolean = false,
    val atMs: Long,
) {
    /** False for an X-ray with nothing priced (an empty wallet, such as the Fake Wallet's). */
    val hasValue: Boolean get() = estimatedScreenUsd > 0 || checkedCount > 0
}

/** What the widget shows, as plain text (built here so it can be unit-tested; the widget only lays it out). */
data class WidgetLines(
    val label: String,
    val value: String,
    val detail: String,
    val riskiest: String?,
    val riskiestMint: String?,
    val riskiestVerdict: RiskEngine.Verdict?,
    val watch: String,
    val footer: String,
    /** Exit haircut in percent for colouring the value line, when known. */
    val haircutPct: Double?,
)

object WidgetModel {

    /** The checked holding to warn about first: High risk, then no SOL/stablecoin/BTC pool, then Caution; ties by exit impact and value. */
    fun riskiest(rows: List<WalletXray.Row>): WalletXray.Row? = rows
        .filter { row -> (row.check as? WalletXray.Check.Done)?.let { d -> severity(d) > 0 } == true }
        .maxWithOrNull(
            compareBy<WalletXray.Row>({ severity(it.check as WalletXray.Check.Done) })
                .thenBy { it.exit?.impactPct ?: 100.0 }
                .thenBy { it.holding.valueUsd ?: 0.0 },
        )

    private fun severity(check: WalletXray.Check.Done): Int = when {
        check.verdict == RiskEngine.Verdict.HIGH_RISK -> 3
        check.noDeepPool -> 2
        check.verdict == RiskEngine.Verdict.CAUTION -> 1
        else -> 0
    }

    fun snapshot(address: String, sample: Boolean, summary: WalletXray.Summary, rows: List<WalletXray.Row>, nowMs: Long): XraySnapshot {
        val worst = riskiest(rows)
        val done = worst?.check as? WalletXray.Check.Done
        return XraySnapshot(
            address = address,
            sample = sample,
            screenTotalUsd = summary.screenTotalUsd,
            estimatedScreenUsd = summary.estimatedScreenUsd,
            estimatedExitUsd = summary.estimatedExitUsd,
            haircutPct = summary.haircutPct,
            checkedCount = summary.checkedCount,
            riskyCount = summary.riskyCount,
            riskiestMint = worst?.holding?.mint,
            riskiestSymbol = worst?.holding?.symbol,
            riskiestVerdict = done?.verdict,
            riskiestImpactPct = worst?.exit?.impactPct,
            riskiestNoDeepPool = done?.noDeepPool == true,
            atMs = nowMs,
        )
    }

    fun lines(xray: XraySnapshot?, watch: List<WatchItem>, nowMs: Long): WidgetLines {
        val watchLine = watchLine(watch, nowMs)
        if (xray == null) {
            return WidgetLines(
                label = "Wallet X-ray",
                value = "Open Tailguard",
                detail = "X-ray your wallet (or the sample wallet) to see what selling it would really return.",
                riskiest = null,
                riskiestMint = null,
                riskiestVerdict = null,
                watch = watchLine,
                footer = "Data: CoinGecko API",
                haircutPct = null,
            )
        }
        val who = if (xray.sample) "Sample wallet" else "Your wallet"
        if (!xray.hasValue) {
            return WidgetLines(
                label = "Wallet X-ray",
                value = "Nothing to price",
                detail = "This wallet holds nothing Tailguard can price yet. Try the sample wallet in the app.",
                riskiest = null,
                riskiestMint = null,
                riskiestVerdict = null,
                watch = watchLine,
                footer = "$who · X-ray ${ago(xray.atMs, nowMs)} · CoinGecko data",
                haircutPct = null,
            )
        }
        val haircut = xray.haircutPct
        val value = "≈ " + Money.usdCompact(xray.estimatedExitUsd) + when {
            haircut == null -> ""
            haircut < 0.1 -> "  (<0.1%)"
            else -> "  (−" + Money.pct(haircut) + ")"
        }
        val riskiest = xray.riskiestSymbol?.let { symbol ->
            val what = when {
                xray.riskiestVerdict == RiskEngine.Verdict.HIGH_RISK -> "High risk"
                xray.riskiestNoDeepPool -> "no SOL/stablecoin/BTC pool"
                else -> xray.riskiestVerdict?.label ?: "risky"
            }
            val impact = xray.riskiestImpactPct?.let { if (it < 0.1) " · exit <0.1%" else " · exit −" + Money.pct(it) }.orEmpty()
            "Riskiest: $symbol · $what$impact"
        } ?: if (xray.checkedCount > 0) "No risky holding among the ${xray.checkedCount} largest checked." else null
        return WidgetLines(
            label = "If sold now (estimate)",
            value = value,
            detail = "of ${Money.usdCompact(xray.estimatedScreenUsd)} on screen · ${xray.riskyCount} of ${xray.checkedCount} checked risky",
            riskiest = riskiest,
            riskiestMint = xray.riskiestMint,
            riskiestVerdict = xray.riskiestVerdict,
            watch = watchLine,
            footer = "$who · X-ray ${ago(xray.atMs, nowMs)} · CoinGecko data",
            haircutPct = haircut,
        )
    }

    fun watchLine(watch: List<WatchItem>, nowMs: Long): String {
        if (watch.isEmpty()) return "Watchlist empty: tap Watch on a risk card for alerts."
        val recent = watch.filter { it.lastAlert != null && nowMs - it.lastAlertMs < 24 * 3_600_000L }.maxByOrNull { it.lastAlertMs }
        val checked = watch.maxOfOrNull { it.lastCheckMs }?.takeIf { it > 0 }
        val head = "Watching ${watch.size}"
        return when {
            recent != null -> "$head · ${recent.lastAlert} (${ago(recent.lastAlertMs, nowMs)})"
            checked != null -> "$head · no alerts · checked ${ago(checked, nowMs)}"
            else -> "$head · not checked yet"
        }
    }

    /** "just now", "12 min ago", "3 h ago", or the UTC date and time for anything older than a day. */
    fun ago(thenMs: Long, nowMs: Long): String {
        val minutes = (nowMs - thenMs).coerceAtLeast(0) / 60_000
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> "$minutes min ago"
            minutes < 24 * 60 -> "${minutes / 60} h ago"
            else -> DateTimeFormatter.ofPattern("MMM d HH:mm", Locale.US).withZone(ZoneOffset.UTC).format(Instant.ofEpochMilli(thenMs)) + " UTC"
        }
    }
}
