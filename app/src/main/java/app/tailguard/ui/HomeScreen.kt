package app.tailguard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.tailguard.WalletUiState
import app.tailguard.domain.KnownAssets
import app.tailguard.domain.TargetParser
import kotlinx.coroutines.launch

/** Tokens anyone can try without a wallet (public mint addresses). */
val SAMPLE_TOKENS = listOf(
    "SKR" to "SKRbvo6Gf7GondiT3BbTfuRDPqLWei4j2Qy2NPGZhW3",
    "BONK" to "DezXAZ8z7PnrnRJjz3wXBoRgixCa6xjnB7YaB1pPB263",
    "JUP" to "JUPyiwrYJFskUPiHa7hkeR8VUtAeFoSYbKedZNsDvCN",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    wallet: WalletUiState,
    scan: ScanUiState,
    skr: SkrUiState,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onForgetWallet: () -> Unit,
    onRetrySgt: () -> Unit,
    onOpenXray: (address: String, sample: Boolean) -> Unit,
    onRetrySkr: () -> Unit,
    onInputChange: (String) -> Unit,
    onSubmit: (String) -> Unit,
    onScanAddress: (String) -> Unit,
    onScanQr: () -> Unit,
    watch: WatchUiState,
    onCheckNow: () -> Unit,
    onUnwatch: (String) -> Unit,
    onTestAlert: () -> Unit,
    onAllowNotifications: () -> Unit,
    canPinWidget: Boolean,
    canAddTile: Boolean,
    onAddWidget: () -> Unit,
    onAddTile: () -> Unit,
    shortcutMessage: String?,
    onOpenExplore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SectionTitle("Tailguard", style = MaterialTheme.typography.headlineMedium.copy(color = MaterialTheme.colorScheme.primary))
        Text(
            "The price on screen isn't what you can sell for. X-ray your wallet, or scan a Solana token before you buy.",
            style = MaterialTheme.typography.bodyMedium,
        )

        WalletCard(
            wallet = wallet,
            onSignIn = onSignIn,
            onSignOut = onSignOut,
            onForgetWallet = onForgetWallet,
            onRetrySgt = onRetrySgt,
            onOpenXray = onOpenXray,
        )

        SkrCard(skr = skr, onOpen = { onScanAddress(KnownAssets.SKR) }, onRetry = onRetrySkr)

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionTitle("Scan a token")
                OutlinedTextField(
                    value = scan.input,
                    onValueChange = onInputChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Mint address or link") },
                    placeholder = { Text("Paste from GeckoTerminal, DexScreener, pump.fun…") },
                    singleLine = true,
                    isError = scan.inputError != null,
                    supportingText = scan.inputError?.let { { Text(it) } },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSubmit(scan.input) }),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = {
                        scope.launch {
                            val text = clipboard.getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }
                                ?.getItemAt(0)?.coerceToText(context)?.toString()
                            if (text.isNullOrBlank()) onInputChange("") else onSubmit(text)
                        }
                    }) { Text("Paste & scan") }
                    OutlinedButton(onClick = onScanQr) { Text("Scan QR") }
                    Button(onClick = { onSubmit(scan.input) }, enabled = scan.input.isNotBlank()) { Text("Scan") }
                }
                Text("Or share a token link to Tailguard from any app, or tap the \"Scan copied\" Quick Settings tile.", style = MaterialTheme.typography.bodySmall)
                Text("Try one:", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SAMPLE_TOKENS.forEach { (symbol, mint) ->
                        AssistChip(onClick = { onScanAddress(mint) }, label = { Text(symbol) })
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle("Explore")
                Text(
                    "Trending and brand-new Solana pools, each pre-screened for red flags: pool age, liquidity and one-sided trading.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedButton(onClick = onOpenExplore) { Text("Explore pools") }
            }
        }

        WatchlistCard(
            state = watch,
            nowMs = System.currentTimeMillis(),
            onOpen = onScanAddress,
            onRemove = onUnwatch,
            onCheckNow = onCheckNow,
            onTestAlert = onTestAlert,
            onAllowNotifications = onAllowNotifications,
        )

        if (scan.recent.isNotEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle("Recent scans")
                    scan.recent.forEach { recent ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                "${recent.symbol}  ·  ${recent.verdict}",
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            OutlinedButton(
                                onClick = { onScanAddress(recent.address) },
                                modifier = Modifier.semantics { contentDescription = "Open the risk card for ${recent.symbol}" },
                            ) { Text("Open") }
                        }
                    }
                }
            }
        }

        ShortcutsCard(
            canPinWidget = canPinWidget,
            canAddTile = canAddTile,
            onAddWidget = onAddWidget,
            onAddTile = onAddTile,
            message = shortcutMessage,
        )

        AboutCard()
    }
}

/** Opens [address] as a token card: used by the sample and recent-scan buttons. */
fun tokenTarget(address: String) = TargetParser.Target(address, TargetParser.Kind.TOKEN, "app")
