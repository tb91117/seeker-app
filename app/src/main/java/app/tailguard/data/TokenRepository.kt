package app.tailguard.data

import app.tailguard.domain.ChartRange
import app.tailguard.domain.ExploreList
import app.tailguard.domain.KnownAssets
import app.tailguard.domain.TargetParser
import app.tailguard.domain.TokenSnapshot
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.DeserializationStrategy
import java.io.IOException

/** The backend paths (CoinGecko data under `/api/cg/`, the allowlisted proxy in `server/`). */
object ApiPaths {
    private const val TOKENS = "/api/cg/onchain/networks/solana/tokens"
    private const val POOLS = "/api/cg/onchain/networks/solana/pools"

    fun tokenInfo(mint: String) = "$TOKENS/$mint/info"
    fun token(mint: String) = "$TOKENS/$mint?include=top_pools"
    fun tokenPools(mint: String) = "$TOKENS/$mint/pools?include_gt_community_data=true&page=1"
    fun topHolders(mint: String) = "$TOKENS/$mint/top_holders?holders=10"
    fun pool(pool: String) = "$POOLS/$pool"

    /** One pool's price history in USD per [tokenMint] (the token's side of the pool, whichever it is). */
    fun poolOhlcv(pool: String, range: ChartRange, tokenMint: String) =
        "$POOLS/$pool/ohlcv/${range.timeframe}?aggregate=${range.aggregate}&limit=${range.limit}&currency=usd&token=$tokenMint"

    /** Explore: trending (24 h) or the newest Solana pools, with their tokens and dexes. */
    fun explore(list: ExploreList) = when (list) {
        ExploreList.TRENDING -> "/api/cg/onchain/networks/solana/trending_pools?include=base_token,quote_token,dex&include_gt_community_data=true&page=1&duration=24h"
        ExploreList.NEW -> "/api/cg/onchain/networks/solana/new_pools?include=base_token,quote_token,dex&include_gt_community_data=true&page=1"
    }

    /** Wallet holdings, largest first (CoinGecko Analyst endpoint; the backend wants a sign-in, except for the sample wallet). */
    fun walletBalances(address: String) = "/api/cg/onchain/wallets/$address/balances?networks=solana&sort=value_usd_desc&per_page=50"

    /** Batch price with liquidity and 24 h change (used for the SKR card). */
    fun simpleTokenPrice(mint: String) =
        "/api/cg/onchain/simple/networks/solana/token_price/$mint?include_market_cap=true&include_24hr_vol=true" +
            "&include_24hr_price_change=true&include_total_reserve_in_usd=true"

    /** The same batch endpoint for the watchlist: price, 24 h change and liquidity for up to 30 tokens in one call. */
    fun simpleTokenPrices(mints: List<String>) =
        "/api/cg/onchain/simple/networks/solana/token_price/${mints.joinToString(",")}" +
            "?include_24hr_price_change=true&include_total_reserve_in_usd=true"

    const val HEALTH = "/api/health"
    const val SIWS_NONCE = "/api/siws/nonce"
    const val SIWS_VERIFY = "/api/siws/verify"
    const val SEEKER_SGT = "/api/seeker/sgt"

    /**
     * Routes the backend serves only with a wallet sign-in session (they use the paid CoinGecko plan):
     * wallet balances and PnL, top holders, token trades, and the Seeker Genesis Token check.
     */
    fun needsSession(path: String): Boolean {
        val p = path.substringBefore('?')
        return (p.startsWith("/api/cg/onchain/wallets/") && (p.endsWith("/balances") || p.endsWith("/pnl"))) ||
            (p.startsWith("$TOKENS/") && (p.endsWith("/top_holders") || p.endsWith("/trades"))) ||
            p == SEEKER_SGT
    }
}

/** What a scan returned: the snapshot plus honest notes about anything that failed or came from cache. */
data class TokenLoad(
    val snapshot: TokenSnapshot,
    /** The address that was scanned, if it was a pool that resolved to [TokenSnapshot.address]. */
    val resolvedFromPool: String?,
    /** Oldest data time among the parts used (epoch ms). */
    val fetchedAtMs: Long,
    /** True if any part came from the disk cache because the network failed. */
    val stale: Boolean,
    /** Parts that couldn't be loaded, e.g. "holders (HTTP 401)". */
    val missing: List<String>,
)

sealed class ScanError(message: String) : Exception(message) {
    class NotFound(val address: String) : ScanError("No Solana token or pool found for this address.")
    class Network(cause: Throwable) : ScanError("Couldn't reach the Tailguard server: ${cause.message ?: cause.javaClass.simpleName}")
    class Server(val status: Int, detail: String) : ScanError("The data service answered $status: $detail")
}

/**
 * @param signedIn whether a wallet sign-in session exists. Without one the labelled top-holders call (it needs a
 *   session on the backend) is skipped and reported as "sign in to load"; the holders check then falls back to
 *   the token info's top-10 share.
 */
class TokenRepository(private val fetcher: JsonFetcher, private val signedIn: () -> Boolean = { true }) {

