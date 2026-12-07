package app.tailguard.domain

import java.math.BigInteger

/**
 * Finds the Solana address to scan in whatever the user pasted or shared: a bare mint address, or a link
 * from GeckoTerminal, DexScreener, Birdeye, Solscan, pump.fun, Jupiter or Raydium, or a Solana Pay URI.
 */
object TargetParser {

    enum class Kind {
        /** The address is a token mint. */
        TOKEN,

        /** The address is a pool (pair); the token is looked up from the pool. */
        POOL,

        /** Could be either (a bare address, or a site that uses both); try as a token, then as a pool. */
        ANY,
    }

    data class Target(val address: String, val kind: Kind, val source: String)

    private const val ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
    private val B58 = "[1-9A-HJ-NP-Za-km-z]"
    private val ADDRESS = Regex("(?<![1-9A-HJ-NP-Za-km-z])$B58{32,44}(?![1-9A-HJ-NP-Za-km-z])")
    private val URL = Regex("""(?i)\b(?:https?://|solana:)[^\s<>"']+""")

    fun parse(raw: String?): Target? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        for (match in URL.findAll(text)) {
            parseUrl(match.value)?.let { return it }
        }
        return ADDRESS.findAll(text).map { it.value }.firstOrNull(::isAddress)?.let { Target(it, Kind.ANY, "address") }
    }

    /** True if [s] is base58 that decodes to exactly 32 bytes (an ed25519 public key / Solana address). */
    fun isAddress(s: String): Boolean = s.length in 32..44 && decodedLength(s) == 32

    private fun decodedLength(s: String): Int? {
        var num = BigInteger.ZERO
        val base = BigInteger.valueOf(58)
        for (c in s) {
            val digit = ALPHABET.indexOf(c)
            if (digit < 0) return null
            num = num.multiply(base).add(BigInteger.valueOf(digit.toLong()))
        }
        val leadingZeros = s.takeWhile { it == '1' }.length
        val bytes = if (num.signum() == 0) 0 else (num.bitLength() + 7) / 8
        return leadingZeros + bytes
    }

    private fun parseUrl(url: String): Target? {
        if (url.startsWith("solana:", ignoreCase = true)) {
            // Solana Pay: solana:<recipient>?amount=..&spl-token=<mint>. Only the mint is a token to scan.
            val mint = queryParam(url, "spl-token")
            return mint?.takeIf(::isAddress)?.let { Target(it, Kind.TOKEN, "solana-pay") }
        }
        val afterScheme = url.substringAfter("://")
        val host = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#').lowercase().removePrefix("www.").removePrefix("m.")
        val path = afterScheme.substringAfter('/', "").substringBefore('?').substringBefore('#')
        val segments = path.split('/').filter { it.isNotEmpty() }
        fun seg(i: Int) = segments.getOrNull(i)
        fun addr(s: String?) = s?.takeIf(::isAddress)

        val target: Target? = when {
            host.endsWith("geckoterminal.com") -> {
                // /solana/pools/<pool> or /solana/tokens/<mint>
                val i = segments.indexOfFirst { it == "pools" || it == "tokens" }
                val a = addr(seg(i + 1))
                when {
                    i < 0 || a == null -> null
                    seg(i) == "pools" -> Target(a, Kind.POOL, "geckoterminal")
                    else -> Target(a, Kind.TOKEN, "geckoterminal")
                }
            }
            host.endsWith("coingecko.com") -> {
                // On-chain pages mirror GeckoTerminal: /en/dex/solana/pools/<pool> or .../tokens/<mint>
                val i = segments.indexOfFirst { it == "pools" || it == "tokens" }
                val a = if (i >= 0) addr(seg(i + 1)) else null
                a?.let { Target(it, if (seg(i) == "pools") Kind.POOL else Kind.TOKEN, "coingecko") }
            }
            host.endsWith("dexscreener.com") -> addr(seg(1))?.let { Target(it, Kind.ANY, "dexscreener") }
            host.endsWith("birdeye.so") -> segments.indexOf("token").takeIf { it >= 0 }?.let { addr(seg(it + 1)) }?.let { Target(it, Kind.TOKEN, "birdeye") }
            host.endsWith("solscan.io") -> when (seg(0)) {
                "token" -> addr(seg(1))?.let { Target(it, Kind.TOKEN, "solscan") }
                "account" -> addr(seg(1))?.let { Target(it, Kind.ANY, "solscan") }
                else -> null
            }
            host.endsWith("pump.fun") -> (if (seg(0) == "coin") addr(seg(1)) else addr(seg(0)))?.let { Target(it, Kind.TOKEN, "pump.fun") }
            host.endsWith("jup.ag") -> jupiter(segments)?.let { Target(it, Kind.TOKEN, "jupiter") }
            host.endsWith("raydium.io") -> (queryParam(url, "outputMint") ?: queryParam(url, "outputCurrency"))
                ?.takeIf { isAddress(it) && !KnownAssets.isQuoteAsset(it) }
                ?.let { Target(it, Kind.TOKEN, "raydium") }
            else -> null
        }
        if (target != null) return target
        // Any other link: the first path segment that is an address.
        return segments.firstOrNull(::isAddress)?.let { Target(it, Kind.ANY, host.ifEmpty { "link" }) }
    }

    /** jup.ag/swap/SOL-<mint>, jup.ag/swap/<a>-<b>, jup.ag/tokens/<mint> */
    private fun jupiter(segments: List<String>): String? {
        val i = segments.indexOfFirst { it == "swap" || it == "tokens" || it == "token" }
        if (i < 0) return null
        val next = segments.getOrNull(i + 1) ?: return null
        if (segments[i] != "swap") return next.takeIf(::isAddress)
        val parts = next.split('-', '_').filter(::isAddress)
        return parts.lastOrNull { !KnownAssets.isQuoteAsset(it) } ?: parts.lastOrNull()
    }

    private fun queryParam(url: String, name: String): String? = url.substringAfter('?', "")
        .substringBefore('#')
        .split('&')
        .map { it.split('=', limit = 2) }
        .firstOrNull { it.size == 2 && it[0].equals(name, ignoreCase = true) }
        ?.get(1)
        ?.let { java.net.URLDecoder.decode(it, "UTF-8") }
}
