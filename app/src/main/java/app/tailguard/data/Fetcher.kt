package app.tailguard.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** A JSON body and where it came from. */
data class Fetched(val body: String, val fetchedAtMs: Long, val source: Source) {
    enum class Source { NETWORK, MEMORY, DISK, STALE }
}

/**
 * An HTTP error from the backend or CoinGecko (passed through), e.g. 404 for an unknown token. [code] is the
 * backend's `error` field when it sent one, e.g. `sign_in_required` or `session_invalid` for the routes that
 * need a wallet sign-in.
 */
class ApiException(val status: Int, message: String, val code: String? = null) : IOException(message) {
    /** The backend wants a (new) wallet sign-in for this route. */
    val needsSignIn: Boolean get() = status == 401 && (code == "sign_in_required" || code == "session_invalid")
}

/** GETs a backend path such as `/api/cg/onchain/...` and returns the JSON body. */
interface JsonFetcher {
    suspend fun fetch(path: String): Fetched
}

/** Builds a [JsonFetcher] from a lambda (tests and small adapters). */
fun jsonFetcher(block: suspend (path: String) -> Fetched): JsonFetcher = object : JsonFetcher {
    override suspend fun fetch(path: String): Fetched = block(path)
}

/**
 * OkHttp against the Tailguard backend. The base URL comes from BuildConfig (the deployed backend by
 * default). The app never holds a CoinGecko key: the backend adds it server-side.
 *
 * [sessionToken] supplies the wallet sign-in session (SIWS, verified by the backend). It is sent only to the
 * routes that need it ([ApiPaths.needsSession]), so the other answers stay shareable in the backend's CDN cache.
 */
class OkHttpFetcher(
    private val baseUrl: String,
    private val client: OkHttpClient = defaultClient(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val sessionToken: () -> String? = { null },
) : JsonFetcher {

    override suspend fun fetch(path: String): Fetched = withContext(Dispatchers.IO) {
        val builder = Request.Builder()
            .url(baseUrl.trimEnd('/') + path)
            .header("Accept", "application/json")
            .get()
        if (ApiPaths.needsSession(path)) sessionToken()?.let { builder.header("Authorization", "Bearer $it") }
        client.newCall(builder.build()).execute().use { response ->
            val body = response.body.string()
            if (!response.isSuccessful) throw apiError(response.code, body)
            Fetched(body, clock(), Fetched.Source.NETWORK)
        }
    }

    companion object {
        /** Turns a backend error body (`{error, message}`) into an [ApiException]. */
        fun apiError(status: Int, body: String): ApiException {
            val parsed = runCatching { TailguardJson.decodeFromString<ApiErrorBody>(body) }.getOrNull()
            return ApiException(status, parsed?.message ?: parsed?.error ?: "HTTP $status", parsed?.error)
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}

/**
 * A small two-level cache in front of the backend:
 * - memory: answers repeat calls within the endpoint's freshness window (the same windows the backend's CDN
 *   uses: 30 s for prices and pools, 60 s for token data, 300 s for token info and holders);
 * - disk (optional, the app's cache dir): keeps the last good body so a card can still show, marked as old,
 *   when the network fails. HTTP errors such as 404 are not hidden by stale data. At most [maxDiskFiles]
 *   bodies are kept (oldest deleted first; a scan writes four).
 */
class CachingFetcher(
    private val delegate: JsonFetcher,
    private val dir: File?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxEntries: Int = 64,
    private val maxDiskFiles: Int = 200,
) : JsonFetcher {

    private data class Entry(val body: String, val storedAtMs: Long)

    private val memory = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean = size > maxEntries
    }

    override suspend fun fetch(path: String): Fetched {
        val now = clock()
        val ttlMs = ttlSeconds(path) * 1000
        synchronized(memory) { memory[path] }?.let { if (now - it.storedAtMs in 0 until ttlMs) return Fetched(it.body, it.storedAtMs, Fetched.Source.MEMORY) }
        diskRead(path)?.let { if (now - it.storedAtMs in 0 until ttlMs) {
            synchronized(memory) { memory[path] = it }
            return Fetched(it.body, it.storedAtMs, Fetched.Source.DISK)
        } }
        return try {
            val fresh = delegate.fetch(path)
            val entry = Entry(fresh.body, fresh.fetchedAtMs)
            synchronized(memory) { memory[path] = entry }
            diskWrite(path, entry)
            fresh
        } catch (e: ApiException) {
            throw e
        } catch (e: IOException) {
            val old = synchronized(memory) { memory[path] } ?: diskRead(path) ?: throw e
            Fetched(old.body, old.storedAtMs, Fetched.Source.STALE)
        }
    }

    fun clear() {
        synchronized(memory) { memory.clear() }
        dir?.listFiles()?.forEach { it.delete() }
    }

    private fun fileFor(path: String): File? = dir?.let { File(it, sha256(path) + ".json") }

    private fun diskRead(path: String): Entry? = runCatching {
        val file = fileFor(path)?.takeIf { it.isFile } ?: return null
        val text = file.readText()
        val newline = text.indexOf('\n')
        if (newline <= 0) return null
        Entry(text.substring(newline + 1), text.substring(0, newline).toLong())
    }.getOrNull()

    private fun diskWrite(path: String, entry: Entry) {
        runCatching {
            val file = fileFor(path) ?: return
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText("${entry.storedAtMs}\n${entry.body}")
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
            prune()
        }
    }

    private fun prune() {
        val files = dir?.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return
        if (files.size <= maxDiskFiles) return
        files.sortedBy { it.lastModified() }.take(files.size - maxDiskFiles).forEach { it.delete() }
    }

    companion object {
        /** Freshness per endpoint, matching the backend's `s-maxage` values (server/lib/routes.ts). */
        fun ttlSeconds(path: String): Long {
            val p = path.substringBefore('?')
            return when {
                p.endsWith("/info") || p.endsWith("/top_holders") -> 300
                p.contains("/simple/") || p.endsWith("/trades") || p.contains("/wallets/") && p.endsWith("/balances") -> 30
                p.contains("/pools/") && !p.contains("/tokens/") && !p.contains("/ohlcv/") -> 30
                p.contains("/search/") || p.endsWith("/trending_pools") || p.endsWith("/pnl") -> 120
                else -> 60
            }
        }

        private fun sha256(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
