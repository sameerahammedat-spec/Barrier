package com.rushgames.barrier.ui.screens.protection

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rushgames.barrier.data.model.Session
import com.rushgames.barrier.data.datastore.BarrierPreferences
import com.rushgames.barrier.data.repository.SessionRepository
import com.rushgames.barrier.service.BarrierAccessibilityService
import com.rushgames.barrier.service.DeviceOwnerPackageSuspender
import com.rushgames.barrier.util.PermissionManager
import com.rushgames.barrier.util.DeviceAdminManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class ProtectionCenterUiState(
    val activeSession: Session? = null,
    val accessibilityEnabled: Boolean = false,
    val accessibilityServiceConnected: Boolean = false,
    val usageStatsPermission: Boolean = false,
    val overlayPermission: Boolean = false,
    val deviceOwnerActive: Boolean = false,
    val deviceOwnerEnforcementReady: Boolean = false,
    val adultProtectionEnabled: Boolean = false,
    val storageRecoveryNotice: String? = null
) {
    val sessionHasRules: Boolean
        get() = activeSession?.let { session ->
            session.allowedAppPackages.isNotEmpty() ||
                session.blockedAppPackages.isNotEmpty() ||
                session.appFilterMode != com.rushgames.barrier.data.model.AppFilterMode.NONE ||
                session.blocklistIds.isNotEmpty() ||
                session.blockedWebsites.isNotEmpty() ||
                session.allowedWebsites.isNotEmpty() ||
                session.blockAdultContent ||
                session.websiteFilterMode == com.rushgames.barrier.data.model.WebsiteFilterMode.ADULT_PROTECTION
        } == true

    private val sessionIsActive: Boolean
        get() = activeSession?.let { it.endTime > System.currentTimeMillis() } == true

    val sessionHasAppRules: Boolean
        get() = activeSession?.let {
            it.appFilterMode != com.rushgames.barrier.data.model.AppFilterMode.NONE ||
                it.allowedAppPackages.isNotEmpty() || it.blockedAppPackages.isNotEmpty() || it.blocklistIds.isNotEmpty()
        } == true

    val sessionHasWebsiteRules: Boolean
        get() = activeSession?.let {
            it.blocklistIds.isNotEmpty() || it.blockedWebsites.isNotEmpty() ||
                it.allowedWebsites.isNotEmpty() || it.blockAdultContent ||
                it.websiteFilterMode == com.rushgames.barrier.data.model.WebsiteFilterMode.ADULT_PROTECTION
        } == true

    val sessionRulesEnforced: Boolean
        get() = sessionIsActive && storageRecoveryNotice == null &&
            (((if (deviceOwnerActive) deviceOwnerEnforcementReady else usageStatsPermission && overlayPermission) && sessionHasAppRules) ||
                (accessibilityEnabled && accessibilityServiceConnected && sessionHasWebsiteRules))

    val globalAdultFilteringEnforced: Boolean
        get() = adultProtectionEnabled && accessibilityEnabled && accessibilityServiceConnected
}

@HiltViewModel
class ProtectionCenterViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    sessionRepository: SessionRepository,
    preferences: BarrierPreferences
) : ViewModel() {
    private val accessibilityEnabled = MutableStateFlow(false)
    private val usageStatsPermission = MutableStateFlow(false)
    private val overlayPermission = MutableStateFlow(false)
    private val deviceOwnerActive = MutableStateFlow(false)
    private val deviceOwnerEnforcementReady = MutableStateFlow(false)
    private val sessionClock = flow {
        while (true) {
            emit(Unit)
            delay(15_000)
        }
    }

    val uiState: StateFlow<ProtectionCenterUiState> =
        combine(
            sessionRepository.getActiveSession(),
            accessibilityEnabled,
            combine(usageStatsPermission, overlayPermission, deviceOwnerActive, deviceOwnerEnforcementReady) { usage, overlay, owner, ready ->
                listOf(usage, overlay, owner, ready)
            },
            BarrierAccessibilityService.connectionStatus,
            combine(preferences.adultProtection, preferences.storageRecoveryNotice, sessionClock) { adult, notice, _ ->
                adult to notice
            }
        ) { session, isAccessibilityEnabled, permissions, isServiceConnected, protectionState ->
            ProtectionCenterUiState(
                activeSession = session?.takeIf { it.endTime > System.currentTimeMillis() },
                accessibilityEnabled = isAccessibilityEnabled,
                accessibilityServiceConnected = isServiceConnected,
                usageStatsPermission = permissions[0],
                overlayPermission = permissions[1],
                deviceOwnerActive = permissions[2],
                deviceOwnerEnforcementReady = permissions[3],
                adultProtectionEnabled = protectionState.first,
                storageRecoveryNotice = protectionState.second
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = ProtectionCenterUiState()
        )

    fun refreshAccessibilityStatus() {
        usageStatsPermission.value = PermissionManager.hasUsageStatsPermission(context)
        overlayPermission.value = PermissionManager.hasOverlayPermission(context)
        val suspender = DeviceOwnerPackageSuspender(context)
        deviceOwnerActive.value = suspender.isDeviceOwner()
        val currentSessionId = uiState.value.activeSession?.id
        deviceOwnerEnforcementReady.value = suspender.isDeviceOwner() &&
            currentSessionId?.let(suspender::hasSuccessfulReconcile) == true
        val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        accessibilityEnabled.value = manager
            ?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .orEmpty()
            .any { service ->
                service.resolveInfo.serviceInfo.packageName == context.packageName &&
                    service.resolveInfo.serviceInfo.name == BarrierAccessibilityService::class.java.name
            }
    }
}
