package app.tailguard.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.tailguard.data.TokenLoad
import androidx.core.content.ContextCompat
import app.tailguard.domain.ChartRange
import app.tailguard.domain.DexNames
import app.tailguard.domain.ExitEstimator
import app.tailguard.domain.Jupiter
import app.tailguard.domain.Money
import app.tailguard.domain.RiskEngine
import app.tailguard.domain.TokenSnapshot
import app.tailguard.domain.WatchItem
import app.tailguard.domain.WatchRules
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

// Fills that carry white text (verdict banner, check chips): each has at least 4.5:1 contrast with white.
private val RiskRed = Color(0xFFB3261E)
private val RiskAmber = Color(0xFF8A5300)
private val RiskGreen = Color(0xFF1B7F3B)
private val RiskGrey = Color(0xFF5F6368)

/** Coloured text on the card surface: the dark fills on a light theme, light tints on a dark theme. */
@Composable
private fun impactColor(impactPct: Double): Color {
    val dark = isSystemInDarkTheme()
    return when {
        impactPct >= 10 -> if (dark) Color(0xFFFFB4AB) else RiskRed
        impactPct >= 2 -> if (dark) Color(0xFFFFB951) else RiskAmber
        else -> if (dark) Color(0xFF7DDB9A) else RiskGreen
    }
}

fun verdictColor(verdict: RiskEngine.Verdict): Color = when (verdict) {
    RiskEngine.Verdict.HIGH_RISK -> RiskRed
    RiskEngine.Verdict.CAUTION -> RiskAmber
    RiskEngine.Verdict.LOWER_RISK -> RiskGreen
    RiskEngine.Verdict.NOT_ENOUGH_DATA -> RiskGrey
}

private fun levelColor(level: RiskEngine.Level): Color = when (level) {
    RiskEngine.Level.BAD -> RiskRed
    RiskEngine.Level.WARN -> RiskAmber
    RiskEngine.Level.GOOD -> RiskGreen
    RiskEngine.Level.INFO -> Color(0xFF1A73E8)
    RiskEngine.Level.UNKNOWN -> RiskGrey
}

private fun levelLabel(level: RiskEngine.Level): String = when (level) {
    RiskEngine.Level.BAD -> "RISK"
    RiskEngine.Level.WARN -> "WARN"
    RiskEngine.Level.GOOD -> "OK"
    RiskEngine.Level.INFO -> "INFO"
    RiskEngine.Level.UNKNOWN -> "?"
}

private const val COINGECKO_URL = "https://www.coingecko.com/en/api"
private fun geckoTerminalUrl(mint: String) = "https://www.geckoterminal.com/solana/tokens/$mint"

@Composable
fun RiskCardScreen(
    card: CardState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    watchItems: List<WatchItem>,
    onWatch: (TokenLoad, RiskEngine.Report, WatchRules) -> Unit,
    onUnwatch: (String) -> Unit,
    chart: ChartState,
    chartRange: ChartRange,
    onChartRange: (ChartRange) -> Unit,
    onChartRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        ScreenTopBar(
            title = null,
            onBack = onBack,
            actionLabel = if (card is CardState.Loaded || card is CardState.Failed) "Refresh" else null,
            onAction = onRetry,
        )
        when (card) {
            CardState.Idle -> Unit
            is CardState.Loading -> LoadingState("Checking ${short(card.target.address)}…")
            is CardState.Failed -> MessageState(
                title = if (card.notFound) "Not found" else "Couldn't load",
                message = if (card.notFound) {
                    "${card.message} Check that it is a Solana token mint or pool address, or a link to one."
                } else {
                    card.message
                },
                actionLabel = "Try again",
                onAction = onRetry,
                footer = "Address: ${card.target.address}",
            )
            is CardState.Loaded -> LoadedCard(
                load = card.load,
                report = card.report,
                nowEpochSec = card.nowEpochSec,
                watch = watchItems.firstOrNull { it.mint == card.load.snapshot.address },
                onWatch = onWatch,
                onUnwatch = onUnwatch,
                chart = chart,
                chartRange = chartRange,
                onChartRange = onChartRange,
                onChartRetry = onChartRetry,
            )
        }
    }
}

