package app.tailguard.data

import app.tailguard.domain.KnownAssets
import app.tailguard.domain.SkrMarket
import app.tailguard.domain.WalletBalances
import app.tailguard.domain.WalletHolding
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive

// --- Wallet balances (`GET /onchain/wallets/{address}/balances?networks=solana`, CoinGecko Analyst plan) -----

@Serializable
data class BalanceDto(
    val network: String? = null,
    val address: String? = null,
    @SerialName("token_type") val tokenType: String? = null,
    val name: String? = null,
    val symbol: String? = null,
    val decimals: JsonPrimitive? = null,
    @SerialName("coingecko_coin_id") val coingeckoCoinId: String? = null,
    val balance: JsonPrimitive? = null,
    @SerialName("price_usd") val priceUsd: JsonPrimitive? = null,
    @SerialName("value_usd") val valueUsd: JsonPrimitive? = null,
    @SerialName("h24_price_change_percentage") val h24PriceChangePercentage: JsonPrimitive? = null,
    @SerialName("total_reserve_in_usd") val totalReserveInUsd: JsonPrimitive? = null,
)

@Serializable
data class WalletBalanceAttributesDto(
    @SerialName("wallet_address") val walletAddress: String? = null,
    @SerialName("total_value_usd") val totalValueUsd: JsonPrimitive? = null,
    @SerialName("total_holdings") val totalHoldings: JsonPrimitive? = null,
    val balances: List<BalanceDto> = emptyList(),
)

@Serializable
data class WalletBalanceDto(val id: String? = null, val attributes: WalletBalanceAttributesDto = WalletBalanceAttributesDto())

@Serializable
data class WalletBalanceResponse(val data: WalletBalanceDto? = null)

// --- Batch token price (`GET /onchain/simple/networks/solana/token_price/{mints}`) ---------------------------

@Serializable
data class SimpleTokenPriceAttributesDto(
    @SerialName("token_prices") val tokenPrices: Map<String, JsonPrimitive?> = emptyMap(),
    @SerialName("market_cap_usd") val marketCapUsd: Map<String, JsonPrimitive?> = emptyMap(),
    @SerialName("h24_volume_usd") val h24VolumeUsd: Map<String, JsonPrimitive?> = emptyMap(),
    @SerialName("h24_price_change_percentage") val h24PriceChangePercentage: Map<String, JsonPrimitive?> = emptyMap(),
    @SerialName("total_reserve_in_usd") val totalReserveInUsd: Map<String, JsonPrimitive?> = emptyMap(),
)

@Serializable
data class SimpleTokenPriceDto(val attributes: SimpleTokenPriceAttributesDto = SimpleTokenPriceAttributesDto())

@Serializable
data class SimpleTokenPriceResponse(val data: SimpleTokenPriceDto? = null)

object WalletMappers {
    /** CoinGecko lists native SOL under the System Program id; Tailguard treats it like wrapped SOL. */
    const val NATIVE_SOL = "11111111111111111111111111111111"

    fun balances(address: String, response: WalletBalanceResponse, fetched: Fetched): WalletBalances {
        val a = response.data?.attributes ?: WalletBalanceAttributesDto()
        val holdings = a.balances
            .filter { it.network == null || it.network == "solana" }
            .mapNotNull { b ->
                val mint = b.address ?: return@mapNotNull null
                val native = b.tokenType == "native" || mint == NATIVE_SOL
                WalletHolding(
                    mint = if (native) KnownAssets.WSOL else mint,
                    native = native,
                    symbol = b.symbol?.takeIf { it.isNotBlank() } ?: "${mint.take(4)}…",
                    name = b.name,
                    coingeckoCoinId = b.coingeckoCoinId,
                    balance = b.balance.double(),
                    priceUsd = b.priceUsd.double(),
                    valueUsd = b.valueUsd.double(),
                    change24hPct = b.h24PriceChangePercentage.double(),
                    totalReserveUsd = b.totalReserveInUsd.double(),
                )
            }
        return WalletBalances(
            address = a.walletAddress ?: address,
            totalValueUsd = a.totalValueUsd.double(),
            totalHoldings = a.totalHoldings.int() ?: holdings.size,
            holdings = holdings,
            fetchedAtMs = fetched.fetchedAtMs,
            stale = fetched.source == Fetched.Source.STALE,
        )
    }

    fun skrMarket(mint: String, response: SimpleTokenPriceResponse, fetched: Fetched): SkrMarket? {
        val a = response.data?.attributes ?: return null
        fun pick(map: Map<String, JsonPrimitive?>): Double? =
            (map[mint] ?: map.entries.firstOrNull { it.key.equals(mint, ignoreCase = true) }?.value).double()
        val price = pick(a.tokenPrices) ?: return null
        return SkrMarket(
            priceUsd = price,
            change24hPct = pick(a.h24PriceChangePercentage),
            marketCapUsd = pick(a.marketCapUsd),
            volume24hUsd = pick(a.h24VolumeUsd),
            totalReserveUsd = pick(a.totalReserveInUsd),
            fetchedAtMs = fetched.fetchedAtMs,
            stale = fetched.source == Fetched.Source.STALE,
        )
    }
}

/** Wallet holdings and the SKR price, through the backend. */
class WalletRepository(private val fetcher: JsonFetcher) {

    /** Throws [ApiException] (401 with [ApiException.needsSignIn] when the backend wants a sign-in) or IOException. */
    suspend fun balances(address: String): WalletBalances {
        val fetched = fetcher.fetch(ApiPaths.walletBalances(address))
        return WalletMappers.balances(address, TailguardJson.decodeFromString(WalletBalanceResponse.serializer(), fetched.body), fetched)
    }

    suspend fun skrMarket(): SkrMarket? {
        val fetched = fetcher.fetch(ApiPaths.simpleTokenPrice(KnownAssets.SKR))
        return WalletMappers.skrMarket(KnownAssets.SKR, TailguardJson.decodeFromString(SimpleTokenPriceResponse.serializer(), fetched.body), fetched)
    }
}
