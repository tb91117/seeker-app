package app.tailguard.data

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class CachingFetcherTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private var now = 1_000_000L
    private var calls = 0
    private var failWith: IOException? = null

    private val network = jsonFetcher { path ->
        calls++
        failWith?.let { throw it }
        Fetched("""{"path":"$path","n":$calls}""", now, Fetched.Source.NETWORK)
    }

    private val info = "/api/cg/onchain/networks/solana/tokens/SKRbvo6Gf7GondiT3BbTfuRDPqLWei4j2Qy2NPGZhW3/info"

    @Test
    fun repeatCallsWithinTheWindowComeFromMemory() = runTest {
        val cache = CachingFetcher(network, tmp.root, clock = { now })
        assertEquals(Fetched.Source.NETWORK, cache.fetch(info).source)
        now += 299_000
        val again = cache.fetch(info)
        assertEquals(Fetched.Source.MEMORY, again.source)
        assertEquals(1, calls)
    }

    @Test
    fun expiredEntriesAreFetchedAgain() = runTest {
        val cache = CachingFetcher(network, tmp.root, clock = { now })
        cache.fetch(info)
        now += 301_000
        assertEquals(Fetched.Source.NETWORK, cache.fetch(info).source)
        assertEquals(2, calls)
    }

    @Test
    fun aFreshDiskEntrySurvivesARestart() = runTest {
        CachingFetcher(network, tmp.root, clock = { now }).fetch(info)
        val restarted = CachingFetcher(network, tmp.root, clock = { now + 10_000 })
        val result = restarted.fetch(info)
        assertEquals(Fetched.Source.DISK, result.source)
        assertTrue(result.body.contains("\"n\":1"))
        assertEquals(1, calls)
    }

    @Test
    fun networkFailureFallsBackToStaleData() = runTest {
        val cache = CachingFetcher(network, tmp.root, clock = { now })
        cache.fetch(info)
        now += 3_600_000
        failWith = IOException("offline")
        val result = cache.fetch(info)
        assertEquals(Fetched.Source.STALE, result.source)
        assertEquals(1_000_000L, result.fetchedAtMs)
    }

    @Test
    fun networkFailureWithNothingCachedIsReported() = runTest {
        val cache = CachingFetcher(network, tmp.root, clock = { now })
        failWith = IOException("offline")
        try {
            cache.fetch(info)
            fail("expected IOException")
        } catch (e: IOException) {
            assertEquals("offline", e.message)
        }
    }

    @Test
    fun httpErrorsAreNotHiddenByOldData() = runTest {
        val cache = CachingFetcher(network, tmp.root, clock = { now })
        cache.fetch(info)
        now += 3_600_000
        failWith = ApiException(404, "not found")
        try {
            cache.fetch(info)
            fail("expected ApiException")
        } catch (e: ApiException) {
            assertEquals(404, e.status)
        }
    }

    @Test
    fun cacheWindowsMatchTheBackend() {
        val t = "/api/cg/onchain/networks/solana/tokens/MINT"
        assertEquals(300L, CachingFetcher.ttlSeconds("$t/info"))
        assertEquals(300L, CachingFetcher.ttlSeconds("$t/top_holders?holders=10"))
        assertEquals(60L, CachingFetcher.ttlSeconds("$t?include=top_pools"))
        assertEquals(60L, CachingFetcher.ttlSeconds("$t/pools?include_gt_community_data=true&page=1"))
        assertEquals(30L, CachingFetcher.ttlSeconds("/api/cg/onchain/networks/solana/pools/POOL"))
        assertEquals(60L, CachingFetcher.ttlSeconds("/api/cg/onchain/networks/solana/pools/POOL/ohlcv/hour"))
        assertEquals(30L, CachingFetcher.ttlSeconds("/api/cg/onchain/simple/networks/solana/token_price/A,B"))
        assertEquals(30L, CachingFetcher.ttlSeconds("/api/cg/onchain/wallets/W/balances?networks=solana"))
        assertEquals(120L, CachingFetcher.ttlSeconds("/api/cg/onchain/networks/solana/trending_pools"))
    }

    @Test
    fun theDiskCacheKeepsAtMostMaxDiskFiles() = runTest {
        val cache = CachingFetcher(network, tmp.root, clock = { now }, maxDiskFiles = 2)
        listOf("/a/info", "/b/info", "/c/info").forEach { cache.fetch(it) }
        assertEquals(2, tmp.root.listFiles { f -> f.name.endsWith(".json") }!!.size)
    }

    @Test
    fun clearEmptiesBothLevels() = runTest {
        val cache = CachingFetcher(network, tmp.root, clock = { now })
        cache.fetch(info)
        cache.clear()
        assertEquals(Fetched.Source.NETWORK, cache.fetch(info).source)
        assertEquals(2, calls)
    }
}
