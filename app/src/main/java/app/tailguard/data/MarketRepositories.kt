package app.tailguard.data

import app.tailguard.domain.ChartPool
import app.tailguard.domain.ChartRange
import app.tailguard.domain.ExploreList
import app.tailguard.domain.ExploreRow
import app.tailguard.domain.PoolSnapshot
import app.tailguard.domain.PriceSeries
import app.tailguard.domain.TokenSnapshot

/** A chart request's answer: the series (null when the pool had fewer than two candles in the window). */
data class ChartLoad(
    val pool: PoolSnapshot,
    val series: PriceSeries?,
    val fetchedAtMs: Long,
    val stale: Boolean,
)

/** Price history for the risk card's chart: OHLCV of the token's deepest SOL, stablecoin or BTC pool. */
class ChartRepository(private val fetcher: JsonFetcher) {

    /** Null when the token has no pool to chart. Network and HTTP errors are thrown (IOException / ApiException). */
    suspend fun load(token: TokenSnapshot, range: ChartRange): ChartLoad? {
        val pool = ChartPool.pick(token) ?: return null
        val fetched = fetcher.fetch(ApiPaths.poolOhlcv(pool.address, range, token.address))
        val response = TailguardJson.decodeFromString(OhlcvResponse.serializer(), fetched.body)
        return ChartLoad(
            pool = pool,
            series = PriceSeries.of(range, Mappers.candles(response), pool),
            fetchedAtMs = fetched.fetchedAtMs,
            stale = fetched.source == Fetched.Source.STALE,
        )
    }
}

/** One Explore list as shown: rows plus when the data was fetched. */
data class ExplorePage(
    val list: ExploreList,
    val rows: List<ExploreRow>,
    val fetchedAtMs: Long,
    val stale: Boolean,
)

/** Explore: CoinGecko's trending and new Solana pools, each pre-screened from its pool data. */
class ExploreRepository(
    private val fetcher: JsonFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun load(list: ExploreList): ExplorePage {
        val fetched = fetcher.fetch(ApiPaths.explore(list))
        val page = TailguardJson.decodeFromString(PoolPageResponse.serializer(), fetched.body)
        return ExplorePage(
            list = list,
            rows = Mappers.exploreRows(page, clock() / 1000),
            fetchedAtMs = fetched.fetchedAtMs,
            stale = fetched.source == Fetched.Source.STALE,
        )
    }
}
