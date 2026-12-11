package app.tailguard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.tailguard.domain.Money
import app.tailguard.domain.WatchItem
import app.tailguard.domain.WatchRules
import app.tailguard.domain.WidgetModel

/** Alert rules for one token: two thresholds and two risk switches. */
@Composable
fun WatchRulesDialog(
    symbol: String,
    current: WatchRules?,
    onSave: (WatchRules) -> Unit,
    onUnwatch: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val start = current ?: WatchRules()
    var priceOn by rememberSaveable { mutableStateOf(start.priceMovePct != null) }
    var price by rememberSaveable { mutableStateOf(pctText(start.priceMovePct ?: WatchRules.DEFAULT_PRICE_MOVE_PCT)) }
    var liquidityOn by rememberSaveable { mutableStateOf(start.liquidityDropPct != null) }
    var liquidity by rememberSaveable { mutableStateOf(pctText(start.liquidityDropPct ?: WatchRules.DEFAULT_LIQUIDITY_DROP_PCT)) }
    var risk by rememberSaveable { mutableStateOf(start.riskWorsens) }
    var sells by rememberSaveable { mutableStateOf(start.sellPressure) }

    val priceValue = price.toDoubleOrNull()?.takeIf { it > 0 && it <= 1000 }
    val liquidityValue = liquidity.toDoubleOrNull()?.takeIf { it > 0 && it < 100 }
    val valid = (!priceOn || priceValue != null) && (!liquidityOn || liquidityValue != null) && (priceOn || liquidityOn || risk || sells)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (current == null) "Watch $symbol" else "Alerts for $symbol") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                RuleRow("Price moves up or down by", priceOn, { priceOn = it }) {
                    PercentField(price, { price = it }, enabled = priceOn, isError = priceOn && priceValue == null)
                }
                RuleRow("Liquidity falls by", liquidityOn, { liquidityOn = it }) {
                    PercentField(liquidity, { liquidity = it }, enabled = liquidityOn, isError = liquidityOn && liquidityValue == null)
                }
                RuleRow("Risk gets worse", risk, { risk = it })
                Text(
                    "The verdict worsens, or a check turns red: top-10 holders, mint or freeze authority, developer holding, a sell block.",
                    style = MaterialTheme.typography.bodySmall,
                )
                RuleRow("Sell pressure", sells, { sells = it })
                Text("Sellers outnumber buyers 2 to 1 over 24 hours.", style = MaterialTheme.typography.bodySmall)
                HorizontalDivider()
                Text(
                    "Checked in the background every 15 minutes or more (Android may delay it), using CoinGecko data. " +
                        "Each alert fires once per change.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (onUnwatch != null) {
                    TextButton(onClick = onUnwatch) { Text("Stop watching $symbol") }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = valid,
                onClick = {
                    onSave(
                        WatchRules(
                            priceMovePct = if (priceOn) priceValue else null,
                            liquidityDropPct = if (liquidityOn) liquidityValue else null,
                            riskWorsens = risk,
                            sellPressure = sells,
                        ),
                    )
                },
            ) { Text(if (current == null) "Watch" else "Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun RuleRow(label: String, checked: Boolean, onChecked: (Boolean) -> Unit, field: (@Composable () -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Switch(checked = checked, onCheckedChange = onChecked)
        Text(label, Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
        field?.invoke()
    }
}

@Composable
private fun PercentField(value: String, onChange: (String) -> Unit, enabled: Boolean, isError: Boolean) {
    OutlinedTextField(
        value = value,
        onValueChange = { text -> onChange(text.filter { it.isDigit() || it == '.' }.take(5)) },
        enabled = enabled,
        isError = isError,
        singleLine = true,
        suffix = { Text("%") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.width(92.dp),
    )
}

private fun pctText(value: Double): String = if (value % 1.0 == 0.0) value.toInt().toString() else value.toString()

/** The watchlist on the home screen. */
@Composable
fun WatchlistCard(
    state: WatchUiState,
    nowMs: Long,
    onOpen: (String) -> Unit,
    onRemove: (String) -> Unit,
    onCheckNow: () -> Unit,
    onTestAlert: () -> Unit,
    onAllowNotifications: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Watchlist", Modifier.weight(1f))
                if (state.items.isNotEmpty()) {
                    OutlinedButton(onClick = onCheckNow, enabled = !state.checking) { Text(if (state.checking) "Checking…" else "Check now") }
                }
            }
            if (state.items.isEmpty()) {
                Text(
                    "Open any token's risk card and tap Watch. Tailguard alerts you when its price or liquidity moves, " +
                        "or when its risk gets worse.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            state.items.forEach { item -> WatchRow(item, nowMs, onOpen, onRemove) }
            state.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium) }
            if (state.items.isNotEmpty()) {
                Text(
                    "Background checks every 15 minutes or more while the phone is online; Android may delay them. Source: CoinGecko API.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!state.notificationsAllowed) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Notifications are off: alerts show only here and on the widget.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = onAllowNotifications) { Text("Allow") }
                    }
                }
                TextButton(onClick = onTestAlert) { Text("Send a test alert") }
            }
        }
    }
}

@Composable
private fun WatchRow(item: WatchItem, nowMs: Long, onOpen: (String) -> Unit, onRemove: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(item.symbol, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            item.last.priceUsd?.let { Text("$" + Money.price(it), style = MaterialTheme.typography.bodyMedium) }
            item.last.verdict?.let { verdict ->
                Surface(color = verdictColor(verdict), contentColor = Color.White, shape = RoundedCornerShape(6.dp)) {
                    Text(verdict.label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp))
                }
            }
        }
        val status = buildString {
            item.last.change24hPct?.let { append("24h ").append(if (it >= 0) "+" else "−").append(Money.pct(kotlin.math.abs(it))).append(" · ") }
            when {
                item.lastError != null -> append("last check failed: ${item.lastError}")
                item.lastAlert != null -> append("${item.lastAlert} (${WidgetModel.ago(item.lastAlertMs, nowMs)})")
                item.lastCheckMs > 0 -> append("no alerts · checked ${WidgetModel.ago(item.lastCheckMs, nowMs)}")
                else -> append("not checked yet")
            }
        }
        Text(status, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { onOpen(item.mint) }, modifier = Modifier.semantics { contentDescription = "Risk card for ${item.symbol}" }) { Text("Risk card") }
            TextButton(onClick = { onRemove(item.mint) }, modifier = Modifier.semantics { contentDescription = "Stop watching ${item.symbol}" }) { Text("Remove") }
        }
    }
}

/** One-tap ways to put Tailguard outside the app: the home-screen widget and the Quick Settings tile. */
@Composable
fun ShortcutsCard(
    canPinWidget: Boolean,
    canAddTile: Boolean,
    onAddWidget: () -> Unit,
    onAddTile: () -> Unit,
    message: String?,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("Phone shortcuts")
            Text(
                "Home-screen widget: what your wallet would sell for now, its riskiest holding and the latest alert.",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (canPinWidget) OutlinedButton(onClick = onAddWidget) { Text("Add the widget") }
            else Text("Add it from your home screen's widget list (Tailguard X-ray).", style = MaterialTheme.typography.bodySmall)
            Text(
                "Quick Settings tile \"Scan copied\": copy an address or link anywhere, pull down the shade, tap the tile.",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (canAddTile) OutlinedButton(onClick = onAddTile) { Text("Add the tile") }
            else Text("Add it by editing your Quick Settings panel.", style = MaterialTheme.typography.bodySmall)
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium) }
        }
    }
}
