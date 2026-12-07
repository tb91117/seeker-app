package app.tailguard.data

import app.tailguard.Fixtures
import app.tailguard.domain.RiskEngine
import app.tailguard.domain.TargetParser
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** The repository against a fake backend that serves the recorded fixtures by path. */
class TokenRepositoryTest {

    private val requested = mutableListOf<String>()
    private var holdersStatus: Int? = null
    private var offline = false

    private val backend = jsonFetcher { path ->
        synchronized(requested) { requested += path }
        if (offline) throw IOException("offline")
        val mint = Fixtures.NAMES.keys.firstOrNull { path.contains("/tokens/$it") }
        val name = mint?.let { Fixtures.NAMES.getValue(it) }
        val body = when {
            path.startsWith("/api/cg/onchain/networks/solana/pools/${Fixtures.QBTC_POOL}") ->
                // A pool lookup: QBTC / SOL (base = QBTC, quote = wSOL).
                """{"data":{"id":"solana_${Fixtures.QBTC_POOL}","type":"pool","attributes":{"address":"${Fixtures.QBTC_POOL}","name":"QBTC / SOL"},
                   "relationships":{"base_token":{"data":{"id":"solana_${Fixtures.QBTC}","type":"token"}},
                   "quote_token":{"data":{"id":"solana_So11111111111111111111111111111111111111112","type":"token"}}}}}"""
            path.startsWith("/api/cg/onchain/networks/solana/pools/$SOL_FIRST_POOL") ->
                // A "SOL / SKR" pool: SOL is the base side, so the token to scan is the quote side.
                """{"data":{"id":"solana_$SOL_FIRST_POOL","type":"pool","attributes":{"address":"$SOL_FIRST_POOL","name":"SOL / SKR"},
                   "relationships":{"base_token":{"data":{"id":"solana_So11111111111111111111111111111111111111112","type":"token"}},
                   "quote_token":{"data":{"id":"solana_${Fixtures.SKR}","type":"token"}}}}}"""
            name == null -> throw ApiException(404, "Not found")
            path.endsWith("/info") -> Fixtures.text("$name-info")
            path.contains("/top_holders") -> holdersStatus?.let { throw ApiException(it, "plan") } ?: Fixtures.text("$name-holders")
            path.contains("/pools?") -> Fixtures.text("$name-pools")
            path.contains("?include=top_pools") -> Fixtures.text("$name-token")
            else -> throw ApiException(404, "Not found")
        }
        Fetched(body, 42L, Fetched.Source.NETWORK)
    }

    private val repository = TokenRepository(backend)

    @Test
    fun loadsAllFourPartsThroughTheBackend() = runTest {
        val load = repository.load(TargetParser.Target(Fixtures.SKR, TargetParser.Kind.TOKEN, "test"))
        assertEquals("SKR", load.snapshot.symbol)
        assertEquals(20, load.snapshot.pools.size)
        assertEquals(10, load.snapshot.topHolders!!.size)
        assertTrue(load.missing.isEmpty())
        assertFalse(load.stale)
        assertEquals(42L, load.fetchedAtMs)
        assertEquals(
            setOf(
                "/api/cg/onchain/networks/solana/tokens/${Fixtures.SKR}/info",
                "/api/cg/onchain/networks/solana/tokens/${Fixtures.SKR}?include=top_pools",
                "/api/cg/onchain/networks/solana/tokens/${Fixtures.SKR}/pools?include_gt_community_data=true&page=1",
                "/api/cg/onchain/networks/solana/tokens/${Fixtures.SKR}/top_holders?holders=10",
            ),
            requested.toSet(),
        )
        assertTrue("paths never carry a key", requested.none { it.contains("key", ignoreCase = true) })
    }

    @Test
    fun aMissingPartIsReportedAndItsChecksStayUnknownOrFallBack() = runTest {
        holdersStatus = 401
        val load = repository.load(TargetParser.Target(Fixtures.SKR, TargetParser.Kind.TOKEN, "test"))
        assertNull(load.snapshot.topHolders)
        assertEquals(listOf("holders (HTTP 401)"), load.missing)
        // Without the holders list, the engine falls back to the token info's top-10 share.
        val report = RiskEngine.assess(load.snapshot, Fixtures.RECORDED_AT)
        assertTrue(report.signals.single { it.id == "holders" }.detail.contains("can include pools and exchanges"))
    }

    @Test
    fun aPoolAddressResolvesToItsToken() = runTest {
        val load = repository.load(TargetParser.Target(Fixtures.QBTC_POOL, TargetParser.Kind.ANY, "test"))
        assertEquals(Fixtures.QBTC, load.snapshot.address)
        assertEquals(Fixtures.QBTC_POOL, load.resolvedFromPool)
        assertEquals("QBTC", load.snapshot.symbol)
    }

    @Test
    fun aSolFirstPoolScansTheOtherSide() = runTest {
        val load = repository.load(TargetParser.Target(SOL_FIRST_POOL, TargetParser.Kind.POOL, "test"))
        assertEquals(Fixtures.SKR, load.snapshot.address)
        assertEquals(SOL_FIRST_POOL, load.resolvedFromPool)
    }

    @Test
    fun anUnknownPoolLinkIsNotFound() = runTest {
        try {
            repository.load(TargetParser.Target("11111111111111111111111111111111", TargetParser.Kind.POOL, "test"))
            fail("expected NotFound")
        } catch (e: ScanError.NotFound) {
            assertEquals("11111111111111111111111111111111", e.address)
        }
        // A pool link never queries token endpoints for the pool address itself.
        assertTrue(requested.none { it.contains("/tokens/11111111111111111111111111111111") })
    }

    @Test
    fun anUnknownAddressIsNotFound() = runTest {
        try {
            repository.load(TargetParser.Target("11111111111111111111111111111111", TargetParser.Kind.ANY, "test"))
            fail("expected NotFound")
        } catch (e: ScanError.NotFound) {
            assertEquals("11111111111111111111111111111111", e.address)
        }
    }

    @Test
    fun offlineWithNoCacheIsANetworkError() = runTest {
        offline = true
        try {
            repository.load(TargetParser.Target(Fixtures.SKR, TargetParser.Kind.TOKEN, "test"))
            fail("expected Network")
        } catch (e: ScanError.Network) {
            assertTrue(e.message!!.contains("offline"))
        }
    }

    @Test
    fun theApiPathsAreAllowlistedOnes() {
        // These must match server/lib/routes.ts (token_info, token, token_pools, token_top_holders, pool).
        assertEquals("/api/cg/onchain/networks/solana/tokens/M/info", ApiPaths.tokenInfo("M"))
        assertEquals("/api/cg/onchain/networks/solana/tokens/M?include=top_pools", ApiPaths.token("M"))
        assertEquals("/api/cg/onchain/networks/solana/tokens/M/pools?include_gt_community_data=true&page=1", ApiPaths.tokenPools("M"))
        assertEquals("/api/cg/onchain/networks/solana/tokens/M/top_holders?holders=10", ApiPaths.topHolders("M"))
        assertEquals("/api/cg/onchain/networks/solana/pools/P", ApiPaths.pool("P"))
    }

    private companion object {
        /** Any valid 32-byte address (not a real pool); only the fake backend knows it as "SOL / SKR". */
        const val SOL_FIRST_POOL = "9xQeWvG816bUx9EPjHmaT23yvVM2ZWbrrpZb9PusVFin"
    }
}
