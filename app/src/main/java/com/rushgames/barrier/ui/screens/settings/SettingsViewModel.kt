package com.rushgames.barrier.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rushgames.barrier.data.datastore.BarrierPreferences
import com.rushgames.barrier.data.model.User
import com.rushgames.barrier.data.model.StoredDataRecoveryReporter
import com.rushgames.barrier.data.repository.AuthRepository
import com.rushgames.barrier.data.repository.CloudSyncRepository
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
    val storageRecoveryNotice: String? = null,
    val financialAppExclusions: Set<String> = emptySet()
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val prefs: BarrierPreferences,
    private val authRepository: AuthRepository,
    private val cloudSyncRepository: CloudSyncRepository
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
            val accountAndExclusionSettings = combine(
                authRepository.currentUser,
                prefs.storageRecoveryNotice,
                prefs.financialAppExclusions
            ) { user, recoveryNotice, financialExclusions ->
                Triple(user, recoveryNotice, financialExclusions)
            }

            combine(visualAndProtectionSettings, accountAndExclusionSettings) { settings, account ->
                SettingsUiState(
                    theme = settings.first,
                    strictModeGlobal = settings.second,
                    adultProtection = settings.third,
                    currentUser = account.first,
                    storageRecoveryNotice = account.second,
                    financialAppExclusions = account.third
                )
            }.collect { _uiState.value = it }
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

    fun toggleFinancialAppExclusion(packageName: String) = viewModelScope.launch {
        val current = _uiState.value.financialAppExclusions
        val updated = if (packageName in current) current - packageName else current + packageName
        prefs.setFinancialAppExclusions(updated)
    }

    fun syncCloudData() {
        val user = _uiState.value.currentUser ?: return
        viewModelScope.launch {
            val res = cloudSyncRepository.syncUserDataToCloud(user.id)
            _uiState.update { it.copy(syncMessage = res.message) }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            authRepository.signOut()
        }
    }
}
