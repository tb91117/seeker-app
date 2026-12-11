package app.tailguard.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** A section title that screen readers announce as a heading (TalkBack can jump between headings). */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.titleMedium) {
    Text(text, style = style, modifier = modifier.semantics { heading() })
}

/** "‹ Back", a centred title and an optional action (Refresh), shared by the full-screen views. */
@Composable
fun ScreenTopBar(
    title: String?,
    onBack: () -> Unit,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    actionEnabled: Boolean = true,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        TextButton(onClick = onBack, modifier = Modifier.widthIn(min = 88.dp).semantics { contentDescription = "Back" }) { Text("‹ Back") }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            if (title != null) SectionTitle(title, style = MaterialTheme.typography.titleMedium)
        }
        Box(Modifier.widthIn(min = 88.dp), contentAlignment = Alignment.CenterEnd) {
            if (actionLabel != null && onAction != null) TextButton(onClick = onAction, enabled = actionEnabled) { Text(actionLabel) }
        }
    }
}

/** A centred spinner with what is being loaded and where the data comes from. */
@Composable
fun LoadingState(text: String, modifier: Modifier = Modifier, detail: String? = "Data from CoinGecko API") {
    Box(modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator()
            Text(text, textAlign = TextAlign.Center)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** An empty or error state: a title, what happened in plain words, and one action. */
@Composable
fun MessageState(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    footer: String? = null,
) {
    Column(modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle(title, style = MaterialTheme.typography.titleLarge)
        Text(message, style = MaterialTheme.typography.bodyLarge)
        if (actionLabel != null && onAction != null) Button(onClick = onAction) { Text(actionLabel) }
        if (footer != null) Text(footer, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Green for gains and small impacts, amber for middling, red for losses and large impacts; readable on both themes. */
@Composable
fun trendColor(good: Boolean, warn: Boolean = false): Color {
    val dark = isSystemInDarkTheme()
    return when {
        warn -> if (dark) Color(0xFFFFB951) else Color(0xFF8A5300)
        good -> if (dark) Color(0xFF7DDB9A) else Color(0xFF1B7F3B)
        else -> if (dark) Color(0xFFFFB4AB) else Color(0xFFB3261E)
    }
}

/** "+12.3%" / "−4.5%" (a real minus sign). */
fun signedPct(value: Double): String = when {
    isFlat(value) -> app.tailguard.domain.Money.pct(0.0)
    value > 0 -> "+" + app.tailguard.domain.Money.pct(value)
    else -> "−" + app.tailguard.domain.Money.pct(-value)
}

/** A change that rounds to 0.0% (shown without a sign or a trend colour). */
fun isFlat(value: Double): Boolean = kotlin.math.abs(value) < 0.05

fun shortAddr(address: String) = if (address.length > 10) "${address.take(4)}…${address.takeLast(4)}" else address
