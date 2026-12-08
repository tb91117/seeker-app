package app.tailguard.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.tailguard.SgtState
import app.tailguard.WalletUiState
import app.tailguard.domain.Money
import app.tailguard.domain.SampleWallet
import app.tailguard.domain.WalletXray
import com.solanamobile.seekerconnect.compose.SeekerConnectButton
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private val Green = Color(0xFF1B7F3B)
private val Grey = Color(0xFF5F6368)
private val Blue = Color(0xFF1A73E8)

private fun shortAddress(address: String) = if (address.length > 10) "${address.take(4)}…${address.takeLast(4)}" else address

private fun hhmm(epochMs: Long): String =
    DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneOffset.UTC).format(Instant.ofEpochMilli(epochMs))

@Composable
private fun ExitColor(impactPct: Double): Color {
    val dark = isSystemInDarkTheme()
    return when {
        impactPct >= 10 -> if (dark) Color(0xFFFFB4AB) else Color(0xFFB3261E)
        impactPct >= 2 -> if (dark) Color(0xFFFFB951) else Color(0xFF8A5300)
        else -> if (dark) Color(0xFF7DDB9A) else Green
    }
}

@Composable
private fun Source() {
    Text("Source: CoinGecko API · GeckoTerminal", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Pill(text: String, color: Color, modifier: Modifier = Modifier) {
    Surface(color = color, contentColor = Color.White, shape = RoundedCornerShape(6.dp), modifier = modifier) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            maxLines = 1,
        )
    }
}

/** Home: sign in with the wallet (SIWS, checked by the backend), the Seeker badge and the X-ray entry points. */
@Composable
fun WalletCard(
    wallet: WalletUiState,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onForgetWallet: () -> Unit,
    onRetrySgt: () -> Unit,
    onOpenXray: (address: String, sample: Boolean) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Wallet X-ray", style = MaterialTheme.typography.titleMedium)
            val session = wallet.session
            if (session == null) {
                Text(
                    "Sign in with your wallet to see what your tokens would really sell for. Tailguard asks the wallet to sign " +
                        "a sign-in message only: no transaction, no fees, no funds move.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    SeekerConnectButton(onClick = onSignIn, enabled = !wallet.isLoading)
                }
                if (wallet.isLoading) Text("Waiting for the wallet…", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { onOpenXray(SampleWallet.ADDRESS, true) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Try a sample wallet (public address)")
                }
                wallet.address?.let { connected ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Wallet ${shortAddress(connected)} connected, not signed in.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = onForgetWallet, enabled = !wallet.isLoading) { Text("Disconnect") }
                    }
                }
            } else {
                Text("Signed in: ${shortAddress(session.address)}", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text("The Tailguard server verified your wallet's sign-in signature.", style = MaterialTheme.typography.bodySmall)
                SgtRow(wallet.sgt, onRetrySgt)
                Button(onClick = { onOpenXray(session.address, false) }, modifier = Modifier.fillMaxWidth()) { Text("X-ray my wallet") }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onOpenXray(SampleWallet.ADDRESS, true) }) { Text("Sample wallet") }
                    TextButton(onClick = onSignOut, enabled = !wallet.isLoading) { Text("Sign out") }
                }
            }
            wallet.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun SgtRow(sgt: SgtState, onRetry: () -> Unit) {
    when (sgt) {
        SgtState.NotChecked -> Unit
        SgtState.Checking -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(Modifier.width(16.dp), strokeWidth = 2.dp)
            Text("Checking for a Seeker Genesis Token…", style = MaterialTheme.typography.bodySmall)
        }
        is SgtState.Found -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Seeker verified", Green, Modifier.semantics { contentDescription = "Seeker verified badge" })
            Text("Seeker Genesis Token found in this wallet (checked on the server).", style = MaterialTheme.typography.bodySmall)
        }
        SgtState.NotFound -> Text(
            "No Seeker Genesis Token in this wallet (checked on the server). Each Seeker phone's own wallet holds one; " +
                "an emulator or another wallet can't, so there is no Seeker badge here.",
            style = MaterialTheme.typography.bodySmall,
        )
        is SgtState.Failed -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Couldn't check for a Seeker Genesis Token: ${sgt.message}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onRetry) { Text("Retry") }
        }
    }
}

