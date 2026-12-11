package app.tailguard.domain

import app.tailguard.Fixtures
import app.tailguard.data.ApiPaths
import app.tailguard.data.CachingFetcher
import app.tailguard.data.ChartRepository
import app.tailguard.data.Fetched
import app.tailguard.data.Mappers
import app.tailguard.data.OhlcvResponse
import app.tailguard.data.TailguardJson
import app.tailguard.data.jsonFetcher
import app.tailguard.domain.ExitEstimatorTest.Companion.MINT
import app.tailguard.domain.ExitEstimatorTest.Companion.OTHER
import app.tailguard.domain.ExitEstimatorTest.Companion.pool
import app.tailguard.domain.ExitEstimatorTest.Companion.token
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The price chart's data: SKR's hourly OHLCV from its deepest pool (SKR / USDC on Orca), recorded
 * 2026-12-11 00:31 UTC through the Tailguard backend (`skr-ohlcv-hour.json`, 168 candles, newest first).
 */
class PriceSeriesTest {

    private val skrPool = pool("VY1ZQXjqBwvuWgVfTfhqanJe96GGoQrX7xZZDrWPGiT", Fixtures.SKR, KnownAssets.USDC, 462_993.81, dex = "orca")
    private fun skrCandles() = Mappers.candles(TailguardJson.decodeFromString(OhlcvResponse.serializer(), Fixtures.text("skr-ohlcv-hour")))

    @Test
    fun ohlcvRowsBecomeCandles() {
        val candles = skrCandles()
        assertEquals(168, candles.size)
        // The API lists the newest candle first.
        val newest = candles.first()
        assertEquals(1_796_947_200L, newest.timeSec)
        assertEquals(0.00819537245963979, newest.open, 1e-15)
        assertEquals(0.008142882928460516, newest.close, 1e-15)
        assertEquals(556.9264499519065, newest.volumeUsd, 1e-9)
    }

    @Test
    fun seriesRunsFromTheFirstOpenToTheLastClose() {
        val s = PriceSeries.of(ChartRange.WEEK, skrCandles(), skrPool)!!
        assertEquals(168, s.candles.size)
        assertEquals(169, s.points.size)
        assertTrue("oldest first", s.candles.zipWithNext().all { (a, b) -> a.timeSec < b.timeSec })
        assertEquals(1_796_346_000L, s.startSec)
        assertEquals(0.008787872220074752, s.startPrice, 1e-15)
        // The last close sits at the end of its hour.
        assertEquals(1_796_947_200L + 3_600, s.endSec)
        assertEquals(0.008142882928460516, s.endPrice, 1e-15)
        assertEquals(-7.3395, s.changePct, 1e-3)
        assertEquals(0.007333843471839859, s.minPrice, 1e-15)
        assertEquals(0.008999888457008446, s.maxPrice, 1e-15)
        assertEquals(350_906.85, s.volumeUsd, 0.01)
        assertEquals("VY1ZQXjqBwvuWgVfTfhqanJe96GGoQrX7xZZDrWPGiT pool", s.poolName)
        assertEquals("orca", s.dexId)
    }

    @Test
    fun summaryReadsWellForScreenReaders() {
        val s = PriceSeries.of(ChartRange.WEEK, skrCandles(), skrPool)!!
        assertEquals(
            "Price over 7 days, hourly candles: from \$0.008788 to \$0.008143, down 7.3%. Range \$0.007334 to \$0.009000.",
            s.summary(),
        )
    }

    @Test
    fun nearestPointFollowsTheFinger() {
        val s = PriceSeries.of(ChartRange.WEEK, skrCandles(), skrPool)!!
        assertEquals(s.points.first(), s.nearest(0))
        assertEquals(s.points.last(), s.nearest(Long.MAX_VALUE / 2))
        val middle = s.points[80]
        assertEquals(middle, s.nearest(middle.first + 100))
    }

