package app.tailguard.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetModelTest {

    private val now = 1_765_000_000_000L

    private fun holding(mint: String, symbol: String, value: Double) =
        WalletHolding(mint, false, symbol, null, null, 1.0, value, value, null, 1_000_000.0)

    private fun done(verdict: RiskEngine.Verdict, impact: Double?, noDeepPool: Boolean = false) = WalletXray.Check.Done(
        verdict, 0, "", impact?.let { WalletXray.Exit(100.0 - it, it, WalletXray.ExitMethod.POOLS, ExitEstimator.Confidence.MEDIUM) }, noDeepPool,
    )

    @Test
    fun riskiestPrefersHighRiskThenNoPoolThenCaution() {
        val rows = listOf(
            WalletXray.Row(holding("A1", "CAU", 500.0), false, null, done(RiskEngine.Verdict.CAUTION, 30.0)),
            WalletXray.Row(holding("A2", "NOPOOL", 50.0), false, null, done(RiskEngine.Verdict.LOWER_RISK, null, noDeepPool = true)),
            WalletXray.Row(holding("A3", "HIGH", 10.0), false, WalletXray.Exit(9.0, 10.0, WalletXray.ExitMethod.POOLS, null), done(RiskEngine.Verdict.HIGH_RISK, 10.0)),
            WalletXray.Row(holding("A4", "OK", 900.0), false, null, done(RiskEngine.Verdict.LOWER_RISK, 1.0)),
        )
        assertEquals("HIGH", WidgetModel.riskiest(rows)!!.holding.symbol)
        assertEquals("NOPOOL", WidgetModel.riskiest(rows.filterNot { it.holding.symbol == "HIGH" })!!.holding.symbol)
        assertEquals("CAU", WidgetModel.riskiest(rows.filter { it.holding.symbol in setOf("CAU", "OK") })!!.holding.symbol)
        assertNull(WidgetModel.riskiest(rows.filter { it.holding.symbol == "OK" }))
    }

    @Test
    fun emptyWidgetInvitesAnXray() {
        val lines = WidgetModel.lines(null, emptyList(), now)
        assertEquals("Open Tailguard", lines.value)
        assertEquals("Watchlist empty: tap Watch on a risk card for alerts.", lines.watch)
        assertNull(lines.riskiest)
    }

    @Test
    fun xrayLinesShowExitScreenAndRiskiest() {
        val snap = XraySnapshot(
            address = SampleWallet.ADDRESS, sample = true, screenTotalUsd = 180_420.0,
            estimatedScreenUsd = 173_392.0, estimatedExitUsd = 152_592.0, haircutPct = 12.0,
            checkedCount = 8, riskyCount = 6, riskiestMint = "M", riskiestSymbol = "MemeLife",
            riskiestVerdict = RiskEngine.Verdict.HIGH_RISK, riskiestImpactPct = 43.6, atMs = now - 5 * 60_000,
        )
        val lines = WidgetModel.lines(snap, emptyList(), now)
        assertEquals("If sold now (estimate)", lines.label)
        assertEquals("≈ \$152.6k  (−12.0%)", lines.value)
        assertEquals("of \$173.4k on screen · 6 of 8 checked risky", lines.detail)
        assertEquals("Riskiest: MemeLife · High risk · exit −43.6%", lines.riskiest)
        assertEquals("Sample wallet · X-ray 5 min ago · CoinGecko data", lines.footer)
    }

    @Test
    fun emptyWalletSaysSoInsteadOfZeroDollars() {
        val snap = XraySnapshot(address = "A", sample = false, estimatedScreenUsd = 0.0, estimatedExitUsd = 0.0, checkedCount = 0, riskyCount = 0, atMs = now)
        val lines = WidgetModel.lines(snap, emptyList(), now)
        assertEquals("Nothing to price", lines.value)
        assertEquals("Your wallet · X-ray just now · CoinGecko data", lines.footer)
        assertTrue(!snap.hasValue)
    }

    @Test
    fun watchLineShowsTheLatestAlertOfTheDay() {
        val base = WatchItem(mint = "M1", symbol = "BONK", addedAtMs = now - 3_600_000)
        assertEquals("Watching 1 · not checked yet", WidgetModel.watchLine(listOf(base), now))
        val checked = base.copy(lastCheckMs = now - 120_000)
        assertEquals("Watching 1 · no alerts · checked 2 min ago", WidgetModel.watchLine(listOf(checked), now))
        val alerted = checked.copy(lastAlert = "BONK price down 22.0%", lastAlertMs = now - 3 * 3_600_000)
        val other = WatchItem(mint = "M2", symbol = "JUP", addedAtMs = now, lastAlert = "JUP is now Caution", lastAlertMs = now - 30 * 3_600_000)
        assertEquals("Watching 2 · BONK price down 22.0% (3 h ago)", WidgetModel.watchLine(listOf(alerted, other), now))
    }

    @Test
    fun agoFallsBackToTheUtcDate() {
        assertEquals("just now", WidgetModel.ago(now, now))
        assertTrue(WidgetModel.ago(now - 3 * 86_400_000L, now).endsWith(" UTC"))
    }
}