/** Home: the SKR (Seeker) card with price, liquidity and the signed-in wallet's SKR. */
@Composable
fun SkrCard(skr: SkrUiState, onOpen: () -> Unit, onRetry: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("SKR · Seeker", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = onOpen) { Text("Risk card") }
            }
            val market = skr.market
            when {
                market != null -> {
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("$" + Money.price(market.priceUsd), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                        market.change24hPct?.let {
                            Text(
                                (if (it >= 0) "+" else "") + Money.pct(it) + " 24h",
                                style = MaterialTheme.typography.bodyMedium,
                                color = ExitColor(if (it >= 0) 0.0 else 10.0),
                            )
                        }
                    }
                    Text(
                        listOfNotNull(
                            market.marketCapUsd?.let { "Market cap ${Money.usdCompact(it)}" },
                            market.totalReserveUsd?.let { "In pools ${Money.usdCompact(it)}" },
                            market.volume24hUsd?.let { "24h volume ${Money.usdCompact(it)}" },
                        ).joinToString(" · ").ifEmpty { "Market data unknown" },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "Updated ${hhmm(market.fetchedAtMs)} UTC" + if (market.stale) " (offline: saved data)" else "",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                skr.loading -> Text("Loading SKR price…", style = MaterialTheme.typography.bodyMedium)
                else -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("SKR price not loaded: ${skr.error ?: "unknown error"}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onRetry) { Text("Retry") }
                }
            }
            Text(
                when (val own = skr.own) {
                    OwnSkr.SignedOut -> "Sign in to see your SKR."
                    OwnSkr.Loading -> "Checking your SKR…"
                    is OwnSkr.Holds -> "Your SKR: " + (own.holding.balance?.let { "%,.2f".format(java.util.Locale.US, it) } ?: "?") +
                        (own.holding.valueUsd?.let { " (${Money.usdCompact(it)})" } ?: "") + " in this wallet; staked SKR isn't included."
                    is OwnSkr.None -> if (own.partial) "No SKR among this wallet's 50 largest holdings." else "This wallet holds no SKR."
                    is OwnSkr.Failed -> "Your SKR: not loaded (${own.message})."
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            Source()
        }
    }
}

/** Wallet X-ray: screen value next to an estimated exit value for every holding, with risk chips. */
@Composable
fun XrayScreen(
    state: XrayState,
    signedIn: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpenToken: (mint: String) -> Unit,
    onSignIn: () -> Unit,
    onSample: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            TextButton(onClick = onBack) { Text("‹ Back") }
            Text("Wallet X-ray", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
            TextButton(onClick = onRefresh, enabled = state !is XrayState.Loading) { Text("Refresh") }
        }
        when (state) {
            XrayState.Hidden -> Unit
            is XrayState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator()
                    Text("Reading ${shortAddress(state.address)}…")
                    Text("Data from CoinGecko API", style = MaterialTheme.typography.bodySmall)
                }
            }
            is XrayState.Failed -> Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (state.sample) SampleBanner(state.address)
                if (state.needsSignIn) {
                    Text("Sign in to X-ray this wallet", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "Wallet balances come from CoinGecko's paid plan, so the Tailguard server asks for a wallet sign-in first " +
                            "(no transaction, no fees). The sample wallet works without one.",
                    )
                    if (!signedIn) SeekerConnectButton(onClick = onSignIn)
                    OutlinedButton(onClick = onSample) { Text("Try a sample wallet (public address)") }
                } else {
                    Text("Couldn't load", style = MaterialTheme.typography.titleLarge)
                    Text(state.message)
                    Button(onClick = onRefresh) { Text("Try again") }
                }
            }
            is XrayState.Loaded -> LoadedXray(state, onOpenToken, onSample)
        }
    }
}

