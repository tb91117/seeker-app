package app.tailguard.domain

import app.tailguard.Fixtures
import app.tailguard.data.ApiPaths
import app.tailguard.data.CachingFetcher
import app.tailguard.data.ExploreRepository
import app.tailguard.data.Fetched
import app.tailguard.data.Mappers
import app.tailguard.data.PoolPageResponse
import app.tailguard.data.TailguardJson
import app.tailguard.data.jsonFetcher
import app.tailguard.domain.ExitEstimatorTest.Companion.MINT
import app.tailguard.domain.ExitEstimatorTest.Companion.OTHER
import app.tailguard.domain.ExitEstimatorTest.Companion.pool
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * Explore: CoinGecko's trending and new Solana pools, recorded 2026-12-11 ~00:31 UTC through the Tailguard backend
 * (`trending-pools.json`, `new-pools.json`, both `?include=base_token,quote_token,dex&page=1`), and the pre-screen.
 */
class ExploreTest {

    private fun page(name: String) = TailguardJson.decodeFromString(PoolPageResponse.serializer(), Fixtures.text(name))
    private fun PreScreen.Result.texts() = warnings.map { it.text }

    @Test
    fun trendingRowsKeepCoinGeckosOrder() {
        val rows = Mappers.exploreRows(page("trending-pools"), RECORDED)
        assertEquals(20, rows.size)
        assertEquals((1..20).toList(), rows.map { it.rank })
        assertEquals(20, rows.map { it.tokenAddress }.toSet().size)

        val two = rows[0]
        assertEquals("7jHGjfwer6d7eMjvPuHJdxpRxsQk7TDZ7BxVyHEFpump", two.tokenAddress)
        assertEquals("TWO", two.symbol)
        assertEquals("TwoStrangers", two.name)
        assertEquals("SOL", two.quoteSymbol)
        assertEquals("PumpSwap", two.dexName)
        assertEquals(0.0016949729738008697, two.priceUsd!!, 1e-15)
        assertEquals(1_620_869.73, two.fdvUsd!!, 0.01)
        assertEquals(71.741, two.change24hPct!!, 1e-9)
        assertEquals(101_816.8983, two.pool.reserveUsd!!, 1e-6)
        assertEquals(PreScreen.Level.NO_POOL_FLAGS, two.preScreen.level)
        assertEquals(listOf("Pool 1 day old"), two.preScreen.texts())
    }

    @Test
    fun wrappedBtcCountsAsRealMoneyOnTheOtherSide() {
        val qepe = Mappers.exploreRows(page("trending-pools"), RECORDED)[1]
        assertEquals("QEPE / WBTC", "${qepe.symbol} / ${qepe.quoteSymbol}")
        assertEquals(listOf("Low liquidity (\$57.3k)", "Pool 1 day old"), qepe.preScreen.texts())
        assertEquals(PreScreen.Level.NO_POOL_FLAGS, qepe.preScreen.level)
    }

    @Test
    fun trendingPreScreenFlagsYoungThinAndOddPairs() {
        val rows = Mappers.exploreRows(page("trending-pools"), RECORDED)
        val bob = rows[2]
        assertEquals("bob", bob.symbol)
        assertEquals(PreScreen.Level.CAUTION, bob.preScreen.level)
        assertEquals(listOf("Pool only 8 hours old", "Low liquidity (\$27.6k)"), bob.preScreen.texts())

        val si = rows[12]
        assertEquals("SI / NVDAx", "${si.symbol} / ${si.quoteSymbol}")
        assertEquals(listOf("Not paired with SOL, a stablecoin or BTC"), si.preScreen.texts())
        assertEquals(PreScreen.Level.CAUTION, si.preScreen.level)

        val wif = rows[15]
        assertEquals("\$WIF", wif.symbol)
        assertEquals("Raydium", wif.dexName)
        assertEquals(0, wif.preScreen.score)
        assertTrue(wif.preScreen.flags.isEmpty())
        // Old, deep, two-sided pools: 11 of the 20 show no pool red flag.
        assertEquals(11, rows.count { it.preScreen.score == 0 })
        assertTrue(rows.none { it.preScreen.level == PreScreen.Level.RED_FLAGS })
    }

