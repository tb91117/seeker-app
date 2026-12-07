package app.tailguard.domain

import app.tailguard.domain.TargetParser.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetParserTest {

    private val skr = "SKRbvo6Gf7GondiT3BbTfuRDPqLWei4j2Qy2NPGZhW3"
    private val pumpMint = "6XEE4YaxNArfMdh9KMqen9UgpwuMSCydY2mB5o31pump"
    private val pool = "8XCYgR5xjribxgmvmLeGD6xtKXwLHfVE9A9bYcJSQUHa"

    private fun parse(text: String) = TargetParser.parse(text)

    @Test
    fun bareAddress() {
        assertEquals(TargetParser.Target(skr, Kind.ANY, "address"), parse(skr))
        assertEquals(skr, parse("  $skr\n")!!.address)
    }

    @Test
    fun addressInsideText() {
        assertEquals(skr, parse("ape this now -> $skr !!!")!!.address)
    }

    @Test
    fun geckoTerminalLinks() {
        assertEquals(TargetParser.Target(pool, Kind.POOL, "geckoterminal"), parse("https://www.geckoterminal.com/solana/pools/$pool"))
        assertEquals(TargetParser.Target(skr, Kind.TOKEN, "geckoterminal"), parse("https://www.geckoterminal.com/solana/tokens/$skr?utm_source=x"))
    }

    @Test
    fun coinGeckoOnchainLinks() {
        assertEquals(TargetParser.Target(pool, Kind.POOL, "coingecko"), parse("https://www.coingecko.com/en/dex/solana/pools/$pool"))
    }

    @Test
    fun dexScreenerPairOrToken() {
        assertEquals(TargetParser.Target(pool, Kind.ANY, "dexscreener"), parse("Check https://dexscreener.com/solana/$pool"))
    }

    @Test
    fun birdeyeSolscanPumpFun() {
        assertEquals(TargetParser.Target(skr, Kind.TOKEN, "birdeye"), parse("https://birdeye.so/token/$skr?chain=solana"))
        assertEquals(TargetParser.Target(skr, Kind.TOKEN, "birdeye"), parse("https://birdeye.so/solana/token/$skr"))
        assertEquals(TargetParser.Target(skr, Kind.TOKEN, "solscan"), parse("https://solscan.io/token/$skr"))
        assertEquals(TargetParser.Target(pumpMint, Kind.TOKEN, "pump.fun"), parse("https://pump.fun/coin/$pumpMint"))
        assertEquals(TargetParser.Target(pumpMint, Kind.TOKEN, "pump.fun"), parse("https://pump.fun/$pumpMint"))
    }

    @Test
    fun jupiterSwapPicksTheNonQuoteSide() {
        assertEquals(TargetParser.Target(skr, Kind.TOKEN, "jupiter"), parse("https://jup.ag/swap/So11111111111111111111111111111111111111112-$skr"))
        assertEquals(TargetParser.Target(skr, Kind.TOKEN, "jupiter"), parse("https://jup.ag/swap/$skr-EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"))
        assertEquals(TargetParser.Target(skr, Kind.TOKEN, "jupiter"), parse("https://jup.ag/tokens/$skr"))
    }

    @Test
    fun raydiumOutputMint() {
        assertEquals(
            TargetParser.Target(skr, Kind.TOKEN, "raydium"),
            parse("https://raydium.io/swap/?inputMint=sol&outputMint=$skr"),
        )
    }

    @Test
    fun solanaPayUsesTheSplTokenMint() {
        assertEquals(
            TargetParser.Target(skr, Kind.TOKEN, "solana-pay"),
            parse("solana:$pool?amount=1&spl-token=$skr&label=Shop"),
        )
    }

    @Test
    fun unknownSiteWithAnAddressInThePath() {
        assertEquals(TargetParser.Target(skr, Kind.ANY, "example.com"), parse("https://example.com/t/$skr"))
    }

    @Test
    fun rejectsTextWithoutAnAddress() {
        assertNull(parse(""))
        assertNull(parse("   "))
        assertNull(TargetParser.parse(null))
        assertNull(parse("hello world"))
        assertNull(parse("https://www.geckoterminal.com/solana/pools"))
        assertNull(parse("0x6982508145454ce325ddbe47a25d4ec3d2311933")) // an EVM address
    }

    @Test
    fun rejectsTransactionSignaturesAndLookalikes() {
        val signature = "5VERv8NMvzbJMEkV8xnrLkEaWRtSz9CosKDYjCJjBRnbJLgp8uirBgmQpjKhoR4tjF3ZpRzrFmBV6UjKdiSZkQUW"
        assertNull(parse(signature))
        assertFalse(TargetParser.isAddress("SKRbvo6Gf7GondiT3BbTfuRDPqLWei4j2Qy2NPGZhW")) // 42 chars, decodes to 31 bytes
        assertFalse(TargetParser.isAddress("0OIl" + skr.drop(4))) // 0, O, I, l aren't base58
    }

    @Test
    fun validAddresses() {
        assertTrue(TargetParser.isAddress(skr))
        assertTrue(TargetParser.isAddress("So11111111111111111111111111111111111111112"))
        assertTrue(TargetParser.isAddress("11111111111111111111111111111111")) // the system program: 32 zero bytes
        assertTrue(TargetParser.isAddress(pumpMint))
    }
}
