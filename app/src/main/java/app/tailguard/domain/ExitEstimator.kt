package app.tailguard.domain

/**
 * "What would I actually get if I sold this now?" An ESTIMATE of price impact from pool reserves.
 *
 * Method (documented in the app and the README; see also `.local/HANDOFF.md`):
 * - Only pools that pair the token with a deep quote asset ([KnownAssets.QUOTE_ASSETS]: SOL, USDC, USDT,
 *   ...) count. A pool against another small token can't turn the sale into real money.
 * - Each pool is modelled as a constant-product (x·y = k) pool whose quote side holds half of its USD
 *   reserve: L_i = reserve_i / 2. A pool whose token side would be worth more than the whole token (FDV)
 *   is treated as bad data and skipped.
 * - An aggregator splits a sale across constant-product pools; the best split (proportional to L_i)
 *   behaves like one pool with L = Σ L_i. Selling V dollars of the token at the screen price then
 *   returns about V·L / (L + V), so the price impact is V / (L + V).
 * - Fees, network costs and price moves are NOT included. Concentrated-liquidity and bonding-curve pools
 *   behave differently, so the result is labelled as an estimate with a confidence level.
 */
object ExitEstimator {

    enum class Confidence { MEDIUM, LOW }

    sealed interface Result

    /** The token itself is a deep quote asset (SOL, USDC, ...): the pool model doesn't apply. */
    data object DeepAsset : Result

    /** No pool with a deep quote asset: no honest estimate is possible. */
    data class NoLiquidity(val poolsSeen: Int) : Result

    data class Estimate(
        val sellUsd: Double,
        val receiveUsd: Double,
        /** 0..100: how much less than the screen value the sale returns (price impact only). */
        val impactPct: Double,
        /** L: the summed quote-side depth used by the model, in USD. */
        val depthUsd: Double,
        val poolsUsed: Int,
        val confidence: Confidence,
        val notes: List<String>,
    ) : Result

    /** Dexes whose pools aren't plain constant-product pools (concentrated liquidity, bins, curves). */
    private val NON_CPMM_HINTS = listOf("clmm", "dlmm", "whirlpool", "orca", "meteora", "pump-fun", "byreal", "concentrated")

    /** Pools that pair [token] with a deep quote asset and carry a usable reserve. */
    fun usablePools(token: TokenSnapshot): List<PoolSnapshot> = token.pools
        .asSequence()
        .filter { pool -> KnownAssets.isQuoteAsset(pool.counterpartOf(token.address)) }
        .filter { pool -> (pool.reserveUsd ?: 0.0) > 0.0 && pool.reserveUsd!!.isFinite() }
        .filter { pool -> token.fdvUsd == null || token.fdvUsd <= 0.0 || pool.reserveUsd!! / 2 <= token.fdvUsd * 1.01 }
        .distinctBy { it.address }
        .toList()

    /** Summed quote-side depth L (USD) of the usable pools. */
    fun depthUsd(token: TokenSnapshot): Double = usablePools(token).sumOf { it.reserveUsd!! / 2 }

    fun estimate(token: TokenSnapshot, sellUsd: Double): Result {
        require(sellUsd >= 0.0 && sellUsd.isFinite()) { "sellUsd must be a finite, non-negative amount" }
        if (KnownAssets.isQuoteAsset(token.address)) return DeepAsset
        val pools = usablePools(token)
        if (pools.isEmpty()) return NoLiquidity(poolsSeen = token.pools.size)
        val depth = pools.sumOf { it.reserveUsd!! / 2 }
        val receive = if (sellUsd == 0.0) 0.0 else sellUsd * depth / (depth + sellUsd)
        val impact = if (sellUsd == 0.0) 0.0 else 100.0 * sellUsd / (depth + sellUsd)

        val notes = mutableListOf("Price impact only; swap fees and network costs are extra.")
        val nonCpmm = pools.filter { pool -> NON_CPMM_HINTS.any { pool.dexId?.contains(it, ignoreCase = true) == true } }
        if (nonCpmm.isNotEmpty()) {
            notes += "Some pools use concentrated liquidity or a bonding curve, so real impact can differ."
        }
        if (token.launchpad?.completed == false) {
            notes += "The token is still on a launchpad bonding curve."
        }
        val confidence = if (nonCpmm.size == pools.size || token.launchpad?.completed == false) Confidence.LOW else Confidence.MEDIUM
        return Estimate(
            sellUsd = sellUsd,
            receiveUsd = receive,
            impactPct = impact,
            depthUsd = depth,
            poolsUsed = pools.size,
            confidence = confidence,
            notes = notes,
        )
    }

    /** The largest sale (USD) that stays within [maxImpactPct] price impact: V = L·p / (100 − p). */
    fun maxSellWithin(token: TokenSnapshot, maxImpactPct: Double): Double? {
        require(maxImpactPct > 0.0 && maxImpactPct < 100.0)
        if (KnownAssets.isQuoteAsset(token.address)) return null
        val depth = depthUsd(token)
        if (depth <= 0.0) return 0.0
        return depth * maxImpactPct / (100.0 - maxImpactPct)
    }
}
