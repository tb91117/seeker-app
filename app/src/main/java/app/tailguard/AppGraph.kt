package app.tailguard

import android.content.Context
import app.tailguard.data.AuthApi
import app.tailguard.data.CachingFetcher
import app.tailguard.data.ChartRepository
import app.tailguard.data.ExploreRepository
import app.tailguard.data.OkHttpFetcher
import app.tailguard.data.QuoteRepository
import app.tailguard.data.Session
import app.tailguard.data.TokenRepository
import app.tailguard.data.WalletRepository
import app.tailguard.data.WatchStore
import app.tailguard.widget.WidgetUpdater
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** Process-wide singletons (no DI framework: the app is small). */
object AppGraph {
    @Volatile
    private var fetcher: CachingFetcher? = null

    @Volatile
    private var repository: TokenRepository? = null

    @Volatile
    private var walletRepository: WalletRepository? = null

    @Volatile
    private var authApi: AuthApi? = null

    @Volatile
    private var watchStore: WatchStore? = null

    @Volatile
    private var quoteRepository: QuoteRepository? = null

    @Volatile
    private var chartRepository: ChartRepository? = null

    @Volatile
    private var exploreRepository: ExploreRepository? = null

    @Volatile
    private var sessionLoaded = false

    private val _session = MutableStateFlow<Session?>(null)

    /** The wallet sign-in session (SIWS, verified by the backend), or null when signed out. */
    val session: StateFlow<Session?> = _session.asStateFlow()

    /** The backend base URL from BuildConfig: the deployed backend unless a debug build opted in to a local one. */
    val apiBaseUrl: String get() = BuildConfig.API_BASE_URL

    private fun validToken(): String? = _session.value?.takeIf { it.isValid(System.currentTimeMillis()) }?.token

    fun isSignedIn(): Boolean = validToken() != null

    fun fetcher(context: Context): CachingFetcher = fetcher ?: synchronized(this) {
        loadSession(context)
        fetcher ?: CachingFetcher(
            delegate = OkHttpFetcher(apiBaseUrl, sessionToken = ::validToken),
            dir = File(context.applicationContext.cacheDir, "api"),
        ).also { fetcher = it }
    }

    fun repository(context: Context): TokenRepository = repository ?: synchronized(this) {
        repository ?: TokenRepository(fetcher(context), signedIn = ::isSignedIn).also { repository = it }
    }

    fun walletRepository(context: Context): WalletRepository = walletRepository ?: synchronized(this) {
        walletRepository ?: WalletRepository(fetcher(context)).also { walletRepository = it }
    }

    /** The watchlist and the widget's last X-ray (shared by the app, the background check and the widget). */
    fun watchStore(context: Context): WatchStore = watchStore ?: synchronized(this) {
        watchStore ?: WatchStore(context.applicationContext).also { watchStore = it }
    }

    fun quoteRepository(context: Context): QuoteRepository = quoteRepository ?: synchronized(this) {
        quoteRepository ?: QuoteRepository(fetcher(context)).also { quoteRepository = it }
    }

    fun chartRepository(context: Context): ChartRepository = chartRepository ?: synchronized(this) {
        chartRepository ?: ChartRepository(fetcher(context)).also { chartRepository = it }
    }

    fun exploreRepository(context: Context): ExploreRepository = exploreRepository ?: synchronized(this) {
        exploreRepository ?: ExploreRepository(fetcher(context)).also { exploreRepository = it }
    }

    fun authApi(): AuthApi = authApi ?: synchronized(this) {
        authApi ?: AuthApi(apiBaseUrl).also { authApi = it }
    }

    /** Restores a saved session (app-private storage, excluded from backups) if it hasn't expired. */
    fun loadSession(context: Context) {
        if (sessionLoaded) return
        synchronized(this) {
            if (sessionLoaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val address = prefs.getString(KEY_ADDRESS, null)
            val token = prefs.getString(KEY_TOKEN, null)
            val expires = prefs.getLong(KEY_EXPIRES, 0L)
            if (address != null && token != null) {
                Session(address, token, expires).takeIf { it.isValid(System.currentTimeMillis()) }?.let { _session.value = it }
            }
            sessionLoaded = true
        }
    }

    fun saveSession(context: Context, session: Session?) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (session == null) prefs.clear() else {
            prefs.putString(KEY_ADDRESS, session.address).putString(KEY_TOKEN, session.token).putLong(KEY_EXPIRES, session.expiresAtMs)
        }
        prefs.apply()
        _session.value = session
        // Data fetched with a session (wallet balances, labelled holders) must not outlive it on this device,
        // and neither may the signed-in wallet's X-ray on the home-screen widget.
        if (session == null) {
            fetcher?.clear()
            watchStore(context).clearOwnXray()
            WidgetUpdater.update(context.applicationContext)
        }
    }

    private const val PREFS = "auth"
    private const val KEY_ADDRESS = "address"
    private const val KEY_TOKEN = "token"
    private const val KEY_EXPIRES = "expiresAtMs"
}
