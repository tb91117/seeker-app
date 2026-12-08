package app.tailguard.domain

import app.tailguard.Fixtures
import app.tailguard.data.Fetched
import app.tailguard.data.TailguardJson
import app.tailguard.data.WalletBalanceResponse
import app.tailguard.data.WalletMappers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The X-ray math on the recorded sample wallet (public address, 2026-12-08 23:05 UTC, 50 largest of 1,114 holdings). */
class WalletXrayTest {

    private val balances: WalletBalances = WalletMappers.balances(
        SampleWallet.ADDRESS,
        TailguardJson.decodeFromString(WalletBalanceResponse.serializer(), Fixtures.text("sample-wallet-balances")),
        Fetched("", 7L, Fetched.Source.NETWORK),
    )

    private fun holding(symbol: String) = balances.holdings.first { it.symbol == symbol }

    @Test
    fun theSampleWalletMapsWithNativeSolAsWrappedSol() {
        assertEquals(50, balances.holdings.size)
        assertEquals(1114, balances.totalHoldings)
        assertEquals(180_262.61, balances.totalValueUsd!!, 0.01)
        val sol = balances.holdings.first()
        assertTrue(sol.native)
        assertEquals(KnownAssets.WSOL, sol.mint)
        assertEquals("SOL", sol.symbol)
        assertEquals(7L, balances.fetchedAtMs)
    }

    @Test
    fun deepAssetsCountAtScreenValue() {
        val sol = balances.holdings.first()
        val usdc = balances.holdings.first { it.mint == KnownAssets.USDC }
        assertTrue(WalletXray.isDeepAsset(sol))
        assertTrue(WalletXray.isDeepAsset(usdc))
        assertEquals(sol.valueUsd!!, WalletXray.quickExit(sol)!!.receiveUsd, 1e-9)
        assertEquals(WalletXray.ExitMethod.DEEP_ASSET, WalletXray.quickExit(usdc)!!.method)
    }

    @Test
    fun theQuickEstimateUsesTheTotalReserveAsDepth() {
        // "ADA" (a pump.fun token): $25,787 on screen, $27,945 in all its pools.
        val ada = holding("ADA")
        val exit = WalletXray.quickExit(ada)!!
        val v = ada.valueUsd!!
        val l = ada.totalReserveUsd!!
        assertEquals(v * l / (l + v), exit.receiveUsd, 1e-6)
        assertEquals(48.0, exit.impactPct, 0.1)
        assertEquals(WalletXray.ExitMethod.QUICK, exit.method)
        assertEquals(ExitEstimator.Confidence.LOW, exit.confidence)
    }

    @Test
    fun noPriceOrNoReserveMeansUnknownNotZero() {
        val ada = holding("ADA")
        assertNull(WalletXray.quickExit(ada.copy(totalReserveUsd = null)))
        assertNull(WalletXray.quickExit(ada.copy(totalReserveUsd = 0.0)))
        assertNull(WalletXray.quickExit(ada.copy(valueUsd = null)))
    }

    @Test
    fun theEightLargestNonDeepHoldingsGetTheFullCheck() {
        val toCheck = WalletXray.toCheck(balances)
        assertEquals(WalletXray.CHECKED_HOLDINGS, toCheck.size)
        assertFalse(toCheck.any { WalletXray.isDeepAsset(it) })
        assertEquals("skDGuSDyKYGbYTWnMCNcPeDd4vHUxAsMNVVxxUfpump", toCheck.first().mint)
        assertEquals(toCheck.sortedByDescending { it.valueUsd }, toCheck)
    }

    @Test
    fun aCheckedHoldingUsesItsPoolsAndItsVerdictCounts() {
        // Use the recorded QBTC scan (a 15 h old pump.fun memecoin, Caution) as the check of a $10k holding.
        val snapshot = Fixtures.snapshot(Fixtures.QBTC)
        val h = holding("ADA").copy(mint = Fixtures.QBTC, valueUsd = 10_000.0)
        val check = WalletXray.check(h, snapshot, Fixtures.RECORDED_AT)
        assertEquals(RiskEngine.Verdict.CAUTION, check.verdict)
        assertNotNull(check.exit)
        val exit = check.exit!!
        assertEquals(WalletXray.ExitMethod.POOLS, exit.method)
        val expected = ExitEstimator.estimate(snapshot, 10_000.0) as ExitEstimator.Estimate
        assertEquals(expected.receiveUsd, exit.receiveUsd, 1e-6)
        assertFalse(check.noDeepPool)

        val withQbtc = balances.copy(holdings = balances.holdings.take(3) + h)
        val rows = WalletXray.rows(withQbtc, mapOf(Fixtures.QBTC to check))
        val summary = WalletXray.summarize(withQbtc, rows)
        assertEquals(1, summary.checkedCount)
        assertEquals(1, summary.riskyCount)
        assertEquals(4, summary.listedCount)
        assertEquals(0, summary.unknownCount)
        val screen = withQbtc.holdings.sumOf { it.valueUsd!! }
        assertEquals(screen, summary.estimatedScreenUsd, 1e-6)
        assertEquals(rows.sumOf { it.exit!!.receiveUsd }, summary.estimatedExitUsd, 1e-6)
        assertTrue(summary.haircutPct!! > 0)
    }

    @Test
    fun aCheckWithoutADeepPoolHasNoExitAndCountsAsRisky() {
        val snapshot = Fixtures.snapshot(Fixtures.QBTC).let { s -> s.copy(pools = s.pools.map { it.copy(quoteTokenAddress = "Other1111111111111111111111111111111111111", baseTokenAddress = s.address) }) }
        val h = holding("ADA").copy(mint = Fixtures.QBTC)
        val check = WalletXray.check(h, snapshot, Fixtures.RECORDED_AT)
        assertTrue(check.noDeepPool)
        assertNull(check.exit)
        val one = balances.copy(holdings = listOf(h))
        val summary = WalletXray.summarize(one, WalletXray.rows(one, mapOf(h.mint to check)))
        assertEquals(1, summary.riskyCount)
        assertEquals(1, summary.unknownCount)
        assertEquals(0.0, summary.estimatedScreenUsd, 0.0)
        assertNull(summary.haircutPct)
    }

    @Test
    fun theWholeSampleWalletSummary() {
        val rows = WalletXray.rows(balances, emptyMap())
        val s = WalletXray.summarize(balances, rows)
        assertEquals(50, s.listedCount)
        assertEquals(0, s.checkedCount)
        // 1,064 holdings worth ~$6.9k are beyond the first page.
        assertEquals(180_262.61 - 173_391.91, s.notListedValueUsd!!, 0.05)
        // Quick estimates only (no checks yet): $173,392 on screen -> about $152,592, -12.0%, although 59% is SOL.
        assertEquals(173_391.91, s.estimatedScreenUsd, 0.01)
        assertEquals(152_592.12, s.estimatedExitUsd, 0.01)
        assertEquals(12.0, s.haircutPct!!, 0.01)
    }
}