@Composable
private fun LoadedCard(
    load: TokenLoad,
    report: RiskEngine.Report,
    nowEpochSec: Long,
    watch: WatchItem?,
    onWatch: (TokenLoad, RiskEngine.Report, WatchRules) -> Unit,
    onUnwatch: (String) -> Unit,
    chart: ChartState,
    chartRange: ChartRange,
    onChartRange: (ChartRange) -> Unit,
    onChartRetry: () -> Unit,
) {
    val token = load.snapshot
    val uriHandler = LocalUriHandler.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Header(token)
        if (load.resolvedFromPool != null) {
            Text("Opened from pool ${short(load.resolvedFromPool)}.", style = MaterialTheme.typography.bodySmall)
        }
        VerdictBanner(report)
        WatchAndSell(load, report, watch, onWatch, onUnwatch)
        ExitSection(token)
        PriceChartCard(state = chart, range = chartRange, onRange = onChartRange, onRetry = onChartRetry)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionTitle("Checks")
                report.signals.forEach { SignalRow(it) }
                SourceLine()
            }
        }
        MarketSection(token, nowEpochSec)
        if (load.missing.isNotEmpty() || load.stale) {
            Text(
                buildString {
                    if (load.stale) append("Offline: showing saved data. ")
                    if (load.missing.isNotEmpty()) append("Not loaded: ${load.missing.joinToString()}. Those checks show as unknown.")
                },
                style = MaterialTheme.typography.bodySmall,
            )
        }
        HorizontalDivider()
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Data provided by CoinGecko", style = MaterialTheme.typography.labelLarge)
            Text(
                "Prices, pools, token security and holder data: CoinGecko API (on-chain data from GeckoTerminal). " +
                    "Updated ${utcTime(load.fetchedAtMs)} UTC. Risk verdicts and exit values are Tailguard's estimates, not advice.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { uriHandler.openUri(COINGECKO_URL) }) { Text("CoinGecko API") }
                TextButton(onClick = { uriHandler.openUri(geckoTerminalUrl(token.address)) }) { Text("View on GeckoTerminal") }
            }
        }
        Spacer(Modifier.padding(8.dp))
    }
}

/** Watch (alert rules) and a link to sell on Jupiter. */
@Composable
private fun WatchAndSell(
    load: TokenLoad,
    report: RiskEngine.Report,
    watch: WatchItem?,
    onWatch: (TokenLoad, RiskEngine.Report, WatchRules) -> Unit,
    onUnwatch: (String) -> Unit,
) {
    val token = load.snapshot
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    var dialog by rememberSaveable(token.address) { mutableStateOf(false) }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { dialog = true }) { Text(if (watch == null) "Watch" else "Watching · Edit") }
            OutlinedButton(onClick = { uriHandler.openUri(Jupiter.sellUrl(token.address)) }) { Text("Sell on Jupiter") }
        }
        Text(
            if (watch == null) "Watch: get an alert when the price, liquidity or risk changes. Jupiter opens in your browser or wallet app; Tailguard never signs a swap."
            else "Watched since ${utcDateTime(watch.addedAtMs)} UTC. Jupiter opens in your browser or wallet app; Tailguard never signs a swap.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    if (dialog) {
        WatchRulesDialog(
            symbol = token.displaySymbol,
            current = watch?.rules,
            onSave = { rules ->
                dialog = false
                onWatch(load, report, rules)
                if (Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            },
            onUnwatch = watch?.let { item -> { dialog = false; onUnwatch(item.mint) } },
            onDismiss = { dialog = false },
        )
    }
}

