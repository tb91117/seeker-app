package app.tailguard

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tailguard.domain.SampleWallet
import app.tailguard.domain.TargetParser
import app.tailguard.tile.ScanTileService
import app.tailguard.ui.CardState
import app.tailguard.ui.ExploreScreen
import app.tailguard.ui.ExploreViewModel
import app.tailguard.ui.HomeScreen
import app.tailguard.ui.QrScanScreen
import app.tailguard.ui.RiskCardScreen
import app.tailguard.ui.ScanViewModel
import app.tailguard.ui.SkrViewModel
import app.tailguard.ui.WatchViewModel
import app.tailguard.ui.XrayScreen
import app.tailguard.ui.XrayState
import app.tailguard.ui.XrayViewModel
import app.tailguard.ui.theme.TailguardTheme
import app.tailguard.ui.tokenTarget
import app.tailguard.widget.TailguardWidget
import com.solanamobile.seekerconnect.compose.SeekerConnectDialogs

class MainActivity : ComponentActivity() {

    private val walletViewModel: MainViewModel by viewModels()
    private val scanViewModel: ScanViewModel by viewModels()
    private val xrayViewModel: XrayViewModel by viewModels()
    private val skrViewModel: SkrViewModel by viewModels()
    private val watchViewModel: WatchViewModel by viewModels()
    private val exploreViewModel: ExploreViewModel by viewModels()

    /** The Quick Settings tile asked for a clipboard scan; Android allows the read once this window has focus. */
    private var clipboardScanPending = false

    /** Compose state, so the QR screen survives recompositions; reset when the activity is recreated. */
    private var showQr by mutableStateOf(false)
    private var shortcutMessage by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handleIntent(intent)

        val canPinWidget = AppWidgetManager.getInstance(this)?.isRequestPinAppWidgetSupported == true
        val canAddTile = Build.VERSION.SDK_INT >= 33