    @Test
    fun newPoolsAreMostlyRedFlags() {
        val rows = Mappers.exploreRows(page("new-pools"), RECORDED)
        assertEquals(20, rows.size)
        val first = rows[0]
        assertEquals("Ai7zj57U5chFt38cwjovNrGdg6DL3AB6hKLTbbJVpump", first.tokenAddress)
        assertEquals("sol", first.symbol)
        assertEquals("dutt and dutter", first.name)
        assertEquals("Pump.fun", first.dexName)
        assertEquals(PreScreen.Level.RED_FLAGS, first.preScreen.level)
        assertEquals(45, first.preScreen.score)
        assertEquals(
            listOf("Very low liquidity (\$1,092)", "Pool only 1 minute old", "Still on a launchpad curve", "Only 1 trade in 24h"),
            first.preScreen.texts(),
        )
        // Raydium LaunchLab is a launchpad too; 29 buys against 5 sells is one-sided.
        val koax = rows[8]
        assertEquals("Raydium Launchlab", koax.dexName)
        assertEquals(PreScreen.Level.RED_FLAGS, koax.preScreen.level)
        assertTrue("Few sells: 29 buys, 5 sells in 24h" in koax.preScreen.texts())
        assertEquals(9, rows.count { it.preScreen.level == PreScreen.Level.RED_FLAGS })
        assertEquals(11, rows.count { it.preScreen.level == PreScreen.Level.CAUTION })
        // Two different mints may share a symbol ("BRAINROT" twice); both stay.
        assertEquals(2, rows.count { it.symbol == "BRAINROT" })
    }

    @Test
    fun quoteSideTokensDuplicatesAndQuotePairs() {
        val json = """
            {"data":[
              {"id":"solana_POOLA","type":"pool","attributes":{"address":"POOLA","name":"SOL / ABC","base_token_price_usd":"140.5",
                "quote_token_price_usd":"0.25","fdv_usd":"999","reserve_in_usd":"250000","pool_created_at":"2026-01-01T00:00:00Z",
                "price_change_percentage":{"h24":"12.5"},"transactions":{"h24":{"buys":40,"sells":0}}},
               "relationships":{"base_token":{"data":{"id":"solana_${KnownAssets.WSOL}","type":"token"}},
                 "quote_token":{"data":{"id":"solana_ABC","type":"token"}},"dex":{"data":{"id":"raydium","type":"dex"}}}},
              {"id":"solana_POOLB","type":"pool","attributes":{"address":"POOLB","name":"ABC / USDC","base_token_price_usd":"0.26","reserve_in_usd":"5000"},
               "relationships":{"base_token":{"data":{"id":"solana_ABC","type":"token"}},
                 "quote_token":{"data":{"id":"solana_${KnownAssets.USDC}","type":"token"}}}},
              {"id":"solana_POOLC","type":"pool","attributes":{"address":"POOLC","name":"SOL / USDC","reserve_in_usd":"9000000"},
               "relationships":{"base_token":{"data":{"id":"solana_${KnownAssets.WSOL}","type":"token"}},
                 "quote_token":{"data":{"id":"solana_${KnownAssets.USDC}","type":"token"}}}},
              {"id":"solana_POOLD","type":"pool","attributes":{"address":"POOLD","name":"XYZ / SOL","base_token_price_usd":"0.001","reserve_in_usd":"20000"},
               "relationships":{"base_token":{"data":{"id":"solana_XYZ","type":"token"}},
                 "quote_token":{"data":{"id":"solana_${KnownAssets.WSOL}","type":"token"}},"dex":{"data":{"id":"pump-fun","type":"dex"}}}}
            ],
            "included":[
              {"id":"solana_ABC","type":"token","attributes":{"address":"ABC","name":"Alpha Beta","symbol":"ABC"}},
              {"id":"solana_${KnownAssets.WSOL}","type":"token","attributes":{"address":"${KnownAssets.WSOL}","name":"Wrapped SOL","symbol":"SOL"}},
              {"id":"raydium","type":"dex","attributes":{"name":"Raydium"}}
            ]}
        """.trimIndent()
        val rows = Mappers.exploreRows(TailguardJson.decodeFromString(PoolPageResponse.serializer(), json), RECORDED)
        assertEquals(listOf("ABC", "XYZ"), rows.map { it.tokenAddress })

        val abc = rows[0]
        assertEquals(1, abc.rank)
        assertEquals("ABC", abc.symbol)
        assertEquals("Alpha Beta", abc.name)
        assertEquals("SOL", abc.quoteSymbol)
        assertEquals("Raydium", abc.dexName)
        assertEquals(0.25, abc.priceUsd!!, 0.0)
        // Pool FDV and 24h change describe the base token (SOL here), so they are not shown for ABC.
        assertNull(abc.fdvUsd)
        assertNull(abc.change24hPct)
        assertEquals(PreScreen.Level.RED_FLAGS, abc.preScreen.level)
        assertEquals(listOf("No sells in 24h (40 buys)"), abc.preScreen.texts())
        assertTrue(abc.preScreen.warnings.single().critical)

        val xyz = rows[1]
        assertEquals(4, xyz.rank)
        assertEquals("XYZ", xyz.symbol) // no token info included: taken from the pool name
        assertNull(xyz.name)
        assertEquals("Pump.fun", xyz.dexName) // no dex info included: a readable name from the id
        assertEquals(PreScreen.Level.CAUTION, xyz.preScreen.level)
        assertEquals(listOf("Low liquidity (\$20k)", "Still on a launchpad curve"), xyz.preScreen.texts())
    }

