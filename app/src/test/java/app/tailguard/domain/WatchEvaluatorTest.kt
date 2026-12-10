package app.tailguard.domain

import app.tailguard.Fixtures
import app.tailguard.domain.ExitEstimatorTest.Companion.MINT
import app.tailguard.domain.ExitEstimatorTest.Companion.pool
import app.tailguard.domain.ExitEstimatorTest.Companion.token
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchEvaluatorTest {

    private val t0 = 1_765_000_000_000L
    private val sol = KnownAssets.WSOL

    private fun deepToken(tx: TxCounts? = TxCounts(buys = 300, sells = 250), freeze: TriState = TriState.NO, top10: Double? = 20.0) = token(
        pools = listOf(pool("P1", MINT, sol, 400_000.0, createdAt = 1_700_000_000L, tx = tx)),
        freeze = freeze,
        top10 = top10,
    )

    private fun watched(snapshot: TokenSnapshot = deepToken(), rules: WatchRules = WatchRules()): WatchItem {
        val report = RiskEngine.assess(snapshot, t0 / 1000)
        return WatchEvaluator.start(snapshot, report, rules, t0)
    }

    private fun full(snapshot: TokenSnapshot) = snapshot to RiskEngine.assess(snapshot, t0 / 1000)

    @Test
    fun startKeepsTheCardAsTheReference() {
        val item = watched()
        assertEquals(1.0, item.refs.priceUsd!!, 1e-9)
        assertNull(item.refs.reserveUsd) // filled by the first batch-price reading
        assertEquals(RiskEngine.Verdict.LOWER_RISK, item.refs.verdict)
        assertEquals(false, item.refs.sellPressure)
        assertEquals(t0, item.lastFullCheckMs)
    }

    @Test
    fun firstReadingSetsTheLiquidityReferenceWithoutAlerting() {
        val r = WatchEvaluator.evaluate(watched(), WatchQuote(1.01, 200_000.0, 2.0), null, t0 + 60_000)
        assertTrue(r.alerts.isEmpty())
        assertEquals(200_000.0, r.item.refs.reserveUsd!!, 1e-9)
        assertEquals(t0 + 60_000, r.item.lastCheckMs)
        assertEquals(2.0, r.item.last.change24hPct!!, 1e-9)
    }

    @Test
    fun priceAlertFiresOnceAtTheThresholdAndMovesTheReference() {
        var item = watched()
        val small = WatchEvaluator.evaluate(item, WatchQuote(0.85, null, null), null, t0 + 1)
        assertTrue(small.alerts.isEmpty()) // -15% < 20%
        item = small.item
        val big = WatchEvaluator.evaluate(item, WatchQuote(0.78, null, null), null, t0 + 2)
        assertEquals(1, big.alerts.size)
        assertEquals(WatchAlert.Kind.PRICE, big.alerts[0].kind)
        assertEquals("TST price down 22.0%", big.alerts[0].title)
        assertTrue(big.alerts[0].text.contains("Now $0.7800, was $1.00"))
        assertEquals(0.78, big.item.refs.priceUsd!!, 1e-9)
        assertEquals("TST price down 22.0%", big.item.lastAlert)
        // Same price again: no repeat.
        assertTrue(WatchEvaluator.evaluate(big.item, WatchQuote(0.78, null, null), null, t0 + 3).alerts.isEmpty())
        // Up 25% from the new reference.
        val up = WatchEvaluator.evaluate(big.item, WatchQuote(0.975, null, null), null, t0 + 4)
        assertEquals("TST price up 25.0%", up.alerts.single().title)
    }

    @Test
    fun priceRuleOffNeverAlerts() {
        val item = watched(rules = WatchRules(priceMovePct = null))
        assertTrue(WatchEvaluator.evaluate(item, WatchQuote(0.1, null, null), null, t0 + 1).alerts.isEmpty())
    }

    @Test
    fun liquidityDropCountsFromThePeak() {
        var item = WatchEvaluator.evaluate(watched(), WatchQuote(1.0, 100_000.0, null), null, t0 + 1).item
        item = WatchEvaluator.evaluate(item, WatchQuote(1.0, 150_000.0, null), null, t0 + 2).item
        assertEquals(150_000.0, item.refs.reserveUsd!!, 1e-9) // the high
        val notYet = WatchEvaluator.evaluate(item, WatchQuote(1.0, 110_000.0, null), null, t0 + 3)
        assertTrue(notYet.alerts.isEmpty()) // -26.7% from the peak
        val pulled = WatchEvaluator.evaluate(notYet.item, WatchQuote(1.0, 90_000.0, null), null, t0 + 4)
        val alert = pulled.alerts.single()
        assertEquals(WatchAlert.Kind.LIQUIDITY, alert.kind)
        assertEquals("TST liquidity down 40.0%", alert.title)
        assertTrue(alert.text.contains("\$90k, down from \$150k"))
        assertEquals(90_000.0, pulled.item.refs.reserveUsd!!, 1e-9)
    }

    @Test
    fun riskAlertWhenAFreezeAuthorityAppears() {
        val item = watched()
        val worse = deepToken(freeze = TriState.YES) // BAD 30 points: Caution
        val r = WatchEvaluator.evaluate(item, null, full(worse), t0 + 3_600_000)
        val alert = r.alerts.single()
        assertEquals(WatchAlert.Kind.RISK, alert.kind)
        assertEquals("TST is now Caution", alert.title)
        assertTrue(alert.text.contains("New: Freeze authority on."))
        assertEquals(RiskEngine.Verdict.CAUTION, r.item.refs.verdict)
        assertEquals(t0 + 3_600_000, r.item.lastFullCheckMs)
        // Same state on the next check: no repeat.
        assertTrue(WatchEvaluator.evaluate(r.item, null, full(worse), t0 + 7_200_000).alerts.isEmpty())
    }

    @Test
    fun aCheckTurningRedAlertsEvenWithoutAWorseVerdict() {
        // Start from a token that is already High risk (honeypot), then the top-10 share jumps to 80%.
        val start = deepToken(top10 = 20.0).copy(honeypot = TriState.YES)
        val item = watched(start)
        assertEquals(RiskEngine.Verdict.HIGH_RISK, item.refs.verdict)
        val r = WatchEvaluator.evaluate(item, null, full(start.copy(top10SharePct = 80.0)), t0 + 1)
        assertEquals("TST: Top 10 hold 80%", r.alerts.single().title)
    }

    @Test
    fun notEnoughDataNeverCountsAsWorse() {
        val item = watched()
        val unknown = token(pools = emptyList(), infoAvailable = false, marketAvailable = false)
        val r = WatchEvaluator.evaluate(item, null, full(unknown), t0 + 1)
        assertTrue(r.alerts.isEmpty())
        assertEquals(RiskEngine.Verdict.LOWER_RISK, r.item.refs.verdict) // kept
    }

    @Test
    fun sellPressureAlertsOnTheTurnOnly() {
        val item = watched()
        val dumping = deepToken(tx = TxCounts(buys = 40, sells = 120))
        val r = WatchEvaluator.evaluate(item, null, full(dumping), t0 + 1)
        val alert = r.alerts.single { it.kind == WatchAlert.Kind.SELL_PRESSURE }
        assertEquals("TST: sellers outnumber buyers", alert.title)
        assertTrue(alert.text.startsWith("120 sells and 40 buys"))
        assertEquals(true, r.item.refs.sellPressure)
        assertTrue(WatchEvaluator.evaluate(r.item, null, full(dumping), t0 + 2).alerts.none { it.kind == WatchAlert.Kind.SELL_PRESSURE })
    }

    @Test
    fun sellPressureNeedsEnoughTrades() {
        assertEquals(false, WatchEvaluator.sellPressure(deepToken(tx = TxCounts(buys = 3, sells = 12))))
        assertEquals(true, WatchEvaluator.sellPressure(deepToken(tx = TxCounts(buys = 10, sells = 20))))
        assertNull(WatchEvaluator.sellPressure(token(pools = listOf(pool("P", MINT, sol, 1.0)))))
    }

    @Test
    fun noDataKeepsTheOldCheckTime() {
        val item = watched()
        val r = WatchEvaluator.evaluate(item, null, null, t0 + 1)
        assertTrue(r.alerts.isEmpty())
        assertEquals(0L, r.item.lastCheckMs)
    }

    @Test
    fun recordedTokensStartCleanly() {
        val qbtc = Fixtures.snapshot(Fixtures.QBTC)
        val item = WatchEvaluator.start(qbtc, RiskEngine.assess(qbtc, Fixtures.RECORDED_AT), WatchRules(), t0)
        assertEquals("QBTC", item.symbol)
        assertEquals(RiskEngine.Verdict.CAUTION, item.refs.verdict)
        assertFalse(item.refs.sellPressure!!)
        // The same data a check later: nothing to say.
        val r = WatchEvaluator.evaluate(item, null, qbtc to RiskEngine.assess(qbtc, Fixtures.RECORDED_AT), t0 + 1)
        assertTrue(r.alerts.isEmpty())
    }

    @Test
    fun jupiterLinkSellsTheTokenForUsdcAndParsesBack() {
        val bonk = "DezXAZ8z7PnrnRJjz3wXBoRgixCa6xjnB7YaB1pPB263"
        assertEquals("https://jup.ag/swap/$bonk-${KnownAssets.USDC}", Jupiter.sellUrl(bonk))
        assertEquals(bonk, TargetParser.parse(Jupiter.sellUrl(bonk))!!.address)
        assertEquals("https://jup.ag/swap/${KnownAssets.USDC}-${KnownAssets.WSOL}", Jupiter.sellUrl(KnownAssets.USDC))
    }
}
