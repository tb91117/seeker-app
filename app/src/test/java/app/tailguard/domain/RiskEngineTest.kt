package app.tailguard.domain

import app.tailguard.Fixtures
import app.tailguard.domain.ExitEstimatorTest.Companion.MINT
import app.tailguard.domain.ExitEstimatorTest.Companion.OTHER
import app.tailguard.domain.ExitEstimatorTest.Companion.pool
import app.tailguard.domain.ExitEstimatorTest.Companion.token
import app.tailguard.domain.RiskEngine.Level
import app.tailguard.domain.RiskEngine.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RiskEngineTest {

    private val now = Fixtures.RECORDED_AT
    private fun assess(mint: String) = RiskEngine.assess(Fixtures.snapshot(mint), now)
    private fun RiskEngine.Report.signal(id: String) = signals.single { it.id == id }

    // --- Recorded tokens ---------------------------------------------------------------------------------

    @Test
    fun skrIsLowerRiskWithConcentrationNoted() {
        val r = assess(Fixtures.SKR)
        assertEquals(Verdict.LOWER_RISK, r.verdict)
        assertEquals(12, r.score) // mint authority on but established (5) + top-10 hold 62% (7)
        assertEquals(Level.INFO, r.signal("mint").level)
        assertEquals(Level.GOOD, r.signal("freeze").level)
        assertEquals(Level.WARN, r.signal("holders").level)
        assertEquals("Top 10 hold 62%", r.signal("holders").title)
        assertEquals(Level.UNKNOWN, r.signal("honeypot").level)
        assertEquals(Level.GOOD, r.signal("liquidity").level)
        assertEquals(Level.GOOD, r.signal("pool_age").level)
        assertEquals(Level.INFO, r.signal("community").level) // 11 unverified reports, no points
        assertEquals(1, r.unknownCount)
        assertEquals("Lower risk overall; note top 10 hold 62%.", r.headline)
    }

    @Test
    fun youngMemecoinGetsCaution() {
        val r = assess(Fixtures.QBTC)
        assertEquals(Verdict.CAUTION, r.verdict)
        assertEquals(27, r.score) // GT score 36 (7) + 15 hours old (10) + $26k liquidity (10)
        assertEquals("Trading for only 15 hours", r.signal("pool_age").title)
        assertEquals(Level.WARN, r.signal("liquidity").level)
        assertEquals("Low liquidity ($26.4k)", r.signal("liquidity").title)
        // The LP account is left out: the top 10 other holders have 19.4%.
        assertEquals(Level.GOOD, r.signal("holders").level)
        assertTrue(r.signal("holders").detail.contains("outside liquidity pools"))
        assertEquals(Level.GOOD, r.signal("buys_sells").level)
        assertEquals("Caution: trading for only 15 hours and low liquidity (\$26.4k).", r.headline)
    }

    @Test
    fun minutesOldBondingCurveTokenIsHighRisk() {
        val r = assess(Fixtures.NEXUS)
        assertEquals(Verdict.HIGH_RISK, r.verdict)
        assertEquals(52, r.score)
        assertEquals("Very low liquidity ($1,436)", r.signal("liquidity").title)
        assertEquals("Trading for only 2 minutes", r.signal("pool_age").title)
        assertEquals(Level.WARN, r.signal("launchpad").level)
        assertTrue(r.signal("launchpad").detail.contains("2.4% to graduation"))
        assertEquals("Very little trading", r.signal("buys_sells").title)
        assertEquals(Level.UNKNOWN, r.signal("holders").level)
        assertEquals("High risk: very low liquidity (\$1,436) and trading for only 2 minutes.", r.headline)
        // Worst first in the list.
        assertEquals(Level.BAD, r.signals.first().level)
    }

    @Test
    fun usdcAuthoritiesAreInformationalForAnEstablishedIssuer() {
        val r = assess(Fixtures.USDC)
        assertEquals(Verdict.LOWER_RISK, r.verdict)
        assertEquals(10, r.score)
        assertEquals(Level.INFO, r.signal("freeze").level)
        assertEquals(Level.INFO, r.signal("mint").level)
        assertEquals("Deep liquidity", r.signal("liquidity").title)
        assertEquals(Level.UNKNOWN, r.signal("developer").level)
    }

    // --- Rules ------------------------------------------------------------------------------------------

    private val healthyPools = listOf(pool("P1", base = MINT, quote = KnownAssets.WSOL, reserve = 500_000.0, createdAt = Fixtures.RECORDED_AT - 90 * 86_400L, tx = TxCounts(400, 380)))

    @Test
    fun aCleanTokenIsLowerRiskWithNoPoints() {
        val r = RiskEngine.assess(token(pools = healthyPools), now)
        assertEquals(Verdict.LOWER_RISK, r.verdict)
        assertEquals(0, r.score)
        assertEquals("Lower risk on the checks available. Still check what you are buying.", r.headline)
    }

    @Test
    fun headlinesKeepAcronyms() {
        val t = token(pools = healthyPools, gtScore = 59.0, top10 = 41.0)
        assertEquals("Lower risk overall; note middling GT Score (59/100) and top 10 hold 41%.", RiskEngine.assess(t, now).headline)
    }

    @Test
    fun honeypotIsCriticalOnItsOwn() {
        val r = RiskEngine.assess(token(pools = healthyPools, honeypot = TriState.YES), now)
        assertEquals(Verdict.HIGH_RISK, r.verdict)
        assertTrue(r.signal("honeypot").critical)
        assertTrue(r.headline.startsWith("High risk: flagged as a honeypot"))
    }

    @Test
    fun manyBuysAndNoSellsLooksLikeASellBlock() {
        val pools = listOf(pool("P1", base = MINT, quote = KnownAssets.USDC, reserve = 500_000.0, createdAt = now - 90 * 86_400L, tx = TxCounts(150, 0)))
        val r = RiskEngine.assess(token(pools = pools), now)
        assertEquals(Verdict.HIGH_RISK, r.verdict)
        assertEquals("No sells in 24h", r.signal("buys_sells").title)
    }

    @Test
    fun oneSidedFlowIsAWarning() {
        val pools = listOf(pool("P1", base = MINT, quote = KnownAssets.USDC, reserve = 500_000.0, createdAt = now - 90 * 86_400L, tx = TxCounts(100, 10)))
        assertEquals(Level.WARN, RiskEngine.assess(token(pools = pools), now).signal("buys_sells").level)
    }

    @Test
    fun freezeAuthorityOnAnUnknownTokenIsBad() {
        val r = RiskEngine.assess(token(pools = healthyPools, freeze = TriState.YES), now)
        assertEquals(Level.BAD, r.signal("freeze").level)
        assertEquals(RiskEngine.Weights.FREEZE, r.score)
        assertEquals(Verdict.CAUTION, r.verdict)
    }

    @Test
    fun freezePlusMintOnAnUnknownTokenIsHighRisk() {
        val r = RiskEngine.assess(token(pools = healthyPools, freeze = TriState.YES, mint = TriState.YES), now)
        assertEquals(45, r.score)
        assertEquals(Verdict.HIGH_RISK, r.verdict)
    }

    @Test
    fun establishedMeansVerifiedAndListed() {
        val verifiedOnly = RiskEngine.assess(token(pools = healthyPools, freeze = TriState.YES, gtVerified = true), now)
        assertEquals(Level.BAD, verifiedOnly.signal("freeze").level)
        val listed = RiskEngine.assess(token(pools = healthyPools, freeze = TriState.YES, gtVerified = true, coinId = "x"), now)
        assertEquals(Level.INFO, listed.signal("freeze").level)
    }

    @Test
    fun unknownsAreNeverReassuring() {
        val t = token(
            pools = emptyList(), mint = TriState.UNKNOWN, freeze = TriState.UNKNOWN, honeypot = TriState.UNKNOWN,
            gtScore = null, top10 = null, dev = null, infoAvailable = false, marketAvailable = false,
        )
        val r = RiskEngine.assess(t, now)
        assertEquals(Verdict.NOT_ENOUGH_DATA, r.verdict)
        assertEquals(8, r.unknownCount)
        assertTrue(r.headline.startsWith("Not enough data"))
    }

    @Test
    fun fourUnknownCoreChecksMeanNotEnoughData() {
        val t = token(pools = healthyPools, mint = TriState.UNKNOWN, freeze = TriState.UNKNOWN, honeypot = TriState.UNKNOWN, gtScore = null)
        assertEquals(Verdict.NOT_ENOUGH_DATA, RiskEngine.assess(t, now).verdict)
        val three = token(pools = healthyPools, mint = TriState.UNKNOWN, freeze = TriState.UNKNOWN, honeypot = TriState.UNKNOWN)
        assertEquals(Verdict.LOWER_RISK, RiskEngine.assess(three, now).verdict)
    }

    @Test
    fun aHighScoreBeatsUnknowns() {
        val t = token(
            pools = listOf(pool("P1", base = MINT, quote = KnownAssets.WSOL, reserve = 2_000.0, createdAt = now - 600)),
            mint = TriState.UNKNOWN, freeze = TriState.UNKNOWN, honeypot = TriState.UNKNOWN, gtScore = null,
            top10 = 90.0,
        )
        val r = RiskEngine.assess(t, now)
        assertEquals(Verdict.HIGH_RISK, r.verdict) // 15 (top 10) + 10 (age) + 20 (liquidity) = 45
        assertEquals(45, r.score)
    }

    @Test
    fun noPoolAgainstSolOrStablecoinIsBad() {
        val pools = listOf(pool("P1", base = MINT, quote = OTHER, reserve = 1_000_000.0, createdAt = now - 90 * 86_400L))
        val s = RiskEngine.assess(token(pools = pools), now).signal("liquidity")
        assertEquals(Level.BAD, s.level)
        assertEquals("No SOL, stablecoin or BTC pool", s.title)
    }

    @Test
    fun lpAccountsDontCountAsWhales() {
        val holders = listOf(
            HolderSnapshot(1, "LPaccount", "LP", 60.0, null),
            HolderSnapshot(2, "whale", null, 40.0, null),
            HolderSnapshot(3, "fish", null, 5.0, null),
        )
        val s = RiskEngine.assess(token(pools = healthyPools, holders = holders, top10 = 95.0), now).signal("holders")
        assertEquals("Top 10 hold 45%", s.title)
        assertEquals(Level.WARN, s.level)
    }

    @Test
    fun ageFormatting() {
        assertEquals("1 minute", RiskEngine.formatAge(30))
        assertEquals("2 minutes", RiskEngine.formatAge(177))
        assertEquals("1 hour", RiskEngine.formatAge(3_600))
        assertEquals("15 hours", RiskEngine.formatAge(55_000))
        assertEquals("1 day", RiskEngine.formatAge(86_400))
        assertEquals("10 months", RiskEngine.formatAge(320 * 86_400L))
        assertEquals("3 years", RiskEngine.formatAge(3 * 366 * 86_400L))
    }

    @Test
    fun scoresNeverDependOnTheOrderOfPools() {
        val a = RiskEngine.assess(Fixtures.snapshot(Fixtures.SKR), now)
        val s = Fixtures.snapshot(Fixtures.SKR)
        val b = RiskEngine.assess(s.copy(pools = s.pools.reversed()), now)
        assertEquals(a.score, b.score)
        assertEquals(a.verdict, b.verdict)
        assertFalse(a.signals.isEmpty())
    }
}
