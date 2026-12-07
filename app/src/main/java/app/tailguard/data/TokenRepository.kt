package app.tailguard.data

import app.tailguard.domain.KnownAssets
import app.tailguard.domain.TargetParser
import app.tailguard.domain.TokenSnapshot
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.DeserializationStrategy
import java.io.IOException

/** The backend paths (all under `/api/cg/`, the allowlisted CoinGecko proxy in `server/`). */
object ApiPaths {
    private const val TOKENS = "/api/cg/onchain/networks/solana/tokens"
    private const val POOLS = "/api/cg/onchain/networks/solana/pools"

    fun tokenInfo(mint: String) = "$TOKENS/$mint/info"
    fun token(mint: String) = "$TOKENS/$mint?include=top_pools"
    fun tokenPools(mint: String) = "$TOKENS/$mint/pools?include_gt_community_data=true&page=1"
    fun topHolders(mint: String) = "$TOKENS/$mint/top_holders?holders=10"
    fun pool(pool: String) = "$POOLS/$pool"
    const val HEALTH = "/api/health"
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

class TokenRepository(private val fetcher: JsonFetcher) {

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
        val holders = async { get(ApiPaths.topHolders(mint), TopHoldersResponse.serializer()) }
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

        val errors = parts.mapNotNull { it.second.error }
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

    private fun describe(error: Throwable?): String = when (error) {
        null -> "no data"
        is ApiException -> "HTTP ${error.status}"
        is IOException -> "network"
        else -> "unreadable"
    }

    private fun wrap(error: Throwable): ScanError = when (error) {
        is ScanError -> error
        is ApiException -> ScanError.Server(error.status, error.message ?: "error")
        else -> ScanError.Network(error)
    }
}
