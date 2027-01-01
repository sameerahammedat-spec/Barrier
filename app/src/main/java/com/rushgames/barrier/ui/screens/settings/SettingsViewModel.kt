package com.rushgames.barrier.ui.screens.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rushgames.barrier.data.datastore.BarrierPreferences
import com.rushgames.barrier.data.model.User
import com.rushgames.barrier.data.model.StoredDataRecoveryReporter
import com.rushgames.barrier.data.repository.AuthRepository
import com.rushgames.barrier.data.repository.CloudSyncRepository
import com.rushgames.barrier.worker.CloudBackupWorkScheduler
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SettingsUiState(
    val theme: String = "system",
    val strictModeGlobal: Boolean = false,
    val adultProtection: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val currentUser: User? = null,
    val syncMessage: String? = null,
    val isSyncing: Boolean = false,
    val storageRecoveryNotice: String? = null,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val prefs: BarrierPreferences,
    private val authRepository: AuthRepository,
    private val cloudSyncRepository: CloudSyncRepository,
    @ApplicationContext private val appContext: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val visualAndProtectionSettings = combine(
                prefs.theme,
                prefs.strictModeGlobal,
                prefs.adultProtection
            ) { theme, strict, adult ->
                Triple(theme, strict, adult)
            }
            val accountSettings = combine(
                authRepository.currentUser,
                prefs.storageRecoveryNotice
            ) { user, recoveryNotice ->
                Pair(user, recoveryNotice)
            }

            combine(visualAndProtectionSettings, accountSettings) { settings, account ->
                SettingsUiState(
                    theme = settings.first,
                    strictModeGlobal = settings.second,
                    adultProtection = settings.third,
                    currentUser = account.first,
                    storageRecoveryNotice = account.second,
                )
            }.collect { next ->
                // Preserve transient sync progress/results while persisted settings emit.
                _uiState.update { current ->
                    current.copy(
                        theme = next.theme,
                        strictModeGlobal = next.strictModeGlobal,
                        adultProtection = next.adultProtection,
                        currentUser = next.currentUser,
                        storageRecoveryNotice = next.storageRecoveryNotice
                    )
                }
            }
        }
    }

    fun setTheme(theme: String) = viewModelScope.launch { prefs.setTheme(theme) }

    fun acknowledgeStorageRecovery() {
        viewModelScope.launch {
            prefs.clearStorageRecoveryNotice()
            StoredDataRecoveryReporter.acknowledgeAfterRepair()
        }
    }
    fun toggleStrictMode() = viewModelScope.launch { prefs.setStrictModeGlobal(!_uiState.value.strictModeGlobal) }
    fun toggleAdultProtection() = viewModelScope.launch { prefs.setAdultProtection(!_uiState.value.adultProtection) }

    fun syncCloudData() {
        if (_uiState.value.isSyncing) return
        val user = _uiState.value.currentUser ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true, syncMessage = "Syncing your blocklists…") }
            try {
                val res = cloudSyncRepository.syncUserDataToCloud(user.id)
                _uiState.update { it.copy(syncMessage = res.message) }
                if (res.isSuccess) {
                    CloudBackupWorkScheduler.schedule(appContext, user.id)
                } else {
                    CloudBackupWorkScheduler.scheduleRetry(appContext, user.id)
                }
            } finally {
                _uiState.update { it.copy(isSyncing = false) }
            }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            authRepository.signOut()
        }
    }
}
