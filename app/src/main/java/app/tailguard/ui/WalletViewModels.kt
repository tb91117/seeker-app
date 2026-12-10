package app.tailguard.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.tailguard.AppGraph
import app.tailguard.data.ApiException
import app.tailguard.domain.KnownAssets
import app.tailguard.domain.SkrMarket
import app.tailguard.domain.WalletBalances
import app.tailguard.domain.WalletHolding
import app.tailguard.domain.WalletXray
import app.tailguard.domain.WidgetModel
import app.tailguard.widget.WidgetUpdater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

sealed interface XrayState {
    data object Hidden : XrayState
    data class Loading(val address: String, val sample: Boolean) : XrayState
    data class Loaded(
        val address: String,
        val sample: Boolean,
        val balances: WalletBalances,
        val rows: List<WalletXray.Row>,
        val summary: WalletXray.Summary,
        /** Holdings still being checked (the full risk check runs after the list shows). */
        val pending: Int,
        val nowEpochSec: Long,
    ) : XrayState
    data class Failed(val address: String, val sample: Boolean, val message: String, val needsSignIn: Boolean) : XrayState
}

/** Wallet X-ray: balances, then the full check of the largest holdings (three at a time). */
class XrayViewModel(application: Application) : AndroidViewModel(application) {

    private val wallets = AppGraph.walletRepository(application)
    private val tokens = AppGraph.repository(application)
    private val _state = MutableStateFlow<XrayState>(XrayState.Hidden)
    val state: StateFlow<XrayState> = _state.asStateFlow()
    private var job: Job? = null

    fun open(address: String, sample: Boolean) {
        job?.cancel()
        _state.value = XrayState.Loading(address, sample)
        job = viewModelScope.launch { load(address, sample) }
    }

    fun refresh() {
        when (val s = _state.value) {
            is XrayState.Loaded -> open(s.address, s.sample)
            is XrayState.Failed -> open(s.address, s.sample)
            is XrayState.Loading -> open(s.address, s.sample)
            XrayState.Hidden -> Unit
        }
    }

    fun close() {
        job?.cancel()
        _state.value = XrayState.Hidden
    }

    private suspend fun load(address: String, sample: Boolean) {
        val balances = try {
            wallets.balances(address)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            if (e.needsSignIn) AppGraph.saveSession(getApplication(), null)
            _state.value = XrayState.Failed(address, sample, e.message ?: "HTTP ${e.status}", needsSignIn = e.needsSignIn)
            return
        } catch (e: Exception) {
            _state.value = XrayState.Failed(address, sample, "Couldn't load the wallet: ${e.message ?: e.javaClass.simpleName}", needsSignIn = false)
            return
        }
        val now = System.currentTimeMillis() / 1000
        val checks = linkedMapOf<String, WalletXray.Check>()
        val toCheck = WalletXray.toCheck(balances)

        fun publish() {
            val rows = WalletXray.rows(balances, synchronized(checks) { checks.toMap() })
            _state.value = XrayState.Loaded(
                address = address,
                sample = sample,
                balances = balances,
                rows = rows,
                summary = WalletXray.summarize(balances, rows),
                pending = toCheck.count { it.mint !in synchronized(checks) { checks.keys.toSet() } },
                nowEpochSec = now,
            )
        }
        publish()

        val permits = Semaphore(3)
        kotlinx.coroutines.coroutineScope {
            toCheck.map { holding ->
                async {
                    permits.withPermit {
                        val check = checkHolding(holding, now)
                        synchronized(checks) { checks[holding.mint] = check }
                        publish()
                    }
                }
            }.awaitAll()
        }

        // The finished X-ray goes to the home-screen widget (not when it was built from saved, offline data).
        val done = _state.value as? XrayState.Loaded ?: return
        if (done.address == address && done.pending == 0 && !balances.stale) {
            AppGraph.watchStore(getApplication()).saveXray(WidgetModel.snapshot(address, sample, done.summary, done.rows, System.currentTimeMillis()))
            WidgetUpdater.update(getApplication())
        }
    }

    private suspend fun checkHolding(holding: WalletHolding, now: Long): WalletXray.Check = try {
        val load = tokens.loadToken(holding.mint, resolvedFromPool = null)
        WalletXray.check(holding, load.snapshot, now)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        WalletXray.Check.Failed(e.message ?: e.javaClass.simpleName)
    }
}

sealed interface OwnSkr {
    data object SignedOut : OwnSkr
    data object Loading : OwnSkr
    data class Holds(val holding: WalletHolding) : OwnSkr
    /** [partial]: the wallet has more holdings than the one page Tailguard reads (its 50 largest). */
    data class None(val partial: Boolean) : OwnSkr
    data class Failed(val message: String) : OwnSkr
}

data class SkrUiState(
    val market: SkrMarket? = null,
    val loading: Boolean = true,
    val error: String? = null,
    val own: OwnSkr = OwnSkr.SignedOut,
)

/** The SKR card: price and liquidity (batch price endpoint) plus the signed-in wallet's SKR balance. */
class SkrViewModel(application: Application) : AndroidViewModel(application) {

    private val wallets = AppGraph.walletRepository(application)
    private val _state = MutableStateFlow(SkrUiState())
    val state: StateFlow<SkrUiState> = _state.asStateFlow()

    init {
        // The session flow emits at once, so this also makes the first price call.
        AppGraph.session
            .map { it?.address }
            .distinctUntilChanged()
            .onEach { address ->
                loadOwn(address)
                // The first price call can fail while the network comes up; try again when the wallet changes.
                if (_state.value.market?.stale != false) refreshMarket()
            }
            .launchIn(viewModelScope)
    }

    fun refresh() {
        refreshMarket()
        AppGraph.session.value?.address?.let { loadOwn(it) }
    }

    private fun refreshMarket() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                val market = wallets.skrMarket()
                _state.update { it.copy(market = market, loading = false, error = if (market == null) "No SKR price in the answer." else null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    private fun loadOwn(address: String?) {
        if (address == null) {
            _state.update { it.copy(own = OwnSkr.SignedOut) }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(own = OwnSkr.Loading) }
            val own = try {
                val balances = wallets.balances(address)
                balances.holdings.firstOrNull { it.mint == KnownAssets.SKR }?.let { OwnSkr.Holds(it) }
                    ?: OwnSkr.None(partial = balances.totalHoldings > balances.holdings.size)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                OwnSkr.Failed(e.message ?: e.javaClass.simpleName)
            }
            _state.update { it.copy(own = own) }
        }
    }
}
