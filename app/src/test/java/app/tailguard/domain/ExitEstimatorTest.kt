package app.tailguard.domain

import app.tailguard.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExitEstimatorTest {

    private fun estimate(token: TokenSnapshot, usd: Double) = ExitEstimator.estimate(token, usd) as ExitEstimator.Estimate

    @Test
    fun skrUsesOnlyPoolsAgainstSolOrStablecoins() {
        val skr = Fixtures.snapshot(Fixtures.SKR)
        val usable = ExitEstimator.usablePools(skr)
        // 20 pools, 11 of them against SOL/USDC; e.g. the SKR / RKS pool is left out.
        assertEquals(11, usable.size)
        assertTrue(usable.none { it.name == "SKR / RKS" })
        assertEquals(437_733.25, ExitEstimator.depthUsd(skr), 0.01)
    }

    @Test
    fun skrExitEstimatesMatchTheConstantProductFormula() {
        val skr = Fixtures.snapshot(Fixtures.SKR)
        val e1k = estimate(skr, 1_000.0)
        assertEquals(997.7207, e1k.receiveUsd, 1e-3)
        assertEquals(0.2279, e1k.impactPct, 1e-3)
        assertEquals(11, e1k.poolsUsed)
        val e10k = estimate(skr, 10_000.0)
        assertEquals(9_776.65, e10k.receiveUsd, 0.01)
        assertEquals(2.2335, e10k.impactPct, 1e-3)
        assertTrue(e10k.notes.any { it.contains("fees", ignoreCase = true) })
    }

    @Test
    fun thinMemecoinLosesALotOnLargerSales() {
        val qbtc = Fixtures.snapshot(Fixtures.QBTC)
        assertEquals(13_217.66, ExitEstimator.depthUsd(qbtc), 0.01)
        assertEquals(929.66, estimate(qbtc, 1_000.0).receiveUsd, 0.01)
        assertEquals(43.07, estimate(qbtc, 10_000.0).impactPct, 0.01)
        assertEquals(ExitEstimator.Confidence.MEDIUM, estimate(qbtc, 1_000.0).confidence)
    }

    @Test
    fun bondingCurveTokenIsLowConfidence() {
        val nexus = Fixtures.snapshot(Fixtures.NEXUS)
        val e = estimate(nexus, 100.0)
        assertEquals(87.78, e.receiveUsd, 0.01)
        assertEquals(12.22, e.impactPct, 0.01)
        assertEquals(ExitEstimator.Confidence.LOW, e.confidence)
        assertTrue(e.notes.any { it.contains("launchpad") })
    }

    @Test
    fun deepQuoteAssetsAreNotModelled() {
        assertEquals(ExitEstimator.DeepAsset, ExitEstimator.estimate(Fixtures.snapshot(Fixtures.USDC), 10_000.0))
        assertEquals(null, ExitEstimator.maxSellWithin(Fixtures.snapshot(Fixtures.USDC), 5.0))
    }

    @Test
    fun noPoolAgainstARealAssetMeansNoEstimate() {
        val token = token(pools = listOf(pool("P1", base = MINT, quote = OTHER, reserve = 50_000.0)))
        assertEquals(ExitEstimator.NoLiquidity(poolsSeen = 1), ExitEstimator.estimate(token, 100.0))
    }

    @Test
    fun poolsWorthMoreThanTheWholeTokenAreIgnoredAsBadData() {
        val token = token(
            fdv = 100_000.0,
            pools = listOf(
                pool("P1", base = MINT, quote = KnownAssets.WSOL, reserve = 20_000.0),
                pool("P2", base = KnownAssets.USDC, quote = MINT, reserve = 5_000_000_000.0),
            ),
        )
        assertEquals(listOf("P1"), ExitEstimator.usablePools(token).map { it.address })
        assertEquals(10_000.0, ExitEstimator.depthUsd(token), 1e-9)
    }

    @Test
    fun quoteSideTokenIsHandledToo() {
        val token = token(pools = listOf(pool("P1", base = KnownAssets.USDC, quote = MINT, reserve = 2_000.0)))
        val e = estimate(token, 1_000.0)
        assertEquals(500.0, e.receiveUsd, 1e-9) // L = 1000: 1000·1000/2000
        assertEquals(50.0, e.impactPct, 1e-9)
    }

    @Test
    fun impactGrowsWithSizeAndZeroSellsNothing() {
        val skr = Fixtures.snapshot(Fixtures.SKR)
        val impacts = listOf(10.0, 100.0, 1_000.0, 10_000.0, 100_000.0).map { estimate(skr, it).impactPct }
        assertEquals(impacts.sorted(), impacts)
        val zero = estimate(skr, 0.0)
        assertEquals(0.0, zero.receiveUsd, 0.0)
        assertEquals(0.0, zero.impactPct, 0.0)
    }

    @Test
    fun maxSellWithinInvertsTheImpactFormula() {
        val qbtc = Fixtures.snapshot(Fixtures.QBTC)
        val max = ExitEstimator.maxSellWithin(qbtc, 5.0)!!
        assertEquals(13_217.66 * 5 / 95, max, 0.01)
        assertEquals(5.0, estimate(qbtc, max).impactPct, 1e-9)
    }

    @Test(expected = IllegalArgumentException::class)
    fun negativeAmountsAreRejected() {
        ExitEstimator.estimate(Fixtures.snapshot(Fixtures.SKR), -1.0)
    }

    companion object {
        const val MINT = "HDT72fRhm1hxAS64uk1UAXrNyzpwPf3bNr7VQgT2pump"
        const val OTHER = "6XEE4YaxNArfMdh9KMqen9UgpwuMSCydY2mB5o31pump"

        fun pool(address: String, base: String, quote: String, reserve: Double, dex: String = "raydium", createdAt: Long? = null, tx: TxCounts? = null) =
            PoolSnapshot(address, "$address pool", dex, base, quote, reserve, createdAt, null, tx, null, null)

        fun token(
            address: String = MINT,
            fdv: Double? = null,
            pools: List<PoolSnapshot> = emptyList(),
            mint: TriState = TriState.NO,
            freeze: TriState = TriState.NO,
            honeypot: TriState = TriState.NO,
            gtScore: Double? = 75.0,
            gtVerified: Boolean? = false,
            coinId: String? = null,
            top10: Double? = 20.0,
            holders: List<HolderSnapshot>? = null,
            dev: Double? = 0.0,
            launchpad: LaunchpadState? = null,
            infoAvailable: Boolean = true,
            marketAvailable: Boolean = true,
        ) = TokenSnapshot(
            address = address, name = "Test", symbol = "TST", decimals = 6, imageUrl = null, coingeckoCoinId = coinId,
            priceUsd = 1.0, fdvUsd = fdv, marketCapUsd = null, volume24hUsd = null, totalReserveUsd = null,
            gtScore = gtScore, gtVerified = gtVerified, holdersCount = 1_000, top10SharePct = top10,
            mintAuthority = mint, freezeAuthority = freeze, honeypot = honeypot, developerHoldingPct = dev,
            launchpad = launchpad, pools = pools, topHolders = holders, infoAvailable = infoAvailable, marketAvailable = marketAvailable,
        )
    }
}
