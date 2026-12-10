package app.tailguard.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.tailguard.AppGraph
import app.tailguard.alerts.Notifier
import app.tailguard.alerts.WatchChecker
import app.tailguard.alerts.WatchScheduler
import app.tailguard.data.TokenLoad
import app.tailguard.domain.RiskEngine
import app.tailguard.domain.WatchAlert
import app.tailguard.domain.WatchEvaluator
import app.tailguard.domain.WatchItem
import app.tailguard.domain.WatchRules
import app.tailguard.widget.WidgetUpdater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class WatchUiState(
    val items: List<WatchItem> = emptyList(),
    val checking: Boolean = false,
    val message: String? = null,
    val notificationsAllowed: Boolean = true,
)

/** The watchlist: add from a risk card, "Check now", remove; the background job does the same check every 15+ minutes. */
class WatchViewModel(application: Application) : AndroidViewModel(application) {

    private val store = AppGraph.watchStore(application)
    private val _state = MutableStateFlow(WatchUiState(items = store.items.value, notificationsAllowed = Notifier.canPost(application)))
    val state: StateFlow<WatchUiState> = _state.asStateFlow()

    init {
        store.items.onEach { items -> _state.update { it.copy(items = items) } }.launchIn(viewModelScope)
        WatchScheduler.sync(application)
    }

    fun watch(load: TokenLoad, report: RiskEngine.Report, rules: WatchRules) {
        val existing = store.get(load.snapshot.address)
        if (existing != null) {
            setRules(existing.mint, rules)
            return
        }
        val item = WatchEvaluator.start(load.snapshot, report, rules, System.currentTimeMillis())
        store.add(item)
        WatchScheduler.sync(getApplication())
        WidgetUpdater.update(getApplication())
        _state.update { it.copy(message = "Watching ${item.symbol}. Tailguard checks it in the background every 15 minutes or more.") }
        // The first batch-price reading sets the liquidity reference (a first reading never alerts).
        viewModelScope.launch { runCatching { WatchChecker.run(getApplication(), force = false, only = item.mint) } }
    }

    fun setRules(mint: String, rules: WatchRules) {
        store.update { list -> list.map { if (it.mint == mint) it.copy(rules = rules) else it } }
        _state.update { it.copy(message = "Alert rules saved.") }
    }

    fun unwatch(mint: String) {
        val symbol = store.get(mint)?.symbol
        store.remove(mint)
        WatchScheduler.sync(getApplication())
        WidgetUpdater.update(getApplication())
        _state.update { it.copy(message = symbol?.let { s -> "Stopped watching $s." }) }
    }

    fun checkNow() {
        if (_state.value.checking) return
        viewModelScope.launch {
            _state.update { it.copy(checking = true, message = null) }
            val message = try {
                val outcome = WatchChecker.run(getApplication(), force = true)
                when {
                    outcome.checked == 0 && outcome.failed > 0 -> "Couldn't check the watchlist: ${outcome.error ?: "no data came back"}."
                    outcome.alerts.isEmpty() -> "Checked ${outcome.checked} token${if (outcome.checked == 1) "" else "s"}: no new alerts."
                    else -> "${outcome.alerts.size} new alert${if (outcome.alerts.size == 1) "" else "s"}: " + outcome.alerts.joinToString("; ") { it.title }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Check failed: ${e.message ?: e.javaClass.simpleName}"
            }
            _state.update { it.copy(checking = false, message = message) }
        }
    }

    /** Shows what an alert looks like (clearly labelled as a test), so the notification path can be tried at once. */
    fun testAlert() {
        val item = store.items.value.firstOrNull()
        val alert = WatchAlert(
            mint = item?.mint ?: app.tailguard.domain.KnownAssets.SKR,
            symbol = item?.symbol ?: "SKR",
            kind = WatchAlert.Kind.PRICE,
            title = "Test alert: ${item?.symbol ?: "SKR"}",
            text = "This is how Tailguard alerts look. Real alerts come from the background checks when a rule is met.",
        )
        if (!Notifier.canPost(getApplication())) {
            _state.update { it.copy(message = "Notifications are off for Tailguard, so alerts only show here and on the widget.", notificationsAllowed = false) }
            return
        }
        Notifier.post(getApplication(), alert)
        _state.update { it.copy(message = "Test alert sent.") }
    }

    fun refreshPermission() {
        _state.update { it.copy(notificationsAllowed = Notifier.canPost(getApplication())) }
    }

    fun clearMessage() = _state.update { it.copy(message = null) }
}
