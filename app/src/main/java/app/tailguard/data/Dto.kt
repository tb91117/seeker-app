package app.tailguard.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * kotlinx.serialization models for the CoinGecko on-chain (GeckoTerminal) JSON:API responses that the
 * Tailguard backend passes through unchanged. Numeric fields arrive as strings, numbers or null, so they are
 * kept as [JsonPrimitive] and read with [double] / [int].
 */
val TailguardJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
    isLenient = true
}

fun JsonPrimitive?.double(): Double? = this?.takeUnless { it is JsonNull }?.content?.toDoubleOrNull()?.takeIf { it.isFinite() }
fun JsonPrimitive?.int(): Int? = double()?.toInt()
fun JsonPrimitive?.long(): Long? = double()?.toLong()
fun JsonPrimitive?.text(): String? = this?.takeUnless { it is JsonNull }?.content

/** "solana_<address>" -> "<address>". */
fun relationshipAddress(id: String?): String? = id?.substringAfter('_', missingDelimiterValue = id)?.takeIf { it.isNotBlank() }

@Serializable
data class RelRef(val id: String? = null, val type: String? = null)

@Serializable
data class RelOne(val data: RelRef? = null)

@Serializable
data class RelMany(val data: List<RelRef> = emptyList())

// --- Pools -------------------------------------------------------------------------------------------------

@Serializable
data class TxWindowDto(
    val buys: JsonPrimitive? = null,
    val sells: JsonPrimitive? = null,
    val buyers: JsonPrimitive? = null,
    val sellers: JsonPrimitive? = null,
)

@Serializable
data class PoolAttributesDto(
    val address: String? = null,
    val name: String? = null,
    @SerialName("pool_created_at") val poolCreatedAt: String? = null,
    @SerialName("reserve_in_usd") val reserveInUsd: JsonPrimitive? = null,
    @SerialName("base_token_price_usd") val baseTokenPriceUsd: JsonPrimitive? = null,
    @SerialName("quote_token_price_usd") val quoteTokenPriceUsd: JsonPrimitive? = null,
    @SerialName("fdv_usd") val fdvUsd: JsonPrimitive? = null,
    @SerialName("market_cap_usd") val marketCapUsd: JsonPrimitive? = null,
    @SerialName("price_change_percentage") val priceChangePercentage: Map<String, JsonPrimitive?> = emptyMap(),
    val transactions: Map<String, TxWindowDto> = emptyMap(),
    @SerialName("volume_usd") val volumeUsd: Map<String, JsonPrimitive?> = emptyMap(),
    @SerialName("community_sus_report") val communitySusReport: JsonPrimitive? = null,
)

@Serializable
data class PoolRelationshipsDto(
    @SerialName("base_token") val baseToken: RelOne? = null,
    @SerialName("quote_token") val quoteToken: RelOne? = null,
    val dex: RelOne? = null,
)

@Serializable
data class PoolDto(
    val id: String? = null,
    val type: String? = null,
    val attributes: PoolAttributesDto = PoolAttributesDto(),
    val relationships: PoolRelationshipsDto? = null,
)

/** `GET /onchain/networks/solana/tokens/{mint}/pools` */
@Serializable
data class PoolListResponse(val data: List<PoolDto> = emptyList())

/** `GET /onchain/networks/solana/pools/{pool}` */
@Serializable
data class PoolResponse(val data: PoolDto? = null)

/** A token or dex object in a pool list's `included` array (`include=base_token,quote_token,dex`). */
@Serializable
data class IncludedAttributesDto(
    val address: String? = null,
    val name: String? = null,
    val symbol: String? = null,
    @SerialName("image_url") val imageUrl: String? = null,
    @SerialName("coingecko_coin_id") val coingeckoCoinId: String? = null,
)

@Serializable
data class IncludedDto(val id: String? = null, val type: String? = null, val attributes: IncludedAttributesDto = IncludedAttributesDto())

/** `GET /onchain/networks/solana/trending_pools` and `/new_pools` with `include=base_token,quote_token,dex`. */
@Serializable
data class PoolPageResponse(val data: List<PoolDto> = emptyList(), val included: List<IncludedDto> = emptyList())

// --- OHLCV (price history of one pool) ---------------------------------------------------------------------

/** Each row is `[timestamp, open, high, low, close, volume]`, newest first. */
@Serializable
data class OhlcvAttributesDto(@SerialName("ohlcv_list") val ohlcvList: List<List<JsonPrimitive?>> = emptyList())

@Serializable
data class OhlcvDataDto(val id: String? = null, val attributes: OhlcvAttributesDto = OhlcvAttributesDto())

