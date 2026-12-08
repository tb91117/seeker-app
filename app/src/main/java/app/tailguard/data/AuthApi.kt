package app.tailguard.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.Instant
import java.util.Base64

/**
 * Sign in with Solana (SIWS), checked on the Tailguard backend:
 * 1. `GET /api/siws/nonce` returns the whole sign-in payload (domain, statement, a one-time nonce, issue and
 *    expiry times). The app passes it to the wallet unchanged.
 * 2. The wallet shows it, the user approves, and the wallet signs the SIWS message it built from the payload.
 * 3. `POST /api/siws/verify` sends the signed message and signature. The backend takes the public key from the
 *    address in the message, verifies the ed25519 signature, the domain, the nonce and the expiry, and returns a
 *    short-lived session token.
 * The session unlocks the routes that use the paid CoinGecko plan (wallet balances, top holders) and the
 * server-side Seeker Genesis Token check.
 */
@Serializable
data class SiwsChallenge(
    val domain: String,
    val statement: String? = null,
    val uri: String? = null,
    val version: String? = null,
    val chainId: String? = null,
    val nonce: String,
    val issuedAt: String,
    val expirationTime: String? = null,
)

@Serializable
data class SiwsVerifyRequest(val address: String?, val signedMessage: String, val signature: String)

@Serializable
data class SiwsVerifyResponse(val address: String, val session: String, val expiresAt: String)

/** `GET /api/seeker/sgt`: does the signed-in wallet hold a Seeker Genesis Token (checked on the server)? */
@Serializable
data class SgtResponse(
    val address: String? = null,
    val status: String,
    val mint: String? = null,
    val checkedAt: String? = null,
    val source: String? = null,
)

/** A verified sign-in. [token] goes in `Authorization: Bearer` on the routes that need it. */
data class Session(val address: String, val token: String, val expiresAtMs: Long) {
    fun isValid(nowMs: Long): Boolean = nowMs < expiresAtMs - 60_000 && token.isNotBlank()
}

object SignInProof {
    private const val SIGNATURE_BYTES = 64

    /**
     * Wallets return the signature either detached (64 bytes) or as a "signed payload" (message followed by the
     * 64-byte signature; the Day 1 note in HANDOFF.md). Returns the bare message and the 64-byte signature.
     */
    fun normalize(signedMessage: ByteArray, signature: ByteArray): Pair<ByteArray, ByteArray> {
        val sig = if (signature.size > SIGNATURE_BYTES) signature.copyOfRange(signature.size - SIGNATURE_BYTES, signature.size) else signature
        val message = if (sig.size == SIGNATURE_BYTES && signedMessage.size > SIGNATURE_BYTES &&
            signedMessage.copyOfRange(signedMessage.size - SIGNATURE_BYTES, signedMessage.size).contentEquals(sig)
        ) {
            signedMessage.copyOfRange(0, signedMessage.size - SIGNATURE_BYTES)
        } else {
            signedMessage
        }
        return message to sig
    }

    fun verifyRequest(address: String?, signedMessage: ByteArray, signature: ByteArray): SiwsVerifyRequest {
        val (message, sig) = normalize(signedMessage, signature)
        val b64 = Base64.getEncoder()
        return SiwsVerifyRequest(address, b64.encodeToString(message), b64.encodeToString(sig))
    }

    fun session(response: SiwsVerifyResponse): Session =
        Session(response.address, response.session, Instant.parse(response.expiresAt).toEpochMilli())
}

/** The backend's sign-in endpoints and the Seeker Genesis Token check. */
class AuthApi(
    private val baseUrl: String,
    private val client: OkHttpClient = OkHttpFetcher.defaultClient(),
) {
    suspend fun challenge(): SiwsChallenge = call(Request.Builder().url(url(ApiPaths.SIWS_NONCE)).get().build()) {
        TailguardJson.decodeFromString(SiwsChallenge.serializer(), it)
    }

    suspend fun verify(request: SiwsVerifyRequest): SiwsVerifyResponse {
        val body = TailguardJson.encodeToString(SiwsVerifyRequest.serializer(), request).toRequestBody(JSON)
        return call(Request.Builder().url(url(ApiPaths.SIWS_VERIFY)).post(body).build()) {
            TailguardJson.decodeFromString(SiwsVerifyResponse.serializer(), it)
        }
    }

    suspend fun seekerGenesisToken(session: Session): SgtResponse = call(
        Request.Builder().url(url(ApiPaths.SEEKER_SGT)).header("Authorization", "Bearer ${session.token}").get().build(),
    ) { TailguardJson.decodeFromString(SgtResponse.serializer(), it) }

    private fun url(path: String) = baseUrl.trimEnd('/') + path

    private suspend fun <T> call(request: Request, parse: (String) -> T): T = withContext(Dispatchers.IO) {
        val withAccept = request.newBuilder().header("Accept", "application/json").build()
        client.newCall(withAccept).execute().use { response ->
            val text = response.body.string()
            if (!response.isSuccessful) throw OkHttpFetcher.apiError(response.code, text)
            parse(text)
        }
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
