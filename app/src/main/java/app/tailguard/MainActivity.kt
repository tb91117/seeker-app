package app.tailguard

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tailguard.ui.CardState
import app.tailguard.ui.HomeScreen
import app.tailguard.ui.RiskCardScreen
import app.tailguard.ui.ScanViewModel
import app.tailguard.ui.theme.TailguardTheme
import app.tailguard.ui.tokenTarget
import com.solanamobile.seekerconnect.compose.SeekerConnectDialogs

class MainActivity : ComponentActivity() {

    private val walletViewModel: MainViewModel by viewModels()
    private val scanViewModel: ScanViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handleShare(intent)

        setContent {
            TailguardTheme {
                val wallet by walletViewModel.uiState.collectAsStateWithLifecycle()
                val scan by scanViewModel.state.collectAsStateWithLifecycle()

                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    if (scan.card == CardState.Idle) {
                        HomeScreen(
                            wallet = wallet,
                            scan = scan,
                            onConnect = { walletViewModel.connect(this) },
                            onSignMessage = { walletViewModel.signMessage(this, "Hello from Tailguard!") },
                            onDisconnect = { walletViewModel.disconnect() },
                            onInputChange = scanViewModel::onInputChange,
                            onSubmit = { scanViewModel.submit(it) },
                            onScanAddress = { scanViewModel.scan(tokenTarget(it)) },
                            modifier = Modifier.padding(innerPadding),
                        )
                    } else {
                        BackHandler { scanViewModel.closeCard() }
                        RiskCardScreen(
                            card = scan.card,
                            onBack = scanViewModel::closeCard,
                            onRetry = scanViewModel::retry,
                            modifier = Modifier.padding(innerPadding),
                        )
                    }
                }
                SeekerConnectDialogs(walletViewModel.dialogs)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShare(intent)
    }

    /** "Share" a token link or address from any app (browser, X, Telegram, a DEX) straight into a risk card. */
    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND || intent.type?.startsWith("text/") != true) return
        val text = listOfNotNull(intent.getStringExtra(Intent.EXTRA_TEXT), intent.getStringExtra(Intent.EXTRA_SUBJECT)).joinToString(" ")
        if (text.isNotBlank()) scanViewModel.submit(text)
    }
}
