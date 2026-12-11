package app.tailguard.domain

/**
 * Readable names for GeckoTerminal dex ids, for screens where the API gave only the id
 * ("raydium-clmm" → "Raydium CLMM", "meteora-damm-v2" → "Meteora DAMM v2", "pumpswap" → "PumpSwap").
 */
object DexNames {
    private val SPECIAL = mapOf(
        "pumpswap" to "PumpSwap",
        "pump-fun" to "Pump.fun",
        "fluxbeam" to "FluxBeam",
        "solfi" to "SolFi",
        "humidifi" to "HumidiFi",
        "goonfi" to "GoonFi",
        "openbook" to "OpenBook",
    )

    /** Pool-type abbreviations written in capitals. */
    private val ACRONYMS = setOf("amm", "clmm", "cpmm", "cp", "dlmm", "damm", "dbc", "dex", "lp")

    fun display(id: String?): String? {
        val clean = id?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        SPECIAL[clean]?.let { return it }
        return clean.split('-', '_').filter { it.isNotEmpty() }.joinToString(" ") { part ->
            when {
                part in ACRONYMS -> part.uppercase()
                part.matches(Regex("v\\d+")) -> part
                else -> SPECIAL[part] ?: part.replaceFirstChar { it.uppercase() }
            }
        }
    }
}
