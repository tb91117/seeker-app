package app.tailguard

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.withResumed
import app.tailguard.data.ApiException
import app.tailguard.data.Session
import app.tailguard.data.SignInProof
import com.solanamobile.seekerconnect.DappIdentity
import com.solanamobile.seekerconnect.SeekerConnect
import com.solanamobile.seekerconnect.SeekerConnectConfig
import com.solanamobile.seekerconnect.SeekerConnectException
import com.solanamobile.seekerconnect.SeekerSignInPayload
import com.solanamobile.seekerconnect.android.MwaSeekerLink
import com.solanamobile.seekerconnect.android.SharedPreferencesAuthorizationCache
import com.solanamobile.seekerconnect.compose.SeekerConnectDialogState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

/** The server-side Seeker Genesis Token check for the signed-in wallet. */
sealed interface SgtState {
    data object NotChecked : SgtState
    data object Checking : SgtState
    data class Found(val mint: String?) : SgtState
    data object NotFound : SgtState
    data class Failed(val message: String) : SgtState
}

data class WalletUiState(
    /** The wallet account the app is authorized for (from Seeker Connect). */
    val address: String? = null,
    /** A sign-in the backend verified (SIWS). */
    val session: Session? = null,
    val isLoading: Boolean = false,
    val message: String? = null,
    val sgt: SgtState = SgtState.NotChecked,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    val dialogs = SeekerConnectDialogState()

    // Mainnet: Tailguard reads mainnet data and only asks the wallet to sign a sign-in message (no transactions).
    private val seekerConnect = SeekerConnect(
        SeekerConnectConfig(
            identity = DappIdentity(AppIdentity.NAME, AppIdentity.IDENTITY_URI, AppIdentity.ICON_URI),
            chain = "solana:mainnet",
        ),
        MwaSeekerLink(application),
        // Its own cache name: an authorization stored by an older devnet build is never reused (the Fake Wallet
        // refuses to reauthorize a devnet token for mainnet and the app showed "Connection declined").
        SharedPreferencesAuthorizationCache(application, "SeekerConnectAuthorizationCache.mainnet"),
        dialogs,
    )

    private val _uiState = MutableStateFlow(WalletUiState())
    val uiState: StateFlow<WalletUiState> = _uiState.asStateFlow()

    init {
        AppGraph.loadSession(application)
        seekerConnect.authorization
            .onEach { authorization -> _uiState.update { it.copy(address = authorization?.accounts?.firstOrNull()?.address) } }
            .launchIn(viewModelScope)
        AppGraph.session
            .onEach { session -> _uiState.update { it.copy(session = session) } }
            .launchIn(viewModelScope)
        viewModelScope.launch { runCatching { seekerConnect.restore() } }
        AppGraph.session.value?.let { checkSgt(it) }
    }

    /**
     * Connect and sign in with one wallet approval: the backend issues the sign-in payload (with a one-time
     * nonce), the wallet signs it, and the backend verifies the signature before it issues a session.
     */
    fun signIn(host: ComponentActivity) = host.lifecycleScope.launch {
        perform {
            val api = AppGraph.authApi()
            val challenge = api.challenge()
            val result = seekerConnect.signIn(
                host,
                SeekerSignInPayload(
                    domain = challenge.domain,
                    statement = challenge.statement,
                    uri = challenge.uri,
                    version = challenge.version,
                    chainId = challenge.chainId,
                    nonce = challenge.nonce,
                    issuedAt = challenge.issuedAt,
                    expirationTime = challenge.expirationTime,
                ),
            )
            // The wallet hands the result back while Tailguard is still behind it, and Android blocks the network
            // of an app in the background ("network access blocked" in logcat on the API 35 emulator): wait until
            // Tailguard is in front again, then send the proof (retried briefly while the block lifts).
            host.withResumed { }
            val proof = SignInProof.verifyRequest(result.address, result.signedMessage, result.signature)
            val verified = retryOnNetworkError { api.verify(proof) }
            val session = SignInProof.session(verified)
            AppGraph.saveSession(getApplication(), session)
            checkSgt(session)
            null // the wallet card itself says the server verified the signature
        }
    }

    fun signOut() = viewModelScope.launch {
        AppGraph.saveSession(getApplication(), null)
        _uiState.update { it.copy(sgt = SgtState.NotChecked) }
        perform { seekerConnect.disconnect(); "Signed out." }
    }

    /** Forgets the wallet authorization without a session (e.g. one the wallet no longer accepts). */
    fun forgetWallet() = viewModelScope.launch {
        perform { seekerConnect.disconnect(); "Wallet disconnected." }
    }

    fun retrySgt() {
        AppGraph.session.value?.let { checkSgt(it) }
    }

    private fun checkSgt(session: Session) {
        viewModelScope.launch {
            _uiState.update { it.copy(sgt = SgtState.Checking) }
            val state = try {
                val result = retryOnNetworkError(attempts = 3) { AppGraph.authApi().seekerGenesisToken(session) }
                when (result.status) {
                    "found" -> SgtState.Found(result.mint)
                    "not_found" -> SgtState.NotFound
                    else -> SgtState.Failed("unexpected answer")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.needsSignIn) AppGraph.saveSession(getApplication(), null)
                SgtState.Failed(e.message ?: "HTTP ${e.status}")
            } catch (e: Exception) {
                SgtState.Failed(e.message ?: e.javaClass.simpleName)
            }
            _uiState.update { it.copy(sgt = state) }
        }
    }

    /** Retries [block] on network errors (not on server answers), waiting a little longer each time. */
    private suspend fun <T> retryOnNetworkError(attempts: Int = 4, block: suspend () -> T): T {
        var last: IOException? = null
        repeat(attempts) { attempt ->
            try {
                return block()
            } catch (e: ApiException) {
                throw e
            } catch (e: IOException) {
                last = e
                if (attempt < attempts - 1) delay(600L * (attempt + 1))
            }
        }
        throw checkNotNull(last)
    }

    private suspend fun perform(action: suspend () -> String?) {
        _uiState.update { it.copy(isLoading = true, message = null) }
        try {
            val message = action()
            _uiState.update { it.copy(message = message) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SeekerConnectException) {
            _uiState.update { it.copy(message = "Wallet: ${e.code.name.lowercase().replace('_', ' ')}") }
        } catch (e: ApiException) {
            _uiState.update { it.copy(message = "Sign-in not accepted by the server: ${e.message}") }
        } catch (e: IOException) {
            _uiState.update { it.copy(message = "Couldn't reach the Tailguard server: ${e.message ?: "network error"}") }
        } catch (e: Exception) {
            _uiState.update { it.copy(message = "Sign-in failed: ${e.message ?: e.javaClass.simpleName}") }
        } finally {
            _uiState.update { it.copy(isLoading = false) }
        }
    }
}
