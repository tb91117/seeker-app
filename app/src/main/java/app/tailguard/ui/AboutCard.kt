package app.tailguard.ui

import android.app.ActivityManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import app.tailguard.AppIdentity
import app.tailguard.BuildConfig

/** Public pages: the privacy policy and terms live on the Tailguard backend, the host wallets verify the app against. */
object AppLinks {
    const val PRIVACY = "${AppIdentity.IDENTITY_URI}/privacy"
    const val TERMS = "${AppIdentity.IDENTITY_URI}/terms"
    const val COINGECKO_API = "https://www.coingecko.com/en/api"
}

/** The home screen's last card: what Tailguard does and doesn't do, the data source, policies and "Delete my data". */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AboutCard(modifier: Modifier = Modifier) {
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val open: (String) -> Unit = { url -> runCatching { uriHandler.openUri(url) } }

    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("About Tailguard")
            Text(
                "Tailguard reads public on-chain data. It never asks for your seed phrase and never moves funds: " +
                    "signing in only signs a message. Verdicts and exit values are estimates, not financial advice.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text("Data provided by CoinGecko (CoinGecko API and GeckoTerminal).", style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { open(AppLinks.PRIVACY) }) { Text("Privacy policy") }
                TextButton(onClick = { open(AppLinks.TERMS) }) { Text("Terms of use") }
                TextButton(onClick = { open(AppLinks.COINGECKO_API) }) { Text("CoinGecko API") }
            }
            OutlinedButton(onClick = { confirmDelete = true }) { Text("Delete my data") }
            Text(
                "Version ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete my data?") },
            text = {
                Text(
                    "This signs you out and deletes everything Tailguard keeps on this phone: recent scans, the watchlist " +
                        "and its alerts, the widget's last X-ray and saved data. Tailguard keeps no account on its server. " +
                        "The app closes when it's done.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    deleteAllAppData(context)
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

/**
 * Wipes the app's data the way Settings > Apps > Tailguard > Storage > Clear storage does: preferences (session, recent
 * scans, watchlist, widget snapshot), the API cache and the wallet authorization. The system also cancels the app's
 * scheduled jobs and closes it.
 */
private fun deleteAllAppData(context: Context) {
    context.getSystemService(ActivityManager::class.java)?.clearApplicationUserData()
}
