package app.tailguard.alerts

import android.content.Context
import android.util.Log
import app.tailguard.AppGraph
import app.tailguard.domain.RiskEngine
import app.tailguard.domain.TokenSnapshot
import app.tailguard.domain.WatchAlert
import app.tailguard.domain.WatchEvaluator
import app.tailguard.domain.WatchItem
import app.tailguard.domain.WatchQuote
import app.tailguard.widget.WidgetUpdater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/**
 * One pass over the watchlist: a batch price/liquidity call for all tokens, plus a full risk scan (the same four
 * calls as a risk card) for tokens whose risk rules are on, at most once an hour each unless [force]d.
 * Used by the background job, "Check now" and the widget's refresh button.
 */
object WatchChecker {
    private const val TAG = "TailguardWatch"

    /** Full scans run at most this often per token in the background (the job itself runs every 15+ minutes). */
    const val FULL_CHECK_INTERVAL_MS = 55 * 60_000L

    private val mutex = Mutex()

    data class Outcome(val checked: Int, val failed: Int, val alerts: List<WatchAlert>, val error: String?)

    suspend fun run(context: Context, force: Boolean, only: String? = null): Outcome = mutex.withLock {
        val app = context.applicationContext
        val store = AppGraph.watchStore(app)
        val items = store.items.value.filter { only == null || it.mint == only }
        if (items.isEmpty()) {
            WidgetUpdater.update(app)
            return@withLock Outcome(0, 0, emptyList(), null)
        }
        val now = System.currentTimeMillis()

        val quotes = mutableMapOf<String, WatchQuote>()
        var quoteError: String? = null
        for (batch in items.map { it.mint }.chunked(30)) {
            try {
                quotes += AppGraph.quoteRepository(app).quotes(batch)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                quoteError = e.message ?: e.javaClass.simpleName
                Log.w(TAG, "batch price failed: $quoteError")
            }
        }

        val repository = AppGraph.repository(app)
        val permits = Semaphore(2)
        val results = coroutineScope {
            items.map { item ->
                async {
                    val quote = quotes[item.mint]
                    // The batch call has no price for some thin tokens (null, while CoinGecko's token call has one).
                    // Its "inactive source" option fills the gap with a months-old trade price, which would raise
                    // false alerts, so the price rule falls back to the full scan's price on the same hourly rhythm.
                    val wantsFull = item.rules.needsFullCheck || (item.rules.priceMovePct != null && quote?.priceUsd == null)
                    val fullDue = wantsFull && (force || now - item.lastFullCheckMs >= FULL_CHECK_INTERVAL_MS)
                    val full = if (fullDue) permits.withPermit { fullScan(repository, item, now) } else null
                    val result = WatchEvaluator.evaluate(item, quote, full, now)
                    // Nothing new is not an error while the token is only waiting for its hourly full scan.
                    val waitingForFull = wantsFull && !fullDue && item.lastFullCheckMs > 0
                    if (quote == null && full == null && !waitingForFull) {
                        result.copy(item = result.item.copy(lastError = quoteError ?: "no price data for this token"))
                    } else {
                        result
                    }
                }
            }.awaitAll()
        }
        store.merge(results.map { it.item })
        val alerts = results.flatMap { it.alerts }
        alerts.forEach { Notifier.post(app, it) }
        WidgetUpdater.update(app)
        Outcome(
            checked = results.count { it.item.lastError == null },
            failed = results.count { it.item.lastError != null },
            alerts = alerts,
            error = quoteError,
        )
    }

    private suspend fun fullScan(repository: app.tailguard.data.TokenRepository, item: WatchItem, now: Long): Pair<TokenSnapshot, RiskEngine.Report>? = try {
        val load = repository.loadToken(item.mint, resolvedFromPool = null)
        // Saved (offline) data says nothing new: no alerts from it.
        if (load.stale) null else load.snapshot to RiskEngine.assess(load.snapshot, now / 1000)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "full check of ${item.symbol} failed: ${e.message}")
        null
    }
}
