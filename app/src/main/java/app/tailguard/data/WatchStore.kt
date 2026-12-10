package app.tailguard.data

import android.content.Context
import app.tailguard.domain.WatchItem
import app.tailguard.domain.WatchQuote
import app.tailguard.domain.XraySnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException

/**
 * The watchlist and the last wallet X-ray (for the widget), in app-private shared preferences.
 * The app, the background check and the widget all read the same instance (one process).
 *
 * The X-ray snapshot lives in its own file ("widget"), which is left out of backups and device transfer like the
 * sign-in session: it can hold the signed-in wallet's values.
 */
class WatchStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_WATCH, Context.MODE_PRIVATE)
    private val widgetPrefs = context.applicationContext.getSharedPreferences(PREFS_WIDGET, Context.MODE_PRIVATE)

    private val _items = MutableStateFlow(readItems())
    val items: StateFlow<List<WatchItem>> = _items.asStateFlow()

    private val _xray = MutableStateFlow(readXray())
    val xray: StateFlow<XraySnapshot?> = _xray.asStateFlow()

    fun get(mint: String): WatchItem? = _items.value.firstOrNull { it.mint == mint }

    @Synchronized
    fun update(transform: (List<WatchItem>) -> List<WatchItem>) {
        val next = transform(_items.value).distinctBy { it.mint }.take(MAX_ITEMS)
        prefs.edit().putString(KEY_ITEMS, TailguardJson.encodeToString(ITEMS, next)).apply()
        _items.value = next
    }

    /** Adds [item] at the top (replacing an older watch of the same token). */
    fun add(item: WatchItem) = update { list -> listOf(item) + list.filterNot { it.mint == item.mint } }

    fun remove(mint: String) = update { list -> list.filterNot { it.mint == mint } }

    /** Saves check results, keeping what changed meanwhile: rules edited and tokens removed during the check. */
    fun merge(results: List<WatchItem>) = update { current ->
        current.map { cur -> results.firstOrNull { it.mint == cur.mint && it.addedAtMs == cur.addedAtMs }?.copy(rules = cur.rules) ?: cur }
    }

    /**
     * Keeps the last finished X-ray for the widget. The signed-in wallet's X-ray wins over the sample wallet's,
     * unless it has nothing priced (an empty wallet); an empty X-ray never replaces one with values.
     */
    @Synchronized
    fun saveXray(snapshot: XraySnapshot) {
        val current = _xray.value
        if (current != null && current.hasValue && current.address != snapshot.address) {
            if (!snapshot.hasValue) return
            if (snapshot.sample && !current.sample) return
        }
        widgetPrefs.edit().putString(KEY_XRAY, TailguardJson.encodeToString(XraySnapshot.serializer(), snapshot)).apply()
        _xray.value = snapshot
    }

    /** On sign-out: the signed-in wallet's values must not stay on the home screen. */
    @Synchronized
    fun clearOwnXray() {
        if (_xray.value?.sample == false) {
            widgetPrefs.edit().remove(KEY_XRAY).apply()
            _xray.value = null
        }
    }

    private fun readItems(): List<WatchItem> = runCatching {
        prefs.getString(KEY_ITEMS, null)?.let { TailguardJson.decodeFromString(ITEMS, it) }
    }.getOrNull().orEmpty()

    private fun readXray(): XraySnapshot? = runCatching {
        widgetPrefs.getString(KEY_XRAY, null)?.let { TailguardJson.decodeFromString(XraySnapshot.serializer(), it) }
    }.getOrNull()

    companion object {
        /** The batch price endpoint takes up to 30 addresses per call; a longer list would cost a call per 30. */
        const val MAX_ITEMS = 30
        const val PREFS_WATCH = "watch"
        const val PREFS_WIDGET = "widget"
        private const val KEY_ITEMS = "items"
        private const val KEY_XRAY = "xray"
        private val ITEMS = ListSerializer(WatchItem.serializer())
    }
}

/** Batch price and liquidity for the watchlist: one call for up to 30 tokens (`/onchain/simple/.../token_price`). */
class QuoteRepository(private val fetcher: JsonFetcher) {

    /** Throws IOException (also when only saved, offline data is available: a check must not alert on old data). */
    suspend fun quotes(mints: List<String>): Map<String, WatchQuote> {
        if (mints.isEmpty()) return emptyMap()
        val fetched = fetcher.fetch(ApiPaths.simpleTokenPrices(mints))
        if (fetched.source == Fetched.Source.STALE) throw IOException("offline (only saved data)")
        val a = TailguardJson.decodeFromString(SimpleTokenPriceResponse.serializer(), fetched.body).data?.attributes ?: return emptyMap()
        fun pick(map: Map<String, JsonPrimitive?>, mint: String): Double? =
            (map[mint] ?: map.entries.firstOrNull { it.key.equals(mint, ignoreCase = true) }?.value).double()
        return mints.associateWith { mint ->
            WatchQuote(
                priceUsd = pick(a.tokenPrices, mint),
                reserveUsd = pick(a.totalReserveInUsd, mint),
                change24hPct = pick(a.h24PriceChangePercentage, mint),
            )
        }.filterValues { it.priceUsd != null || it.reserveUsd != null }
    }
}
