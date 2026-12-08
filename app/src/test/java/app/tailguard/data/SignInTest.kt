package app.tailguard.data

import app.tailguard.Fixtures
import app.tailguard.domain.KnownAssets
import app.tailguard.domain.TargetParser
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.Base64

/** Sign-in proof handling, the routes that need a session, and the SKR card parsing. */
class SignInTest {

    private val message = "tailguard-api.vercel.app wants you to sign in with your Solana account:\nAbc\n\nNonce: 12345678".encodeToByteArray()
    private val signature = ByteArray(64) { (it + 1).toByte() }

    @Test
    fun aDetachedSignatureIsSentAsIs() {
        val (m, s) = SignInProof.normalize(message, signature)
        assertArrayEquals(message, m)
        assertArrayEquals(signature, s)
    }

    @Test
    fun aSignedPayloadLosesItsTrailingSignature() {
        // Some wallets return "message followed by signature" (see the Day 1 note on signMessages).
        val payload = message + signature
        val (m, s) = SignInProof.normalize(payload, payload)
        assertArrayEquals(message, m)
        assertArrayEquals(signature, s)
    }

    @Test
    fun theVerifyRequestIsStandardBase64() {
        val request = SignInProof.verifyRequest("Abc", message, signature)
        assertArrayEquals(message, Base64.getDecoder().decode(request.signedMessage))
        assertArrayEquals(signature, Base64.getDecoder().decode(request.signature))
        val json = TailguardJson.encodeToString(SiwsVerifyRequest.serializer(), request)
        assertTrue(json.contains("\"signedMessage\""))
        assertEquals("Abc", request.address)
    }

    @Test
    fun aSessionExpiresAMinuteEarly() {
        val session = SignInProof.session(SiwsVerifyResponse("Abc", "v1.token", "2026-12-09T12:00:00Z"))
        val expires = Instant.parse("2026-12-09T12:00:00Z").toEpochMilli()
        assertEquals(expires, session.expiresAtMs)
        assertTrue(session.isValid(expires - 61_000))
        assertFalse(session.isValid(expires - 59_000))
    }

    @Test
    fun theChallengeParsesTheBackendPayload() {
        val challenge = TailguardJson.decodeFromString(
            SiwsChallenge.serializer(),
            """{"domain":"tailguard-api.vercel.app","statement":"Sign in to Tailguard.","uri":"https://tailguard-api.vercel.app","version":"1",
               "chainId":"solana:mainnet","nonce":"a1b2c3d4e5f6a7b8","issuedAt":"2026-12-08T23:30:00.000Z","expirationTime":"2026-12-08T23:40:00.000Z"}""",
        )
        assertEquals("solana:mainnet", challenge.chainId)
        assertEquals("a1b2c3d4e5f6a7b8", challenge.nonce)
    }

    @Test
    fun backendErrorCodesSaySignIn() {
        val missing = OkHttpFetcher.apiError(401, """{"error":"sign_in_required","message":"Sign in with your wallet to load this data."}""")
        assertTrue(missing.needsSignIn)
        assertEquals("Sign in with your wallet to load this data.", missing.message)
        assertTrue(OkHttpFetcher.apiError(401, """{"error":"session_invalid","message":"expired"}""").needsSignIn)
        assertFalse(OkHttpFetcher.apiError(401, """{"error":"invalid_signature","message":"x"}""").needsSignIn)
        assertFalse(OkHttpFetcher.apiError(404, "not json").needsSignIn)
        assertEquals("HTTP 404", OkHttpFetcher.apiError(404, "not json").message)
    }

    @Test
    fun onlyThePaidPlanRoutesNeedASession() {
        assertTrue(ApiPaths.needsSession(ApiPaths.walletBalances("Abc")))
        assertTrue(ApiPaths.needsSession(ApiPaths.topHolders(Fixtures.SKR)))
        assertTrue(ApiPaths.needsSession("/api/cg/onchain/networks/solana/tokens/${Fixtures.SKR}/trades"))
        assertTrue(ApiPaths.needsSession("/api/cg/onchain/wallets/Abc/pnl?networks=solana"))
        assertTrue(ApiPaths.needsSession(ApiPaths.SEEKER_SGT))
        assertFalse(ApiPaths.needsSession(ApiPaths.tokenInfo(Fixtures.SKR)))
        assertFalse(ApiPaths.needsSession(ApiPaths.token(Fixtures.SKR)))
        assertFalse(ApiPaths.needsSession(ApiPaths.tokenPools(Fixtures.SKR)))
        assertFalse(ApiPaths.needsSession(ApiPaths.simpleTokenPrice(KnownAssets.SKR)))
        assertFalse(ApiPaths.needsSession(ApiPaths.SIWS_NONCE))
        assertFalse(ApiPaths.needsSession("/api/cg/onchain/networks/solana/pools/${Fixtures.QBTC_POOL}/trades"))
    }

    @Test
    fun signedOutScansSkipTheLabelledHolders() = runTest {
        val requested = mutableListOf<String>()
        val backend = jsonFetcher { path ->
            synchronized(requested) { requested += path }
            val body = when {
                path.endsWith("/info") -> Fixtures.text("skr-info")
                path.contains("/pools?") -> Fixtures.text("skr-pools")
                path.contains("?include=top_pools") -> Fixtures.text("skr-token")
                else -> throw ApiException(401, "Sign in", "sign_in_required")
            }
            Fetched(body, 1L, Fetched.Source.NETWORK)
        }
        val load = TokenRepository(backend, signedIn = { false }).load(TargetParser.Target(Fixtures.SKR, TargetParser.Kind.TOKEN, "test"))
        assertFalse(requested.any { it.contains("top_holders") })
        assertNull(load.snapshot.topHolders)
        assertEquals(listOf("holders (sign in to load)"), load.missing)
        // An expired session answers 401 session_invalid: same honest note.
        val expired = TokenRepository(backend, signedIn = { true }).load(TargetParser.Target(Fixtures.SKR, TargetParser.Kind.TOKEN, "test"))
        assertEquals(listOf("holders (sign in to load)"), expired.missing)
    }

    @Test
    fun theSkrCardParsesTheBatchPrice() {
        val market = WalletMappers.skrMarket(
            KnownAssets.SKR,
            TailguardJson.decodeFromString(SimpleTokenPriceResponse.serializer(), Fixtures.text("skr-simple-price")),
            Fetched("", 5L, Fetched.Source.STALE),
        )!!
        assertEquals(0.0088258668, market.priceUsd, 1e-9)
        assertEquals(3.938, market.change24hPct!!, 0.001)
        assertEquals(507_526.5, market.totalReserveUsd!!, 0.1)
        assertEquals(65_948_093.3, market.marketCapUsd!!, 0.1)
        assertTrue(market.stale)
        assertNull(WalletMappers.skrMarket("Other", SimpleTokenPriceResponse(), Fetched("", 5L, Fetched.Source.NETWORK)))
    }
}