/** `GET /onchain/networks/solana/pools/{pool}/ohlcv/{timeframe}?currency=usd&token={mint}` */
@Serializable
data class OhlcvResponse(val data: OhlcvDataDto? = null)

// --- Token (market data) -----------------------------------------------------------------------------------

@Serializable
data class LaunchpadDto(
    @SerialName("graduation_percentage") val graduationPercentage: JsonPrimitive? = null,
    val completed: Boolean? = null,
)

@Serializable
data class TokenAttributesDto(
    val address: String? = null,
    val name: String? = null,
    val symbol: String? = null,
    val decimals: JsonPrimitive? = null,
    @SerialName("image_url") val imageUrl: String? = null,
    @SerialName("coingecko_coin_id") val coingeckoCoinId: String? = null,
    @SerialName("price_usd") val priceUsd: JsonPrimitive? = null,
    @SerialName("fdv_usd") val fdvUsd: JsonPrimitive? = null,
    @SerialName("market_cap_usd") val marketCapUsd: JsonPrimitive? = null,
    @SerialName("total_reserve_in_usd") val totalReserveInUsd: JsonPrimitive? = null,
    @SerialName("volume_usd") val volumeUsd: Map<String, JsonPrimitive?> = emptyMap(),
    @SerialName("launchpad_details") val launchpadDetails: LaunchpadDto? = null,
)

@Serializable
data class TokenRelationshipsDto(@SerialName("top_pools") val topPools: RelMany? = null)

@Serializable
data class TokenDto(
    val id: String? = null,
    val attributes: TokenAttributesDto = TokenAttributesDto(),
    val relationships: TokenRelationshipsDto? = null,
)

/** `GET /onchain/networks/solana/tokens/{mint}?include=top_pools` (included = the top pools). */
@Serializable
data class TokenResponse(val data: TokenDto? = null, val included: List<PoolDto> = emptyList())

// --- Token info (security and holders) ---------------------------------------------------------------------

@Serializable
data class HoldersDistributionDto(@SerialName("top_10") val top10: JsonPrimitive? = null)

@Serializable
data class HoldersDto(
    val count: JsonPrimitive? = null,
    @SerialName("distribution_percentage") val distributionPercentage: HoldersDistributionDto? = null,
)

@Serializable
data class TokenInfoAttributesDto(
    val address: String? = null,
    val name: String? = null,
    val symbol: String? = null,
    val decimals: JsonPrimitive? = null,
    @SerialName("image_url") val imageUrl: String? = null,
    @SerialName("coingecko_coin_id") val coingeckoCoinId: String? = null,
    @SerialName("gt_score") val gtScore: JsonPrimitive? = null,
    @SerialName("gt_verified") val gtVerified: Boolean? = null,
    val holders: HoldersDto? = null,
    @SerialName("mint_authority") val mintAuthority: JsonPrimitive? = null,
    @SerialName("freeze_authority") val freezeAuthority: JsonPrimitive? = null,
    @SerialName("is_honeypot") val isHoneypot: JsonPrimitive? = null,
    @SerialName("developer_holding_percentage") val developerHoldingPercentage: JsonPrimitive? = null,
    val websites: List<String> = emptyList(),
    @SerialName("twitter_handle") val twitterHandle: String? = null,
)

@Serializable
data class TokenInfoDto(val id: String? = null, val attributes: TokenInfoAttributesDto = TokenInfoAttributesDto())

/** `GET /onchain/networks/solana/tokens/{mint}/info` */
@Serializable
data class TokenInfoResponse(val data: TokenInfoDto? = null)

// --- Top holders (Analyst plan, through the backend) -------------------------------------------------------

@Serializable
data class HolderDto(
    val rank: JsonPrimitive? = null,
    val address: String? = null,
    val label: String? = null,
    val amount: JsonPrimitive? = null,
    val percentage: JsonPrimitive? = null,
    val value: JsonPrimitive? = null,
)

@Serializable
data class TopHoldersAttributesDto(
    val holders: List<HolderDto> = emptyList(),
    @SerialName("last_updated_at") val lastUpdatedAt: String? = null,
)

@Serializable
data class TopHoldersDto(val id: String? = null, val attributes: TopHoldersAttributesDto = TopHoldersAttributesDto())

/** `GET /onchain/networks/solana/tokens/{mint}/top_holders?holders=10` */
@Serializable
data class TopHoldersResponse(val data: TopHoldersDto? = null)

/** The backend's error body: `{error, message}`. */
@Serializable
data class ApiErrorBody(val error: String? = null, val message: String? = null)