@Composable
private fun Header(token: TokenSnapshot) {
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            Modifier.size(48.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(token.displaySymbol.take(1).uppercase(), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Column(Modifier.weight(1f)) {
            Text(token.displayName, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${token.symbol ?: "?"} · ${short(token.address)}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                token.priceUsd?.let { "$" + Money.price(it) } ?: "Price unknown",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
        TextButton(onClick = { clipboard.setText(AnnotatedString(token.address)) }) { Text("Copy") }
    }
}

@Composable
private fun VerdictBanner(report: RiskEngine.Report) {
    val color = verdictColor(report.verdict)
    Surface(color = color, contentColor = Color.White, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(report.verdict.label, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            // The banner already names the verdict, so drop the "Caution: " style prefix here.
            Text(report.headline.removePrefix("${report.verdict.label}: ").replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodyLarge)
            Text(
                "Risk points ${report.score} · ${report.unknownCount} unknown" +
                    " · Tailguard estimate from CoinGecko data",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

private fun levelSpoken(level: RiskEngine.Level): String = when (level) {
    RiskEngine.Level.BAD -> "Risk"
    RiskEngine.Level.WARN -> "Warning"
    RiskEngine.Level.GOOD -> "OK"
    RiskEngine.Level.INFO -> "Note"
    RiskEngine.Level.UNKNOWN -> "Unknown"
}

@Composable
private fun SignalRow(signal: RiskEngine.Signal) {
    // One TalkBack stop per check: "Warning. Mint authority on. Someone can create more tokens…"
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
        modifier = Modifier.semantics(mergeDescendants = true) {},
    ) {
        Surface(color = levelColor(signal.level), contentColor = Color.White, shape = RoundedCornerShape(6.dp)) {
            Text(
                levelLabel(signal.level),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.widthIn(min = 44.dp).padding(horizontal = 4.dp, vertical = 4.dp)
                    .semantics { contentDescription = levelSpoken(signal.level) },
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
        Column(Modifier.weight(1f)) {
            Text(signal.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(signal.detail, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ExitSection(token: TokenSnapshot) {
    var custom by rememberSaveable(token.address) { mutableStateOf("") }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("If you sold now (estimate)")
            when (val probe = ExitEstimator.estimate(token, 1000.0)) {
                ExitEstimator.DeepAsset -> Text(
                    "A major asset with deep liquidity across many pools and venues: everyday amounts sell at about the screen price.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                is ExitEstimator.NoLiquidity -> Text(
                    "No pool pairs this token with SOL, a major stablecoin or wrapped BTC, so there is no honest exit estimate. Selling may be hard.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                is ExitEstimator.Estimate -> {
                    listOf(100.0, 1_000.0, 10_000.0).forEach { amount -> ExitRow(token, amount) }
                    OutlinedTextField(
                        value = custom,
                        onValueChange = { value -> custom = value.filter { it.isDigit() || it == '.' }.take(12) },
                        label = { Text("Your amount in USD") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    custom.toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() }?.let { ExitRow(token, it) }
                    ExitEstimator.maxSellWithin(token, 5.0)?.let {
                        Text("Largest sale within 5% price impact: about ${Money.usdCompact(it)}.", style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(
                        "Model: constant-product pools against SOL, stablecoins or BTC, ${probe.poolsUsed} pool${if (probe.poolsUsed == 1) "" else "s"}, " +
                            "depth ${Money.usdCompact(probe.depthUsd)}. Confidence ${probe.confidence.name.lowercase()}. " +
                            probe.notes.joinToString(" "),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            SourceLine()
        }
    }
}

@Composable
private fun ExitRow(token: TokenSnapshot, amount: Double) {
    val result = ExitEstimator.estimate(token, amount) as? ExitEstimator.Estimate ?: return
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Sell ${Money.usdCompact(amount)}", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Text("≈ ${Money.usdCompact(result.receiveUsd)}", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
        Text(
            if (result.impactPct < 0.1) "  <0.1%" else "  −${Money.pct(result.impactPct)}",
            style = MaterialTheme.typography.bodyMedium,
            color = impactColor(result.impactPct),
        )
    }
}

@Composable
private fun MarketSection(token: TokenSnapshot, nowEpochSec: Long) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SectionTitle("Market")
            KeyValue("FDV", token.fdvUsd?.let(Money::usdCompact))
            KeyValue("Market cap", token.marketCapUsd?.let(Money::usdCompact))
            KeyValue("Token reserve in pools", token.totalReserveUsd?.let(Money::usdCompact))
            KeyValue("24h volume", token.volume24hUsd?.let(Money::usdCompact))
            KeyValue("Holders", token.holdersCount?.let { "%,d".format(java.util.Locale.US, it) })
            val pools = token.pools.sortedByDescending { it.reserveUsd ?: 0.0 }.take(4)
            if (pools.isNotEmpty()) {
                Text("Top pools", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                pools.forEach { pool ->
                    val age = pool.createdAtEpochSec?.let { RiskEngine.formatAge((nowEpochSec - it).coerceAtLeast(0)) } ?: "age unknown"
                    Text(
                        "${pool.name} · ${DexNames.display(pool.dexId) ?: "dex?"} · ${pool.reserveUsd?.let(Money::usdCompact) ?: "liquidity unknown"} · $age",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            SourceLine()
        }
    }
}

@Composable
private fun KeyValue(key: String, value: String?) {
    Row(Modifier.fillMaxWidth()) {
        Text(key, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(value ?: "unknown", style = MaterialTheme.typography.bodyMedium, fontWeight = if (value == null) FontWeight.Normal else FontWeight.Medium)
    }
}

/** The attribution next to each data block (CoinGecko attribution guide: credit wherever the data is shown). */
@Composable
private fun SourceLine() {
    Text("Source: CoinGecko API · GeckoTerminal", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun short(address: String) = if (address.length > 10) "${address.take(4)}…${address.takeLast(4)}" else address

private fun utcDateTime(epochMs: Long): String =
    DateTimeFormatter.ofPattern("MMM d HH:mm", java.util.Locale.US).withZone(ZoneOffset.UTC).format(Instant.ofEpochMilli(epochMs))

private fun utcTime(epochMs: Long): String =
    DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneOffset.UTC).format(Instant.ofEpochMilli(epochMs))
