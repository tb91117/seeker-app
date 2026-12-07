package app.tailguard

import android.content.Context
import app.tailguard.data.CachingFetcher
import app.tailguard.data.OkHttpFetcher
import app.tailguard.data.TokenRepository
import java.io.File

/** Process-wide singletons (no DI framework: the app is small). */
object AppGraph {
    @Volatile
    private var fetcher: CachingFetcher? = null

    @Volatile
    private var repository: TokenRepository? = null

    /** The backend base URL from BuildConfig: the deployed backend unless a debug build opted in to a local one. */
    val apiBaseUrl: String get() = BuildConfig.API_BASE_URL

    fun fetcher(context: Context): CachingFetcher = fetcher ?: synchronized(this) {
        fetcher ?: CachingFetcher(
            delegate = OkHttpFetcher(apiBaseUrl),
            dir = File(context.applicationContext.cacheDir, "api"),
        ).also { fetcher = it }
    }

    fun repository(context: Context): TokenRepository = repository ?: synchronized(this) {
        repository ?: TokenRepository(fetcher(context)).also { repository = it }
    }
}
