package app.tailguard.data

import app.tailguard.domain.HolderSnapshot
import app.tailguard.domain.LaunchpadState
import app.tailguard.domain.PoolSnapshot
import app.tailguard.domain.TokenSnapshot
import app.tailguard.domain.TriState
import app.tailguard.domain.TxCounts
import java.time.Instant

/** Maps the JSON:API DTOs to the plain domain models. Missing values stay null / UNKNOWN. */
object Mappers {

    fun pool(dto: PoolDto): PoolSnapshot? {
        val a = dto.attributes
        val address = a.address ?: relationshipAddress(dto.id) ?: return null
        val tx = a.transactions["h24"]?.let { w ->
            val buys = w.buys.int()
            val sells = w.sells.int()
            if (buys == null && sells == null) null else TxCounts(buys ?: 0, sells ?: 0)
        }
        return PoolSnapshot(
            address = address,
            name = a.name ?: address.take(6),
            dexId = dto.relationships?.dex?.data?.id,
            baseTokenAddress = relationshipAddress(dto.relationships?.baseToken?.data?.id),
            quoteTokenAddress = relationshipAddress(dto.relationships?.quoteToken?.data?.id),
            reserveUsd = a.reserveInUsd.double(),
            createdAtEpochSec = a.poolCreatedAt?.let { runCatching { Instant.parse(it).epochSecond }.getOrNull() },
            volume24hUsd = a.volumeUsd["h24"].double(),
            tx24h = tx,
            priceChange24hPct = a.priceChangePercentage["h24"].double(),
            suspiciousReports = a.communitySusReport.int(),
        )
    }

    fun holders(response: TopHoldersResponse?): List<HolderSnapshot>? {
        val list = response?.data?.attributes?.holders ?: return null
        return list.mapIndexedNotNull { i, h ->
            val address = h.address ?: return@mapIndexedNotNull null
            HolderSnapshot(
                rank = h.rank.int() ?: (i + 1),
                address = address,
                label = h.label,
                percentage = h.percentage.double(),
                valueUsd = h.value.double(),
            )
        }
    }

    /**
     * Combines the four calls into one snapshot. Any of them may be null (failed or not available on the
     * plan); the snapshot then carries nulls / UNKNOWN for what that call would have provided.
     */
    fun snapshot(
        mint: String,
        info: TokenInfoResponse?,
        token: TokenResponse?,
        pools: PoolListResponse?,
        holders: TopHoldersResponse?,
    ): TokenSnapshot {
        val i = info?.data?.attributes
        val t = token?.data?.attributes
        // The pools call returns up to 20 pools with community data; the token call's top pools fill gaps.
        val poolList = (pools?.data.orEmpty() + token?.included.orEmpty().filter { it.type == null || it.type == "pool" })
            .mapNotNull(::pool)
            .distinctBy { it.address }
        val launchpad = t?.launchpadDetails?.let { LaunchpadState(it.graduationPercentage.double(), it.completed) }
        // GeckoTerminal leaves the token-level price empty for some thin tokens; the deepest pool still prices it.
        val poolPrice = (pools?.data.orEmpty() + token?.included.orEmpty())
            .sortedByDescending { it.attributes.reserveInUsd.double() ?: 0.0 }
            .firstNotNullOfOrNull { p ->
                when (mint) {
                    relationshipAddress(p.relationships?.baseToken?.data?.id) -> p.attributes.baseTokenPriceUsd.double()
                    relationshipAddress(p.relationships?.quoteToken?.data?.id) -> p.attributes.quoteTokenPriceUsd.double()
                    else -> null
                }?.takeIf { it > 0 }
            }
        return TokenSnapshot(
            address = mint,
            name = i?.name ?: t?.name,
            symbol = i?.symbol ?: t?.symbol,
            decimals = i?.decimals.int() ?: t?.decimals.int(),
            imageUrl = (i?.imageUrl ?: t?.imageUrl)?.takeIf { it.startsWith("https://") && !it.endsWith("missing.png") },
            coingeckoCoinId = i?.coingeckoCoinId ?: t?.coingeckoCoinId,
            priceUsd = t?.priceUsd.double() ?: poolPrice,
            fdvUsd = t?.fdvUsd.double(),
            marketCapUsd = t?.marketCapUsd.double(),
            volume24hUsd = t?.volumeUsd?.get("h24").double(),
            totalReserveUsd = t?.totalReserveInUsd.double(),
            gtScore = i?.gtScore.double(),
            gtVerified = i?.gtVerified,
            holdersCount = i?.holders?.count.long(),
            top10SharePct = i?.holders?.distributionPercentage?.top10.double(),
            mintAuthority = TriState.parse(i?.mintAuthority.text()),
            freezeAuthority = TriState.parse(i?.freezeAuthority.text()),
            honeypot = TriState.parse(i?.isHoneypot.text()),
            developerHoldingPct = i?.developerHoldingPercentage.double(),
            launchpad = launchpad,
            pools = poolList,
            topHolders = holders(holders),
            infoAvailable = i != null,
            marketAvailable = t != null || pools != null,
        )
    }
}
