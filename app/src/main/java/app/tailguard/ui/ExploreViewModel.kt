package app.tailguard.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.tailguard.AppGraph
import app.tailguard.data.ApiException
import app.tailguard.data.ExplorePage
import app.tailguard.domain.ExploreList
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface ExploreListState {
    data object Loading : ExploreListState
    data class Loaded(val page: ExplorePage) : ExploreListState
    data class Failed(val message: String) : ExploreListState
}

data class ExploreUiState(
    val visible: Boolean = false,
    val list: ExploreList = ExploreList.TRENDING,
    val lists: Map<ExploreList, ExploreListState> = emptyMap(),
) {
    val current: ExploreListState get() = lists[list] ?: ExploreListState.Loading
}

/** Explore: trending and new Solana pools (CoinGecko), each with a quick pre-screen. */
class ExploreViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = AppGraph.exploreRepository(application)
    private val _state = MutableStateFlow(ExploreUiState())
    val state: StateFlow<ExploreUiState> = _state.asStateFlow()
    private val jobs = mutableMapOf<ExploreList, Job>()

    fun open() {
        _state.update { it.copy(visible = true) }
        if (_state.value.lists[_state.value.list] !is ExploreListState.Loaded) load(_state.value.list)
    }

    fun close() = _state.update { it.copy(visible = false) }

    fun select(list: ExploreList) {
        _state.update { it.copy(list = list) }
        if (_state.value.lists[list] !is ExploreListState.Loaded) load(list)
    }

    fun refresh() = load(_state.value.list)

    private fun load(list: ExploreList) {
        jobs[list]?.cancel()
        _state.update { it.copy(lists = it.lists + (list to ExploreListState.Loading)) }
        jobs[list] = viewModelScope.launch {
            val result = try {
                ExploreListState.Loaded(repository.load(list))
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                ExploreListState.Failed("The data service answered ${e.status}: ${e.message}")
            } catch (e: IOException) {
                ExploreListState.Failed("Couldn't reach the Tailguard server: ${e.message ?: e.javaClass.simpleName}")
            } catch (e: Exception) {
                ExploreListState.Failed("Couldn't read the list: ${e.message ?: e.javaClass.simpleName}")
            }
            _state.update { it.copy(lists = it.lists + (list to result)) }
        }
    }
}