    private class Part<T>(val value: T?, val fetched: Fetched?, val error: Throwable?)

    private suspend fun <T> get(path: String, strategy: DeserializationStrategy<T>): Part<T> = try {
        val fetched = fetcher.fetch(path)
        Part(TailguardJson.decodeFromString(strategy, fetched.body), fetched, null)
    } catch (e: IOException) {
        Part(null, null, e)
    } catch (e: kotlinx.serialization.SerializationException) {
        Part(null, null, e)
    } catch (e: IllegalArgumentException) {
        Part(null, null, e)
    }

    /** Scans a parsed target: a token mint, or a pool that resolves to its token. */
    suspend fun load(target: TargetParser.Target): TokenLoad = when (target.kind) {
        TargetParser.Kind.POOL -> loadFromPool(target.address) ?: throw ScanError.NotFound(target.address)
        TargetParser.Kind.TOKEN -> loadToken(target.address, resolvedFromPool = null)
        TargetParser.Kind.ANY -> try {
            loadToken(target.address, resolvedFromPool = null)
        } catch (e: ScanError.NotFound) {
            loadFromPool(target.address) ?: throw e
        }
    }

    private suspend fun loadFromPool(poolAddress: String): TokenLoad? {
        val part = get(ApiPaths.pool(poolAddress), PoolResponse.serializer())
        val error = part.error
        if (error is ApiException && error.status in listOf(400, 404)) return null
        if (error != null) throw wrap(error)
        val rel = part.value?.data?.relationships ?: return null
        val base = relationshipAddress(rel.baseToken?.data?.id)
        val quote = relationshipAddress(rel.quoteToken?.data?.id)
        // Scan the side that isn't SOL or a stablecoin (for "SOL / XYZ" pools that is the quote side).
        val mint = when {
            base != null && !KnownAssets.isQuoteAsset(base) -> base
            quote != null -> quote
            else -> base
        } ?: return null
        return loadToken(mint, resolvedFromPool = poolAddress)
    }

    suspend fun loadToken(mint: String, resolvedFromPool: String?): TokenLoad = coroutineScope {
        val info = async { get(ApiPaths.tokenInfo(mint), TokenInfoResponse.serializer()) }
        val token = async { get(ApiPaths.token(mint), TokenResponse.serializer()) }
        val pools = async { get(ApiPaths.tokenPools(mint), PoolListResponse.serializer()) }
        val holders = async {
            if (signedIn()) get(ApiPaths.topHolders(mint), TopHoldersResponse.serializer())
            else Part<TopHoldersResponse>(null, null, SignInNeeded)
        }
        val infoPart = info.await()
        val tokenPart = token.await()
        val poolsPart = pools.await()
        val holdersPart = holders.await()
        val parts: List<Pair<String, Part<*>>> = listOf(
            "token info" to infoPart,
            "market data" to tokenPart,
            "pools" to poolsPart,
            "holders" to holdersPart,
        )

        val errors = parts.mapNotNull { it.second.error }.filterNot { it === SignInNeeded }
        if (parts.all { it.second.value == null }) {
            val apiErrors = errors.filterIsInstance<ApiException>()
            when {
                apiErrors.isNotEmpty() && apiErrors.all { it.status == 404 || it.status == 400 } -> throw ScanError.NotFound(mint)
                errors.isNotEmpty() -> throw wrap(errors.firstOrNull { it !is ApiException } ?: errors.first())
                else -> throw ScanError.NotFound(mint)
            }
        }
        // If both the info and the market call say 404, it isn't a token, even if a list call answered.
        val infoMissing = (infoPart.error as? ApiException)?.status == 404
        val marketMissing = (tokenPart.error as? ApiException)?.status == 404
        if (infoMissing && marketMissing) throw ScanError.NotFound(mint)

        val snapshot = Mappers.snapshot(
            mint = mint,
            info = infoPart.value,
            token = tokenPart.value,
            pools = poolsPart.value,
            holders = holdersPart.value,
        )
        val fetchedParts = parts.mapNotNull { it.second.fetched }
        TokenLoad(
            snapshot = snapshot,
            resolvedFromPool = resolvedFromPool,
            fetchedAtMs = fetchedParts.minOfOrNull { it.fetchedAtMs } ?: System.currentTimeMillis(),
            stale = fetchedParts.any { it.source == Fetched.Source.STALE },
            missing = parts.filter { it.second.value == null }.map { (name, part) -> "$name (${describe(part.error)})" },
        )
    }

    private fun describe(error: Throwable?): String = when {
        error == null -> "no data"
        error === SignInNeeded || (error as? ApiException)?.needsSignIn == true -> "sign in to load"
        error is ApiException -> "HTTP ${error.status}"
        error is IOException -> "network"
        else -> "unreadable"
    }

    /** Marks a part that was not requested because it needs a wallet sign-in. */
    private object SignInNeeded : IOException("sign in to load")

    private fun wrap(error: Throwable): ScanError = when (error) {
        is ScanError -> error
        is ApiException -> ScanError.Server(error.status, error.message ?: "error")
        else -> ScanError.Network(error)
    }
}
