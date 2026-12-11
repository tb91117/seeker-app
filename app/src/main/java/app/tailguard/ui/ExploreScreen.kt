package app.tailguard.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.tailguard.domain.ExploreList
import app.tailguard.domain.ExploreRow
import app.tailguard.domain.Money
import app.tailguard.domain.PreScreen
import app.tailguard.domain.RiskEngine
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Pre-screen pill fills; each carries white text at 4.5:1 or more. Never green: a pool-only check can't clear a token. */
private fun preScreenColor(level: PreScreen.Level): Color = when (level) {
    PreScreen.Level.RED_FLAGS -> Color(0xFFB3261E)
    PreScreen.Level.CAUTION -> Color(0xFF8A5300)
    PreScreen.Level.NO_POOL_FLAGS -> Color(0xFF475569)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExploreScreen(
    state: ExploreUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onSelect: (ExploreList) -> Unit,
    onOpenToken: (mint: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        ScreenTopBar("Explore", onBack, "Refresh", onRefresh, actionEnabled = state.current !is ExploreListState.Loading)
        PrimaryTabRow(selectedTabIndex = state.list.ordinal) {
            ExploreList.entries.forEach { list ->
                Tab(selected = list == state.list, onClick = { onSelect(list) }, text = { Text(list.label) })
            }
        }
        when (val current = state.current) {
            ExploreListState.Loading -> LoadingState("Loading ${state.list.label.lowercase()}…")
            is ExploreListState.Failed -> MessageState(
                title = "Couldn't load the list",
                message = current.message,
                actionLabel = "Try again",
                onAction = onRefresh,
            )
            is ExploreListState.Loaded -> ExploreListContent(current, onOpenToken)
        }
    }
}

@Composable
private fun ExploreListContent(state: ExploreListState.Loaded, onOpenToken: (String) -> Unit) {
    val page = state.page
    val nowSec = page.fetchedAtMs / 1000
    val uriHandler = LocalUriHandler.current
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(page.list.description, style = MaterialTheme.typography.bodyMedium)
                Text(
                    "The pre-screen reads only each pool's age, liquidity and 24 h trades. Tap a token for the full risk card " +
                        "(mint and freeze authority, holders, honeypot check, exit estimate).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (page.rows.isEmpty()) {
            item {
                MessageState(
                    title = "Nothing to show right now",
                    message = "CoinGecko returned no Solana pools for this list. Try Refresh in a minute.",
                )
            }
        }
        itemsIndexed(page.rows, key = { _, row -> row.tokenAddress }) { index, row ->
            if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            ExploreRowItem(row, nowSec, onOpenToken)
        }
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                HorizontalDivider(Modifier.padding(bottom = 8.dp))
                Text("Data provided by CoinGecko", style = MaterialTheme.typography.labelLarge)
                Text(
                    "${page.list.label} pools: CoinGecko API (on-chain data from GeckoTerminal). Updated ${utc(page.fetchedAtMs)} UTC" +
                        (if (page.stale) " (offline: saved data)." else ".") +
                        " Pre-screen labels are Tailguard's estimates from pool data, not advice.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { uriHandler.openUri("https://www.coingecko.com/en/api") }) { Text("CoinGecko API") }
                    TextButton(onClick = { uriHandler.openUri("https://www.geckoterminal.com/solana/pools") }) { Text("GeckoTerminal") }
                }
            }
        }
    }
}

@Composable
private fun ExploreRowItem(row: ExploreRow, nowSec: Long, onOpenToken: (String) -> Unit) {
    val pool = row.pool
    val age = pool.createdAtEpochSec?.let { RiskEngine.formatAge((nowSec - it).coerceAtLeast(0)) + " old" }
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "open the risk card") { onOpenToken(row.tokenAddress) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${row.rank}.",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.widthIn(min = 28.dp),
            )
            Text(
                row.symbol,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(row.priceUsd?.let { "$" + Money.price(it) } ?: "price unknown", style = MaterialTheme.typography.bodyLarge)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                listOfNotNull(
                    row.name?.takeIf { !it.equals(row.symbol, ignoreCase = true) },
                    row.quoteSymbol?.let { "${row.symbol} / $it" },
                    row.dexName,
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            row.change24hPct?.let {
                Spacer(Modifier.widthIn(min = 8.dp))
                Text(signedPct(it) + " 24h", style = MaterialTheme.typography.bodySmall, color = if (isFlat(it)) MaterialTheme.colorScheme.onSurfaceVariant else trendColor(good = it >= 0), fontWeight = FontWeight.Medium)
            }
        }
        Text(
            listOfNotNull(
                pool.reserveUsd?.let { "Liquidity ${Money.usdCompact(it)}" } ?: "Liquidity unknown",
                pool.volume24hUsd?.let { "24h vol ${Money.usdCompact(it)}" },
                age,
                row.fdvUsd?.let { "FDV ${Money.usdCompact(it)}" },
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(color = preScreenColor(row.preScreen.level), contentColor = Color.White, shape = RoundedCornerShape(6.dp)) {
                Text(row.preScreen.level.label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp), maxLines = 1)
            }
            Text(
                row.preScreen.warnings.take(2).joinToString(" · ") { it.text }.ifEmpty { "Pool age, liquidity and trading show no red flag" },
                style = MaterialTheme.typography.bodySmall,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

private val UTC_TIME = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneOffset.UTC)
private fun utc(epochMs: Long): String = UTC_TIME.format(Instant.ofEpochMilli(epochMs))