        setContent {
            TailguardTheme {
                val wallet by walletViewModel.uiState.collectAsStateWithLifecycle()
                val scan by scanViewModel.state.collectAsStateWithLifecycle()
                val xray by xrayViewModel.state.collectAsStateWithLifecycle()
                val skr by skrViewModel.state.collectAsStateWithLifecycle()
                val watch by watchViewModel.state.collectAsStateWithLifecycle()
                val explore by exploreViewModel.state.collectAsStateWithLifecycle()
                val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                    watchViewModel.refreshPermission()
                }

                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    when {
                        showQr -> {
                            BackHandler { showQr = false }
                            QrScanScreen(
                                onResult = { text ->
                                    showQr = false
                                    scanViewModel.submit(text)
                                },
                                onClose = { showQr = false },
                                modifier = Modifier.padding(innerPadding),
                            )
                        }
                        // The risk card sits on top; closing it returns to the X-ray if one is open.
                        scan.card != CardState.Idle -> {
                            BackHandler { scanViewModel.closeCard() }
                            RiskCardScreen(
                                card = scan.card,
                                onBack = scanViewModel::closeCard,
                                onRetry = scanViewModel::retry,
                                watchItems = watch.items,
                                onWatch = watchViewModel::watch,
                                onUnwatch = watchViewModel::unwatch,
                                chart = scan.chart,
                                chartRange = scan.chartRange,
                                onChartRange = scanViewModel::selectChartRange,
                                onChartRetry = scanViewModel::retryChart,
                                modifier = Modifier.padding(innerPadding),
                            )
                        }
                        xray != XrayState.Hidden -> {
                            BackHandler { xrayViewModel.close() }
                            XrayScreen(
                                state = xray,
                                signedIn = wallet.session != null,
                                onBack = xrayViewModel::close,
                                onRefresh = xrayViewModel::refresh,
                                onOpenToken = { scanViewModel.scan(tokenTarget(it)) },
                                onSignIn = { walletViewModel.signIn(this) },
                                onSample = { xrayViewModel.open(SampleWallet.ADDRESS, sample = true) },
                                modifier = Modifier.padding(innerPadding),
                            )
                        }
                        // Explore sits under the risk card too: closing a card opened from the list returns to it.
                        explore.visible -> {
                            BackHandler { exploreViewModel.close() }
                            ExploreScreen(
                                state = explore,
                                onBack = exploreViewModel::close,
                                onRefresh = exploreViewModel::refresh,
                                onSelect = exploreViewModel::select,
                                onOpenToken = { scanViewModel.scan(tokenTarget(it)) },
                                modifier = Modifier.padding(innerPadding),
                            )
                        }
                        else -> HomeScreen(
                            wallet = wallet,
                            scan = scan,
                            skr = skr,
                            onSignIn = { walletViewModel.signIn(this) },
                            onSignOut = { walletViewModel.signOut() },
                            onForgetWallet = { walletViewModel.forgetWallet() },
                            onRetrySgt = walletViewModel::retrySgt,
                            onOpenXray = { address, sample -> xrayViewModel.open(address, sample) },
                            onRetrySkr = skrViewModel::refresh,
                            onInputChange = scanViewModel::onInputChange,
                            onSubmit = { scanViewModel.submit(it) },
                            onScanAddress = { scanViewModel.scan(tokenTarget(it)) },
                            onScanQr = { showQr = true },
                            watch = watch,
                            onCheckNow = watchViewModel::checkNow,
                            onUnwatch = watchViewModel::unwatch,
                            onTestAlert = watchViewModel::testAlert,
                            onAllowNotifications = {
                                if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                                else openNotificationSettings()
                            },
                            canPinWidget = canPinWidget,
                            canAddTile = canAddTile,
                            onAddWidget = { requestWidget() },
                            onAddTile = { requestTile() },
                            shortcutMessage = shortcutMessage,
                            onOpenExplore = exploreViewModel::open,
                            modifier = Modifier.padding(innerPadding),
                        )
                    }
                }
                SeekerConnectDialogs(walletViewModel.dialogs)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        watchViewModel.refreshPermission()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && clipboardScanPending) scanClipboard()
    }

    private fun handleIntent(intent: Intent?) {
        when (intent?.action) {
            // "Share" a token link or address from any app (browser, X, Telegram, a DEX) straight into a risk card.
            Intent.ACTION_SEND -> if (intent.type?.startsWith("text/") == true) {
                val text = listOfNotNull(intent.getStringExtra(Intent.EXTRA_TEXT), intent.getStringExtra(Intent.EXTRA_SUBJECT)).joinToString(" ")
                if (text.isNotBlank()) {
                    showQr = false
                    scanViewModel.submit(text)
                }
            }
            // A watchlist notification or the widget's riskiest holding.
            ACTION_OPEN_TOKEN -> intent.getStringExtra(EXTRA_MINT)?.takeIf(TargetParser::isAddress)?.let {
                showQr = false
                scanViewModel.scan(tokenTarget(it))
            }
            // The widget: the X-ray it shows.
            ACTION_OPEN_XRAY -> intent.getStringExtra(EXTRA_ADDRESS)?.takeIf(TargetParser::isAddress)?.let { address ->
                showQr = false
                scanViewModel.closeCard()
                exploreViewModel.close()
                xrayViewModel.open(address, sample = intent.getBooleanExtra(EXTRA_SAMPLE, false))
            }
            // The Quick Settings tile.
            ACTION_SCAN_CLIPBOARD -> {
                showQr = false
                clipboardScanPending = true
                if (hasWindowFocus()) scanClipboard()
            }
        }
    }

    private fun scanClipboard() {
        clipboardScanPending = false
        val clipboard = getSystemService(ClipboardManager::class.java)
        val text = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        when {
            text.isNullOrBlank() -> Toast.makeText(this, "The clipboard is empty. Copy a token address or link first.", Toast.LENGTH_LONG).show()
            !scanViewModel.submit(text) -> Toast.makeText(this, "No Solana token address or supported link in the clipboard.", Toast.LENGTH_LONG).show()
            else -> xrayViewModel.close()
        }
    }

    private fun requestWidget() {
        val manager = AppWidgetManager.getInstance(this) ?: return
        val ok = manager.isRequestPinAppWidgetSupported &&
            manager.requestPinAppWidget(ComponentName(this, TailguardWidget::class.java), null, null)
        shortcutMessage = if (ok) "Your launcher asks where to place the widget." else "This launcher can't add widgets from apps: add it from the home screen's widget list."
    }

    private fun requestTile() {
        if (Build.VERSION.SDK_INT < 33) return
        ScanTileService.requestAdd(this, ContextCompat.getMainExecutor(this)) { result ->
            shortcutMessage = when (result) {
                android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "Tile added: pull down Quick Settings to use it."
                android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "The tile is already in Quick Settings."
                android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> "Tile not added."
                else -> "Add the tile by editing Quick Settings (look for \"Scan copied\")."
            }
            TileService.requestListeningState(this, ComponentName(this, ScanTileService::class.java))
        }
    }

    private fun openNotificationSettings() {
        runCatching {
            startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName))
        }
    }

    companion object {
        const val ACTION_OPEN_TOKEN = "app.tailguard.action.OPEN_TOKEN"
        const val ACTION_OPEN_XRAY = "app.tailguard.action.OPEN_XRAY"
        const val ACTION_SCAN_CLIPBOARD = "app.tailguard.action.SCAN_CLIPBOARD"
        const val EXTRA_MINT = "app.tailguard.extra.MINT"
        const val EXTRA_ADDRESS = "app.tailguard.extra.ADDRESS"
        const val EXTRA_SAMPLE = "app.tailguard.extra.SAMPLE"

        private const val FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP

        fun homeIntent(context: Context): Intent = Intent(context, MainActivity::class.java).addFlags(FLAGS)

        /** Opens [mint]'s risk card (a distinct data URI keeps one PendingIntent per token). */
        fun openTokenIntent(context: Context, mint: String): Intent = Intent(context, MainActivity::class.java)
            .setAction(ACTION_OPEN_TOKEN)
            .setData(Uri.parse("tailguard://token/$mint"))
            .putExtra(EXTRA_MINT, mint)
            .addFlags(FLAGS)

        fun openXrayIntent(context: Context, address: String, sample: Boolean): Intent = Intent(context, MainActivity::class.java)
            .setAction(ACTION_OPEN_XRAY)
            .setData(Uri.parse("tailguard://xray/$address"))
            .putExtra(EXTRA_ADDRESS, address)
            .putExtra(EXTRA_SAMPLE, sample)
            .addFlags(FLAGS)

        fun scanClipboardIntent(context: Context): Intent = Intent(context, MainActivity::class.java)
            .setAction(ACTION_SCAN_CLIPBOARD)
            .addFlags(FLAGS)
    }
}
