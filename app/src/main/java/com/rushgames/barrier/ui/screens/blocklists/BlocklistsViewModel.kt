package com.rushgames.barrier.ui.screens.blocklists

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rushgames.barrier.data.model.*
import com.rushgames.barrier.data.repository.BlocklistRepository
import com.rushgames.barrier.data.repository.SessionRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class BlocklistsUiState(
    val blocklists: List<Blocklist> = emptyList(),
    val protectedBlocklistIds: Set<Long> = emptySet(),
    val isLoading: Boolean = true,
    val isCreating: Boolean = false,
    val createError: String? = null
)

@HiltViewModel
class BlocklistsViewModel @Inject constructor(
    private val repository: BlocklistRepository,
    sessionRepository: SessionRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(BlocklistsUiState())
    val uiState: StateFlow<BlocklistsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            combine(repository.getAllBlocklists(), sessionRepository.getActiveSession()) { lists, activeSession ->
                val protectedIds = if (activeSession?.status == SessionStatus.ACTIVE && activeSession.isStrictMode) {
                    activeSession.blocklistIds.mapNotNull { it.toLongOrNull() }.toSet()
                } else emptySet()
                lists to protectedIds
            }.collect { (lists, protectedIds) ->
                _uiState.update {
                    it.copy(
                        blocklists = lists,
                        protectedBlocklistIds = protectedIds,
                        isLoading = false
                    )
                }
            }
        }
    }

    fun createBlocklist(name: String, category: BlocklistCategory, onCreated: () -> Unit) {
        val cleanName = name.trim()
        if (cleanName.isEmpty() || _uiState.value.isCreating) return

        viewModelScope.launch {
            _uiState.update { it.copy(isCreating = true, createError = null) }
            try {
                val duplicate = _uiState.value.blocklists.any {
                    it.name.equals(cleanName, ignoreCase = true)
                }
                if (duplicate) {
                    _uiState.update {
                        it.copy(isCreating = false, createError = "A blocklist with this name already exists.")
                    }
                    return@launch
                }

                val id = repository.createBlocklist(cleanName, category)
                if (id <= 0L) {
                    _uiState.update {
                        it.copy(isCreating = false, createError = "Barrier couldn't save this blocklist. Please try again.")
                    }
                    return@launch
                }

                _uiState.update { it.copy(isCreating = false, createError = null) }
                onCreated()
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Exception) {
                _uiState.update {
                    it.copy(
                        isCreating = false,
                        createError = cause.message?.takeIf(String::isNotBlank)
                            ?: "Couldn't create the blocklist. Check storage and try again."
                    )
                }
            }
        }
    }

    fun clearCreateError() {
        _uiState.update { it.copy(createError = null) }
    }

    fun deleteBlocklist(blocklist: Blocklist) = viewModelScope.launch {
        repository.deleteBlocklist(blocklist)
    }

    fun toggleEnabled(blocklist: Blocklist) = viewModelScope.launch {
        repository.setBlocklistEnabled(blocklist, !blocklist.isEnabled)
    }

    fun duplicateBlocklist(blocklist: Blocklist) = viewModelScope.launch {
        repository.createBlocklist("${blocklist.name} (copy)", blocklist.category)
    }
}
