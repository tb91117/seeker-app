package app.tailguard.domain

/** One price candle, in USD per token (CoinGecko on-chain OHLCV, from one pool). [timeSec] is the interval's start. */
data class Candle(
    val timeSec: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volumeUsd: Double,
)

/**
 * The chart's time windows and the OHLCV request behind each: [timeframe] and [aggregate] are CoinGecko's
 * parameters (15-minute, 1-hour and 4-hour candles), [limit] the number of candles that covers the window.
 */
enum class ChartRange(
    val label: String,
    val timeframe: String,
    val aggregate: Int,
    val limit: Int,
    val intervalSec: Long,
    val candleLabel: String,
    val spokenSpan: String,
) {
    DAY("24H", "minute", 15, 96, 15 * 60L, "15-minute", "24 hours"),
    WEEK("7D", "hour", 1, 168, 3_600L, "hourly", "7 days"),
    MONTH("30D", "hour", 4, 180, 4 * 3_600L, "4-hour", "30 days"),
}

/**
 * A price history ready to draw: [candles] oldest first (at least two), from the pool [poolName].
 * The line starts at the first candle's open and then runs through each candle's close, placed at the end of
 * its interval. Intervals without trades are missing from the data, so the line simply joins its neighbours.
 */
data class PriceSeries(
    val range: ChartRange,
    val candles: List<Candle>,
    val poolAddress: String,
    val poolName: String,
    val dexId: String?,
) {
    init {
        require(candles.size >= 2) { "a price series needs at least two candles" }
    }

    /** (time in epoch seconds, USD price) points for the line. */
    val points: List<Pair<Long, Double>> =
        listOf(candles.first().timeSec to candles.first().open) + candles.map { (it.timeSec + range.intervalSec) to it.close }

    val startPrice: Double get() = points.first().second
    val endPrice: Double get() = points.last().second
    val startSec: Long get() = points.first().first
    val endSec: Long get() = points.last().first
    val minPrice: Double = points.minOf { it.second }
    val maxPrice: Double = points.maxOf { it.second }

    /** Change from the window's first price to its last, in percent. */
    val changePct: Double get() = (endPrice - startPrice) / startPrice * 100.0

    /** Traded volume in this pool over the window (USD). */
    val volumeUsd: Double get() = candles.sumOf { it.volumeUsd }

    /** The point nearest to [timeSec] (for the chart's touch readout). */
    fun nearest(timeSec: Long): Pair<Long, Double> = points.minBy { kotlin.math.abs(it.first - timeSec) }

    /** One sentence for screen readers and the chart's caption. */
    fun summary(): String {
        val direction = when {
            changePct >= 0.05 -> "up ${Money.pct(changePct)}"
            changePct <= -0.05 -> "down ${Money.pct(-changePct)}"
            else -> "about unchanged"
        }
        return "Price over ${range.spokenSpan}, ${range.candleLabel} candles: from $${Money.price(startPrice)} to " +
            "$${Money.price(endPrice)}, $direction. Range $${Money.price(minPrice)} to $${Money.price(maxPrice)}."
    }

    companion object {
        /** Builds a series from raw candles (any order, duplicates allowed); null when fewer than two remain. */
        fun of(range: ChartRange, candles: List<Candle>, pool: PoolSnapshot): PriceSeries? {
            val clean = candles
                .filter { it.open > 0 && it.close > 0 && it.high > 0 && it.low > 0 }
                .filter { it.open.isFinite() && it.close.isFinite() && it.high.isFinite() && it.low.isFinite() }
                .distinctBy { it.timeSec }
                .sortedBy { it.timeSec }
            if (clean.size < 2) return null
            return PriceSeries(range, clean, pool.address, pool.name, pool.dexId)
        }
    }
}

/** Which pool's price history stands for a token on its chart. */
object ChartPool {
    /**
     * The deepest pool against SOL or a major stablecoin (the same pools the exit estimate uses), else the
     * deepest pool that holds the token at all. Null when there is no pool.
     */
    fun pick(token: TokenSnapshot): PoolSnapshot? {
        val usable = ExitEstimator.usablePools(token)
        val candidates = usable.ifEmpty {
            token.pools.filter { (it.reserveUsd ?: 0.0) > 0.0 && it.counterpartOf(token.address) != null }
        }
        return candidates.maxByOrNull { it.reserveUsd ?: 0.0 }
    }
}