    @Test
    fun badOrTooFewCandlesGiveNoSeries() {
        val good = Candle(100, 1.0, 1.2, 0.9, 1.1, 10.0)
        assertNull(PriceSeries.of(ChartRange.DAY, emptyList(), skrPool))
        assertNull(PriceSeries.of(ChartRange.DAY, listOf(good), skrPool))
        // A duplicate time and a zero price are dropped, leaving one candle.
        assertNull(PriceSeries.of(ChartRange.DAY, listOf(good, good.copy(close = 2.0), Candle(200, 0.0, 1.0, 0.0, 1.0, 1.0)), skrPool))
        val two = PriceSeries.of(ChartRange.DAY, listOf(Candle(1_000, 2.0, 2.0, 2.0, 2.0, 0.0), good), skrPool)!!
        assertEquals(listOf(100L, 1_000L), two.candles.map { it.timeSec })
        assertEquals(100L + 900, two.points[1].first)
    }

    @Test
    fun malformedRowsAreSkipped() {
        val json = """{"data":{"attributes":{"ohlcv_list":[[1,"2",3,1,2.5,7],[2,null,1,1,1,1],[3,1,1],[4,1,1,1,1]]}}}"""
        val candles = Mappers.candles(TailguardJson.decodeFromString(OhlcvResponse.serializer(), json))
        assertEquals(listOf(1L, 4L), candles.map { it.timeSec })
        assertEquals(2.0, candles[0].open, 0.0)
        assertEquals(0.0, candles[1].volumeUsd, 0.0) // no volume column
    }

    @Test
    fun chartUsesTheDeepestSolOrStablecoinPool() {
        val skr = Fixtures.snapshot(Fixtures.SKR)
        val picked = ChartPool.pick(skr)!!
        val usable = ExitEstimator.usablePools(skr)
        assertTrue(picked in usable)
        assertEquals(usable.maxOf { it.reserveUsd!! }, picked.reserveUsd!!, 0.0)
        assertTrue(KnownAssets.isQuoteAsset(picked.counterpartOf(Fixtures.SKR)))
    }

    @Test
    fun withoutAQuotePoolTheDeepestPoolIsCharted() {
        val small = pool("P1", MINT, OTHER, 5_000.0)
        val big = pool("P2", OTHER, MINT, 9_000.0)
        assertEquals("P2", ChartPool.pick(token(pools = listOf(small, big)))!!.address)
        assertNull(ChartPool.pick(token(pools = emptyList())))
        assertNull(ChartPool.pick(token(pools = listOf(pool("P3", MINT, OTHER, 0.0)))))
    }

    @Test
    fun ohlcvRequestUsesOnlyParametersTheBackendAllows() {
        assertEquals(
            "/api/cg/onchain/networks/solana/pools/POOL/ohlcv/minute?aggregate=15&limit=96&currency=usd&token=$MINT",
            ApiPaths.poolOhlcv("POOL", ChartRange.DAY, MINT),
        )
        assertEquals(
            "/api/cg/onchain/networks/solana/pools/POOL/ohlcv/hour?aggregate=4&limit=180&currency=usd&token=$MINT",
            ApiPaths.poolOhlcv("POOL", ChartRange.MONTH, MINT),
        )
        // Same freshness as the backend's CDN cache for OHLCV (60 s).
        assertEquals(60L, CachingFetcher.ttlSeconds(ApiPaths.poolOhlcv("POOL", ChartRange.WEEK, MINT)))
    }

    @Test
    fun repositoryLoadsTheChartForTheTokensSide() = runTest {
        val requested = mutableListOf<String>()
        val repo = ChartRepository(jsonFetcher { path ->
            requested += path
            Fetched(Fixtures.text("skr-ohlcv-hour"), 1_000L, Fetched.Source.STALE)
        })
        val load = repo.load(Fixtures.snapshot(Fixtures.SKR), ChartRange.WEEK)!!
        assertNotNull(load.series)
        assertTrue(load.stale)
        assertEquals(1, requested.size)
        assertTrue(requested.single().endsWith("&token=${Fixtures.SKR}"))
        assertTrue(requested.single().contains("/pools/${load.pool.address}/ohlcv/hour?"))
        assertNull(repo.load(token(pools = emptyList()), ChartRange.WEEK))
    }
}