    @Test
    fun preScreenOfAnOldDeepPoolFindsNothing() {
        val p = pool("P", MINT, KnownAssets.WSOL, 500_000.0, createdAt = RECORDED - 40 * 86_400L, tx = TxCounts(500, 400))
        val r = PreScreen.assess(p, MINT, RECORDED)
        assertEquals(PreScreen.Level.NO_POOL_FLAGS, r.level)
        assertEquals(0, r.score)
        assertTrue(r.flags.isEmpty())
    }

    @Test
    fun aSellBlockIsARedFlagOnItsOwn() {
        val p = pool("P", MINT, KnownAssets.WSOL, 500_000.0, createdAt = RECORDED - 40 * 86_400L, tx = TxCounts(25, 0))
        val r = PreScreen.assess(p, MINT, RECORDED)
        assertEquals(25, r.score)
        assertEquals(PreScreen.Level.RED_FLAGS, r.level)
    }

    @Test
    fun preScreenEdgeCases() {
        assertEquals(
            listOf("Not paired with SOL, a stablecoin or BTC"),
            PreScreen.assess(pool("P", MINT, OTHER, 1_000_000.0), MINT, RECORDED).texts(),
        )
        val unknown = PoolSnapshot(
            address = "P", name = "P pool", dexId = "raydium", baseTokenAddress = MINT, quoteTokenAddress = KnownAssets.USDC,
            reserveUsd = null, createdAtEpochSec = null, volume24hUsd = null, tx24h = TxCounts(0, 0), priceChange24hPct = null,
            suspiciousReports = 3,
        )
        val r = PreScreen.assess(unknown, MINT, RECORDED)
        assertEquals(listOf("Liquidity unknown", "No trades in 24h", "3 suspicious reports (unverified)"), r.flags.map { it.text })
        assertEquals(listOf("No trades in 24h"), r.texts()) // zero-point notes are not warnings
        assertEquals(PreScreen.Level.NO_POOL_FLAGS, r.level)

        assertTrue(PreScreen.isLaunchpad("pump-fun"))
        assertTrue(PreScreen.isLaunchpad("raydium-launchlab"))
        assertTrue(PreScreen.isLaunchpad("meteora-dbc"))
        assertFalse(PreScreen.isLaunchpad("pumpswap"))
        assertFalse(PreScreen.isLaunchpad("raydium"))
        assertFalse(PreScreen.isLaunchpad(null))
    }

    @Test
    fun repositoryLoadsTheListAndKeepsItsCacheTimes() = runTest {
        val requested = mutableListOf<String>()
        val repo = ExploreRepository(
            jsonFetcher { path ->
                requested += path
                Fetched(Fixtures.text(if (path.contains("/trending_pools")) "trending-pools" else "new-pools"), 5_000L, Fetched.Source.NETWORK)
            },
            clock = { RECORDED * 1000 },
        )
        val trending = repo.load(ExploreList.TRENDING)
        assertEquals(20, trending.rows.size)
        assertFalse(trending.stale)
        assertEquals(5_000L, trending.fetchedAtMs)
        val fresh = repo.load(ExploreList.NEW)
        assertEquals("sol", fresh.rows.first().symbol)
        assertEquals(
            listOf(
                "/api/cg/onchain/networks/solana/trending_pools?include=base_token,quote_token,dex&include_gt_community_data=true&page=1&duration=24h",
                "/api/cg/onchain/networks/solana/new_pools?include=base_token,quote_token,dex&include_gt_community_data=true&page=1",
            ),
            requested,
        )
        // The backend caches trending for 120 s and new pools for 60 s; the app matches.
        assertEquals(120L, CachingFetcher.ttlSeconds(ApiPaths.explore(ExploreList.TRENDING)))
        assertEquals(60L, CachingFetcher.ttlSeconds(ApiPaths.explore(ExploreList.NEW)))
    }

    @Test
    fun dexIdsReadWell() {
        assertEquals("Orca", DexNames.display("orca"))
        assertEquals("Raydium CLMM", DexNames.display("raydium-clmm"))
        assertEquals("Meteora DAMM v2", DexNames.display("meteora-damm-v2"))
        assertEquals("Raydium Launchlab", DexNames.display("raydium-launchlab"))
        assertEquals("PumpSwap", DexNames.display("pumpswap"))
        assertEquals("Pump.fun", DexNames.display("pump-fun"))
        assertNull(DexNames.display(" "))
        assertNull(DexNames.display(null))
    }

    @Test
    fun riskCardSaysOneTradeNotOneTrades() {
        assertEquals("Only 1 trade in 24h", RiskEngine.tradeCount(1, "in 24h"))
        assertEquals("No trades in the last 24 hours", RiskEngine.tradeCount(0, "in the last 24 hours"))
        assertEquals("Only 7 trades in 24h", RiskEngine.tradeCount(7, "in 24h"))
    }

    companion object {
        /** About when the Explore fixtures were recorded. */
        val RECORDED: Long = Instant.parse("2026-12-11T00:31:40Z").epochSecond
    }
}
