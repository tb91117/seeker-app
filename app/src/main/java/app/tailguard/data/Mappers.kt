package app.tailguard.data

import app.tailguard.domain.Candle
import app.tailguard.domain.DexNames
import app.tailguard.domain.ExploreRow
import app.tailguard.domain.HolderSnapshot
import app.tailguard.domain.KnownAssets
import app.tailguard.domain.LaunchpadState
import app.tailguard.domain.PoolSnapshot
import app.tailguard.domain.PreScreen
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

    /** OHLCV rows (`[t, o, h, l, c, v]`, newest first) to candles; malformed rows are dropped. */
    fun candles(response: OhlcvResponse?): List<Candle> = response?.data?.attributes?.ohlcvList.orEmpty().mapNotNull { row ->
        if (row.size < 5) return@mapNotNull null
        val time = row[0].long() ?: return@mapNotNull null
        val open = row[1].double() ?: return@mapNotNull null
        val high = row[2].double() ?: return@mapNotNull null
        val low = row[3].double() ?: return@mapNotNull null
        val close = row[4].double() ?: return@mapNotNull null
        Candle(time, open, high, low, close, row.getOrNull(5).double()?.coerceAtLeast(0.0) ?: 0.0)
    }

    /**
     * A trending / new pools page to Explore rows: one row per token (the first, i.e. best-ranked, pool wins),
     * the token being the side that isn't SOL or a stablecoin. Pools of two quote assets (e.g. SOL / USDC) are
     * left out: Explore is for the long tail.
     */
    fun exploreRows(page: PoolPageResponse, nowEpochSec: Long): List<ExploreRow> {
        val tokens = page.included.filter { it.type == "token" }.associateBy { it.id }
        val dexes = page.included.filter { it.type == "dex" }.associateBy { it.id }
        val seen = HashSet<String>()
        return page.data.mapIndexedNotNull { index, dto ->
            val pool = pool(dto) ?: return@mapIndexedNotNull null
            val base = pool.baseTokenAddress
            val quote = pool.quoteTokenAddress
            val tokenIsBase = base != null && !KnownAssets.isQuoteAsset(base)
            val token = (if (tokenIsBase) base else quote)?.takeUnless { KnownAssets.isQuoteAsset(it) } ?: return@mapIndexedNotNull null
            if (!seen.add(token)) return@mapIndexedNotNull null
            val other = if (tokenIsBase) quote else base
            val info = tokens[dto.relationships?.let { if (tokenIsBase) it.baseToken else it.quoteToken }?.data?.id]?.attributes
            val otherInfo = tokens[dto.relationships?.let { if (tokenIsBase) it.quoteToken else it.baseToken }?.data?.id]?.attributes
            val a = dto.attributes
            ExploreRow(
                rank = index + 1,
                tokenAddress = token,
                symbol = info?.symbol?.takeIf { it.isNotBlank() }
                    ?: (if (tokenIsBase) pool.name.substringBefore(" / ") else pool.name.substringAfter(" / ", "")).trim().ifBlank { "${token.take(4)}…" },
                name = info?.name?.takeIf { it.isNotBlank() },
                quoteSymbol = otherInfo?.symbol ?: other?.let { "${it.take(4)}…" },
                dexName = dexes[dto.relationships?.dex?.data?.id]?.attributes?.name ?: DexNames.display(pool.dexId),
                priceUsd = (if (tokenIsBase) a.baseTokenPriceUsd else a.quoteTokenPriceUsd).double()?.takeIf { it > 0 },
                // GeckoTerminal's pool FDV and price change describe the base token only.
                fdvUsd = if (tokenIsBase) a.fdvUsd.double() else null,
                change24hPct = if (tokenIsBase) pool.priceChange24hPct else null,
                pool = pool,
                preScreen = PreScreen.assess(pool, token, nowEpochSec),
            )
        }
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