@Composable
private fun SampleBanner(address: String) {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer, shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(12.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(SampleWallet.LABEL, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(
                "${shortAddress(address)} is a public Solana address shown so you can try the X-ray. It isn't connected to you. " +
                    "Tailguard reads only public on-chain data.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun LoadedXray(state: XrayState.Loaded, onOpenToken: (String) -> Unit, onSample: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    val s = state.summary
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (state.sample) SampleBanner(state.address)
        Text(
            "Wallet ${shortAddress(state.address)} · ${"%,d".format(java.util.Locale.US, s.totalHoldings)} holding${if (s.totalHoldings == 1) "" else "s"}",
            style = MaterialTheme.typography.bodyMedium,
        )
        if (state.rows.isEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Nothing to X-ray", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "This wallet holds no tokens CoinGecko can price. A new wallet, or the Fake Wallet on an emulator, starts empty.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (!state.sample) Button(onClick = onSample) { Text("Try a sample wallet (public address)") }
                    Source()
                }
            }
        } else {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth()) {
                        Text("On screen", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        Text(s.screenTotalUsd?.let(Money::usd) ?: "unknown", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("If sold now (estimate)", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        Text("≈ " + Money.usd(s.estimatedExitUsd), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        s.haircutPct?.let {
                            Text(if (it < 0.1) "  <0.1%" else "  −" + Money.pct(it), color = ExitColor(it), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Text(
                        buildString {
                            append("Estimate for ${s.listedCount - s.unknownCount} of the ${s.listedCount} largest holdings (")
                            append(Money.usdCompact(s.estimatedScreenUsd))
                            append(" on screen), each sold on its own.")
                            if (s.unknownCount > 0) append(" ${s.unknownCount} with unknown liquidity left out.")
                            s.notListedValueUsd?.takeIf { it >= 0.01 && s.totalHoldings > s.listedCount }?.let {
                                append(" ${"%,d".format(java.util.Locale.US, s.totalHoldings - s.listedCount)} smaller holdings (${Money.usdCompact(it)}) not shown.")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        if (state.pending > 0) "Checking the largest holdings… ${s.checkedCount} done, ${state.pending} to go."
                        else "Risky: ${s.riskyCount} of the ${s.checkedCount} largest holdings checked are High risk, Caution or have no SOL/stablecoin pool.",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        "Updated ${hhmm(state.balances.fetchedAtMs)} UTC" + if (state.balances.stale) " (offline: saved data)" else "",
                        style = MaterialTheme.typography.labelSmall,
                    )
                    Source()
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(vertical = 8.dp)) {
                    state.rows.forEachIndexed { i, row ->
                        if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                        HoldingRow(row, onOpenToken)
                    }
                }
            }
        }
        HorizontalDivider()
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Data provided by CoinGecko", style = MaterialTheme.typography.labelLarge)
            Text(
                "Holdings, prices and pool reserves: CoinGecko API (on-chain data from GeckoTerminal). Exit values are Tailguard " +
                    "estimates of price impact only (fees and price moves not included). The ${WalletXray.CHECKED_HOLDINGS} largest " +
                    "holdings get the full check: pools paired with SOL or a stablecoin, constant-product model. Other holdings get a " +
                    "quick estimate from the token's total pool reserve (all pools, so it is optimistic). SOL and stablecoins count at " +
                    "screen value. Risk labels are estimates, not advice.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { uriHandler.openUri("https://www.coingecko.com/en/api") }) { Text("CoinGecko API") }
                TextButton(onClick = { uriHandler.openUri("https://www.geckoterminal.com/solana/pools") }) { Text("GeckoTerminal") }
            }
        }
        Spacer(Modifier.padding(8.dp))
    }
}

@Composable
private fun HoldingRow(row: WalletXray.Row, onOpenToken: (String) -> Unit) {
    val h = row.holding
    val clickable = !h.native
    Row(
        Modifier.fillMaxWidth()
            .then(if (clickable) Modifier.clickable { onOpenToken(h.mint) } else Modifier)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(h.symbol, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(h.name ?: shortAddress(h.mint), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Chip(row)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(h.valueUsd?.let(Money::usdCompact) ?: "no price", style = MaterialTheme.typography.bodyLarge)
            val exit = row.exit
            when {
                h.valueUsd == null -> Text("exit unknown", style = MaterialTheme.typography.bodySmall)
                exit == null -> Text(
                    if ((row.check as? WalletXray.Check.Done)?.noDeepPool == true) "no SOL/stable pool" else "exit unknown",
                    style = MaterialTheme.typography.bodySmall,
                    color = ExitColor(100.0),
                )
                exit.method == WalletXray.ExitMethod.DEEP_ASSET -> Text("≈ same", style = MaterialTheme.typography.bodySmall)
                else -> Text(
                    "≈ ${Money.usdCompact(exit.receiveUsd)} " + if (exit.impactPct < 0.1) "<0.1%" else "−${Money.pct(exit.impactPct)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = ExitColor(exit.impactPct),
                    fontWeight = FontWeight.Medium,
                )
            }
            Text(
                when (exit?.method) {
                    WalletXray.ExitMethod.POOLS -> "pools estimate"
                    WalletXray.ExitMethod.QUICK -> "quick estimate"
                    else -> ""
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Chip(row: WalletXray.Row) {
    val modifier = Modifier.padding(top = 4.dp)
    when (val check = row.check) {
        is WalletXray.Check.Done -> Pill(check.verdict.label, verdictColor(check.verdict), modifier)
        is WalletXray.Check.Failed -> Pill("Check failed", Grey, modifier)
        null -> when {
            row.deepAsset -> Pill("Major asset", Blue, modifier)
            else -> Text("not checked", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
        }
    }
}
