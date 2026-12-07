package app.tailguard.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class MoneyTest {
    @Test
    fun compactUsd() {
        assertEquals("$0", Money.usdCompact(0.0))
        assertEquals("$12.34", Money.usdCompact(12.344))
        assertEquals("$100", Money.usdCompact(100.0))
        assertEquals("$1,436", Money.usdCompact(1_436.38))
        assertEquals("$26.4k", Money.usdCompact(26_435.32))
        assertEquals("$10k", Money.usdCompact(10_000.0))
        assertEquals("$88.29M", Money.usdCompact(88_290_987.06))
        assertEquals("$8.14B", Money.usdCompact(8_140_915_707.0))
        assertEquals("$0.008196", Money.usdCompact(0.00819612945))
        assertEquals("-$1,000", Money.usdCompact(-1_000.0))
    }

    @Test
    fun prices() {
        assertEquals("0.008196", Money.price(0.00819612945))
        assertEquals("0.000001810", Money.price(0.000001809899945))
        assertEquals("61.98", Money.price(61.984607))
        assertEquals("1,234.50", Money.price(1234.5))
    }

    @Test
    fun percentAndFullUsd() {
        assertEquals("7.0%", Money.pct(7.0335))
        assertEquals("$1,234.56", Money.usd(1234.56))
    }
}
