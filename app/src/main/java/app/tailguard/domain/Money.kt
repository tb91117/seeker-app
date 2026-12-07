package app.tailguard.domain

import java.util.Locale
import kotlin.math.abs

/** USD formatting for the cards (US locale, so tests are stable on any device language). */
object Money {
    /** "$12.34", "$100", "$1,436", "$12.3k", "$4.56M", "$7.8B"; tiny values keep 4 significant digits ("$0.00001810"). */
    fun usdCompact(value: Double): String {
        val a = abs(value)
        val sign = if (value < 0) "-" else ""
        return sign + when {
            a >= 1e9 -> "$" + trim("%.2f".format(Locale.US, a / 1e9)) + "B"
            a >= 1e6 -> "$" + trim("%.2f".format(Locale.US, a / 1e6)) + "M"
            a >= 1e4 -> "$" + trim("%.1f".format(Locale.US, a / 1e3)) + "k"
            a >= 1e3 -> "$" + "%,.0f".format(Locale.US, a)
            a >= 1.0 -> "$" + "%,.2f".format(Locale.US, a).removeSuffix(".00")
            a == 0.0 -> "$0"
            else -> "$" + price(a)
        }
    }

    /** Full dollars with cents: "$1,234.56". */
    fun usd(value: Double): String =
        (if (value < 0) "-$" else "$") + "%,.2f".format(Locale.US, abs(value))

    /** A token price: 4 significant digits below $1 ("0.008196", "0.00001810"), cents above. */
    fun price(value: Double): String {
        val a = abs(value)
        if (a >= 1.0) return "%,.2f".format(Locale.US, a)
        if (a == 0.0) return "0"
        val digits = (-kotlin.math.floor(kotlin.math.log10(a))).toInt() + 3
        return "%.${digits.coerceIn(2, 12)}f".format(Locale.US, a)
    }

    fun pct(value: Double, decimals: Int = 1): String = "%.${decimals}f%%".format(Locale.US, value)

    private fun trim(s: String) = if (s.contains('.')) s.trimEnd('0').trimEnd('.') else s
}
