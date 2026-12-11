package app.tailguard.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.tailguard.AppGraph
import app.tailguard.data.ApiException
import app.tailguard.data.ScanError
import app.tailguard.data.TokenLoad
import app.tailguard.domain.ChartRange
import app.tailguard.domain.PriceSeries
import app.tailguard.domain.RiskEngine
import app.tailguard.domain.TargetParser
import app.tailguard.domain.TokenSnapshot
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RecentScan(val address: String, val symbol: String, val verdict: String)

sealed interface CardState {
    data object Idle : CardState
    data class Loading(val target: TargetParser.Target) : CardState
    data class Loaded(val target: TargetParser.Target, val load: TokenLoad, val report: RiskEngine.Report, val nowEpochSec: Long) : CardState
    data class Failed(val target: TargetParser.Target, val message: String, val notFound: Boolean) : CardState
}

/** The risk card's price chart (loaded after the card, so the card never waits for it). */
sealed interface ChartState {
    data object Idle : ChartState
    data class Loading(val range: ChartRange) : ChartState
    data class Loaded(val series: PriceSeries, val fetchedAtMs: Long, val stale: Boolean) : ChartState
    /** The pool had fewer than two candles in the window. */
    data class Empty(val range: ChartRange, val poolName: String) : ChartState
    /** The token has no pool to chart. */
    data object NoPool : ChartState
    data class Failed(val range: ChartRange, val message: String) : ChartState
}

data class ScanUiState(
    val input: String = "",
    val inputError: String? = null,
    val recent: List<RecentScan> = emptyList(),
    val card: CardState = CardState.Idle,
    val chart: ChartState = ChartState.Idle,
    val chartRange: ChartRange = ChartRange.WEEK,
)

class ScanViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = AppGraph.repository(application)
    private val charts = AppGraph.chartRepository(application)
    private val prefs = application.getSharedPreferences("scans", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(ScanUiState(recent = readRecent()))
    val state: StateFlow<ScanUiState> = _state.asStateFlow()
    private var job: Job? = null
    private var chartJob: Job? = null

    fun onInputChange(text: String) = _state.update { it.copy(input = text, inputError = null) }

    /** Scans whatever was typed, pasted or shared. Returns false (and shows why) if no address was found. */
    fun submit(text: String): Boolean {
        val target = TargetParser.parse(text)
        if (target == null) {
            _state.update { it.copy(input = text, inputError = "No Solana token address or supported link found in that text.") }
            return false
        }
        _state.update { it.copy(input = text, inputError = null) }
        scan(target)
        return true
    }

    fun scan(target: TargetParser.Target) {
        job?.cancel()
        chartJob?.cancel()
        _state.update { it.copy(card = CardState.Loading(target), chart = ChartState.Idle) }
        job = viewModelScope.launch {
            val card = try {
                val load = repository.load(target)
                val now = System.currentTimeMillis() / 1000
                val report = RiskEngine.assess(load.snapshot, now)
                remember(RecentScan(load.snapshot.address, load.snapshot.displaySymbol, report.verdict.label))
                CardState.Loaded(target, load, report, now)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ScanError) {
                CardState.Failed(target, e.message ?: "Scan failed.", notFound = e is ScanError.NotFound)
            } catch (e: Exception) {
                CardState.Failed(target, "Scan failed: ${e.message ?: e.javaClass.simpleName}", notFound = false)
            }
            _state.update { it.copy(card = card) }
            if (card is CardState.Loaded) loadChart(card.load.snapshot, _state.value.chartRange)
        }
    }

    /** Shows the chart for another window (24H / 7D / 30D). */
    fun selectChartRange(range: ChartRange) {
        _state.update { it.copy(chartRange = range) }
        (_state.value.card as? CardState.Loaded)?.let { loadChart(it.load.snapshot, range) }
    }

    fun retryChart() = selectChartRange(_state.value.chartRange)

    private fun loadChart(token: TokenSnapshot, range: ChartRange) {
        chartJob?.cancel()
        _state.update { it.copy(chart = ChartState.Loading(range)) }
        chartJob = viewModelScope.launch {
            val chart = try {
                val load = charts.load(token, range)
                when {
                    load == null -> ChartState.NoPool
                    load.series == null -> ChartState.Empty(range, load.pool.name)
                    else -> ChartState.Loaded(load.series, load.fetchedAtMs, load.stale)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                ChartState.Failed(range, "the data service answered ${e.status}")
            } catch (e: IOException) {
                ChartState.Failed(range, "couldn't reach the Tailguard server")
            } catch (e: Exception) {
                ChartState.Failed(range, e.message ?: e.javaClass.simpleName)
            }
            // Only if the same token is still on screen.
            if ((_state.value.card as? CardState.Loaded)?.load?.snapshot?.address == token.address) {
                _state.update { it.copy(chart = chart) }
            }
        }
    }

    fun retry() {
        when (val card = _state.value.card) {
            is CardState.Loaded -> scan(card.target)
            is CardState.Failed -> scan(card.target)
            else -> Unit
        }
    }

    fun closeCard() {
        job?.cancel()
        chartJob?.cancel()
        _state.update { it.copy(card = CardState.Idle, chart = ChartState.Idle) }
    }

    private fun remember(scan: RecentScan) {
        val list = (listOf(scan) + _state.value.recent.filterNot { it.address == scan.address }).take(MAX_RECENT)
        prefs.edit().putString(KEY_RECENT, list.joinToString("\n") { "${it.address}\t${it.symbol.replace('\t', ' ').replace('\n', ' ')}\t${it.verdict}" }).apply()
        _state.update { it.copy(recent = list) }
    }

    private fun readRecent(): List<RecentScan> = prefs.getString(KEY_RECENT, null).orEmpty()
        .lines()
        .mapNotNull { line -> line.split('\t').takeIf { it.size == 3 && TargetParser.isAddress(it[0]) }?.let { RecentScan(it[0], it[1], it[2]) } }

    private companion object {
        const val KEY_RECENT = "recent"
        const val MAX_RECENT = 8
    }
}
