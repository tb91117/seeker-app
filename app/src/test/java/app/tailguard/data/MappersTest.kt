package app.tailguard.data

import app.tailguard.Fixtures
import app.tailguard.domain.TriState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MappersTest {

    @Test
    fun skrInfoAndMarketDataAreMapped() {
        val s = Fixtures.snapshot(Fixtures.SKR)
        assertEquals("SKR", s.symbol)
        assertEquals("Seeker", s.name)
        assertEquals(6, s.decimals)
        assertEquals("seeker", s.coingeckoCoinId)
        assertEquals(TriState.YES, s.mintAuthority)
        assertEquals(TriState.NO, s.freezeAuthority)
        assertEquals(TriState.UNKNOWN, s.honeypot)
        assertEquals(70.4935, s.gtScore!!, 1e-3)
        assertEquals(true, s.gtVerified)
        assertEquals(46_229L, s.holdersCount)
        assertEquals(61.5549, s.top10SharePct!!, 1e-6)
        assertEquals(0.0, s.developerHoldingPct!!, 0.0)
        assertEquals(0.00819612945, s.priceUsd!!, 1e-12)
        assertEquals(88_290_987.06, s.fdvUsd!!, 0.01)
        assertTrue(s.infoAvailable)
        assertTrue(s.marketAvailable)
        assertNull("SKR is not on a launchpad", s.launchpad)
    }

    @Test
    fun poolsAreMergedFromThePoolsListAndTheTokensTopPools() {
        val s = Fixtures.snapshot(Fixtures.SKR)
        assertEquals(20, s.pools.size)
        assertEquals(s.pools.size, s.pools.map { it.address }.toSet().size)
        val top = s.pools.first { it.address == "VY1ZQXjqBwvuWgVfTfhqanJe96GGoQrX7xZZDrWPGiT" }
        assertEquals("SKR / USDC", top.name)
        assertEquals("orca", top.dexId)
        assertEquals(Fixtures.SKR, top.baseTokenAddress)
        assertEquals("EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v", top.quoteTokenAddress)
        assertEquals(463_677.7575, top.reserveUsd!!, 1e-4)
        assertEquals(993, top.tx24h!!.buys)
        assertEquals(942, top.tx24h!!.sells)
        assertEquals(4, top.suspiciousReports)
        assertEquals(java.time.Instant.parse("2026-01-20T19:21:08Z").epochSecond, top.createdAtEpochSec)
    }

    @Test
    fun topHoldersKeepTheirLabels() {
        val holders = Fixtures.snapshot(Fixtures.QBTC).topHolders!!
        assertEquals(10, holders.size)
        assertEquals("LP", holders.first().label)
        assertEquals(Fixtures.QBTC_POOL, holders.first().address)
        assertEquals(8.4841, holders.first().percentage!!, 1e-6)
        assertNull(holders[1].label)
    }

    @Test
    fun aBrandNewTokenHasMissingFieldsAsNullNotZero() {
        val s = Fixtures.snapshot(Fixtures.NEXUS)
        assertNull(s.holdersCount)
        assertNull(s.top10SharePct)
        assertNull(s.totalReserveUsd)
        assertNull(s.volume24hUsd)
        assertNull(s.marketCapUsd)
        assertNull(s.coingeckoCoinId)
        assertEquals(emptyList<Any>(), s.topHolders)
        val launchpad = assertNotNullAndGet(s.launchpad)
        assertEquals(false, launchpad.completed)
        assertEquals(2.41, launchpad.graduationPercentage!!, 1e-9)
    }

    @Test
    fun usdcReportsBothAuthorities() {
        val s = Fixtures.snapshot(Fixtures.USDC)
        assertEquals(TriState.YES, s.mintAuthority)
        assertEquals(TriState.YES, s.freezeAuthority)
        assertNull(s.developerHoldingPct)
        assertEquals("usd-coin", s.coingeckoCoinId)
    }

    @Test
    fun withoutATokenPriceTheDeepestPoolPricesTheToken() {
        // GeckoTerminal leaves `price_usd` null on the token call for some thin tokens (seen on Dec 8 for a
        // pump.fun token in the sample wallet); the pools still carry the token's price.
        val pools = TailguardJson.decodeFromString(PoolListResponse.serializer(), Fixtures.text("qbtc-pools"))
        val s = Mappers.snapshot(Fixtures.QBTC, info = null, token = null, pools = pools, holders = null)
        val deepest = pools.data.maxBy { it.attributes.reserveInUsd.double() ?: 0.0 }
        val expected = if (relationshipAddress(deepest.relationships?.baseToken?.data?.id) == Fixtures.QBTC) {
            deepest.attributes.baseTokenPriceUsd.double()
        } else {
            deepest.attributes.quoteTokenPriceUsd.double()
        }
        assertNotNull(expected)
        assertEquals(expected!!, s.priceUsd!!, 0.0)
        // The token call's own price still wins when it has one.
        val token = TailguardJson.decodeFromString(TokenResponse.serializer(), Fixtures.text("qbtc-token"))
        val withToken = Mappers.snapshot(Fixtures.QBTC, info = null, token = token, pools = pools, holders = null)
        assertEquals(token.data!!.attributes.priceUsd.double(), withToken.priceUsd)
    }

    @Test
    fun missingCallsGiveUnknownsInsteadOfFailing() {
        val s = Mappers.snapshot(Fixtures.SKR, info = null, token = null, pools = null, holders = null)
        assertFalse(s.infoAvailable)
        assertFalse(s.marketAvailable)
        assertEquals(TriState.UNKNOWN, s.mintAuthority)
        assertEquals(TriState.UNKNOWN, s.freezeAuthority)
        assertEquals(TriState.UNKNOWN, s.honeypot)
        assertNull(s.topHolders)
        assertTrue(s.pools.isEmpty())
    }

    @Test
    fun numbersArriveAsStringsNumbersOrNull() {
        val json = """{"data":[{"id":"solana_X","type":"pool","attributes":{"address":"$POOL","name":"A / SOL",
            "reserve_in_usd":1234.5,"pool_created_at":"not a date","transactions":{"h24":{"buys":"7","sells":null}},
            "volume_usd":{"h24":null},"community_sus_report":"2"},"relationships":{}}]}"""
        val pool = Mappers.pool(TailguardJson.decodeFromString(PoolListResponse.serializer(), json).data.single())!!
        assertEquals(1234.5, pool.reserveUsd!!, 0.0)
        assertNull(pool.createdAtEpochSec)
        assertEquals(7, pool.tx24h!!.buys)
        assertEquals(0, pool.tx24h!!.sells)
        assertNull(pool.volume24hUsd)
        assertEquals(2, pool.suspiciousReports)
        assertNull(pool.baseTokenAddress)
    }

    @Test
    fun relationshipIdsBecomeAddresses() {
        assertEquals("So11111111111111111111111111111111111111112", relationshipAddress("solana_So11111111111111111111111111111111111111112"))
        assertEquals("abc", relationshipAddress("abc"))
        assertNull(relationshipAddress(null))
    }

    private fun <T> assertNotNullAndGet(value: T?): T {
        assertNotNull(value)
        return value!!
    }

    private companion object {
        const val POOL = "8XCYgR5xjribxgmvmLeGD6xtKXwLHfVE9A9bYcJSQUHa"
    }
}
