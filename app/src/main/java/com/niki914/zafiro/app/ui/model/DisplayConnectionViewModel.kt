package com.niki914.zafiro.app.ui.model

import androidx.annotation.StringRes
import androidx.lifecycle.viewModelScope
import com.niki914.uikit.base.ComposeMVIViewModel
import com.niki914.zafiro.api.util.runCatchingCancellable
import com.niki914.zafiro.app.R
import com.niki914.zafiro.app.screen.AppScreens
import com.niki914.zafiro.app.screen.RecoveryState
import com.niki914.zafiro.app.screen.ScreenAccessMonitor
import com.niki914.zafiro.business.permission.Permission
import com.niki914.zafiro.business.permission.PermissionManager
import com.niki914.zafiro.business.permission.PermissionState
import com.niki914.zafiro.repo.XRepo
import com.niki914.zafiro.service.requireService
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

internal data class DisplayConnectionState(
    val visible: Boolean = false,
    val confirming: Boolean = false,
    val requesting: Boolean = false,
    val pendingActivation: Boolean = false,
    val shizuku: PermissionState = PermissionState.UNKNOWN,
    val consent: Boolean = false,
    val automatic: Boolean = false,
    val connected: Boolean = false,
    val accessibility: Boolean = false,
    val overlay: Boolean = false,
    val landscape: Boolean = false,
    val recovery: RecoveryState = RecoveryState(),
    val error: String? = null,
) {
    @get:StringRes val summary get() = when (shizuku) {
        PermissionState.GRANTED -> R.string.vd_shizuku_ready
        PermissionState.DENIED_BY_USER -> R.string.vd_shizuku_denied
        else -> R.string.vd_shizuku_off
    }
}

internal sealed interface DisplayConnectionIntent {
    data object Open : DisplayConnectionIntent
    data object Close : DisplayConnectionIntent
    data object Authorize : DisplayConnectionIntent
    data object Consent : DisplayConnectionIntent
    data class Confirm(val agree: Boolean) : DisplayConnectionIntent
    data object Automatic : DisplayConnectionIntent
    data object Activate : DisplayConnectionIntent
    data object Orientation : DisplayConnectionIntent
    data object AccessibilitySettings : DisplayConnectionIntent
    data object OverlaySettings : DisplayConnectionIntent
    data object Refresh : DisplayConnectionIntent
}

internal enum class DisplayConnectionEffect { Accessibility, Overlay, Shizuku }

internal class DisplayConnectionViewModel :
    ComposeMVIViewModel<DisplayConnectionIntent, DisplayConnectionState, DisplayConnectionEffect>() {
    private var activation: Job? = null
    private var authorization: Job? = null
    private val permissions: PermissionManager get() = requireService()

    override fun initUiState() = DisplayConnectionState()

    init {
        viewModelScope.launch {
            ScreenAccessMonitor.ensureLoaded()
            combine(ScreenAccessMonitor.changes, AppScreens.recovery, XRepo.virtualDisplayLandscapeSetting) {
                    _, recovery, landscape -> recovery to landscape
            }.collect { (recovery, landscape) ->
                val status = ScreenAccessMonitor.status()
                val overlay = permissions.status(Permission.OVERLAY) == PermissionState.GRANTED
                updateState {
                    copy(
                        shizuku = status.shizuku,
                        consent = status.consent,
                        automatic = status.automatic,
                        connected = status.connected && status.accessibility == PermissionState.GRANTED,
                        accessibility = status.accessibility == PermissionState.GRANTED,
                        overlay = overlay,
                        landscape = landscape,
                        recovery = recovery,
                        error = if (status.ready) null else error,
                    )
                }
                continueActivation()
            }
        }
    }

    override suspend fun handleIntent(intent: DisplayConnectionIntent) {
        when (intent) {
            DisplayConnectionIntent.Open -> {
                updateState { copy(visible = true, error = null) }
                ScreenAccessMonitor.refresh()
            }
            DisplayConnectionIntent.Close -> {
                authorization?.cancel()
                cancelActivation()
                updateState { copy(visible = false, confirming = false, requesting = false) }
            }
            DisplayConnectionIntent.Authorize -> when (currentState.shizuku) {
                PermissionState.GRANTED -> ScreenAccessMonitor.refresh()
                PermissionState.DENIED_BY_USER -> authorize()
                else -> sendEffect(DisplayConnectionEffect.Shizuku)
            }
            DisplayConnectionIntent.Consent -> {
                if (currentState.consent) {
                    cancelActivation()
                    XRepo.setPhoneUseConsentGranted(false)
                } else updateState { copy(confirming = true) }
            }
            is DisplayConnectionIntent.Confirm -> {
                updateState { copy(confirming = false) }
                if (intent.agree) XRepo.setPhoneUseConsentGranted(true)
            }
            DisplayConnectionIntent.Automatic -> {
                if (!currentState.consent) return
                if (currentState.automatic) {
                    cancelActivation()
                    XRepo.setAccessibilityAutoRecovery(false)
                } else {
                    XRepo.setAccessibilityAutoRecovery(true)
                    queueActivation()
                }
            }
            DisplayConnectionIntent.Activate -> queueActivation()
            DisplayConnectionIntent.Orientation -> XRepo.setVirtualDisplayLandscape(!currentState.landscape)
            DisplayConnectionIntent.AccessibilitySettings -> {
                cancelActivation()
                sendEffect(DisplayConnectionEffect.Accessibility)
            }
            DisplayConnectionIntent.OverlaySettings -> sendEffect(DisplayConnectionEffect.Overlay)
            DisplayConnectionIntent.Refresh -> ScreenAccessMonitor.refresh()
        }
    }

    private fun authorize() {
        if (authorization?.isActive == true) return
        authorization = viewModelScope.launch {
            updateState { copy(requesting = true) }
            try {
                permissions.request(Permission.SHIZUKU)
            } finally {
                updateState { copy(requesting = false) }
                ScreenAccessMonitor.refresh()
            }
        }
    }

    private fun cancelActivation() {
        activation?.cancel()
        updateState { copy(pendingActivation = false) }
    }

    private fun queueActivation() {
        if (!currentState.visible || !currentState.consent || currentState.connected) return
        updateState { copy(pendingActivation = true, error = null) }
        continueActivation()
    }

    private fun continueActivation() {
        val state = currentState
        if (!state.visible || !state.pendingActivation || !state.automatic) return
        if (state.connected || !state.consent) {
            updateState { copy(pendingActivation = false) }
            return
        }
        if (state.shizuku != PermissionState.GRANTED || activation?.isActive == true) return
        updateState { copy(pendingActivation = false) }
        activation = viewModelScope.launch {
            val failure = runCatchingCancellable { ScreenAccessMonitor.readiness.await(userActivation = true) }
                .getOrDefault("SERVICE_NOT_CONNECTED")
            updateState { copy(error = failure) }
            if (failure == null) AppScreens.clearAccessIssues()
            ScreenAccessMonitor.refresh()
        }
    }
}

@StringRes
internal fun displayError(code: String): Int = when (code) {
    "SHIZUKU_DENIED" -> R.string.vd_shizuku_denied
    "SHIZUKU_UNAVAILABLE" -> R.string.vd_shizuku_off
    "SHIZUKU_BIND_FAILED" -> R.string.vd_shizuku_bind
    "ACCESSIBILITY_UNAVAILABLE" -> R.string.vd_access_off
    "SERVICE_NOT_CONNECTED" -> R.string.vd_disconnected
    "CONSENT_DENIED" -> R.string.vd_agent
    "DEVICE_LOCKED" -> R.string.vd_locked
    "DISPLAY_TREE_UNSUPPORTED" -> R.string.vd_old_android
    "IN_USE_ON_MAIN" -> R.string.ui_virtual_display_app_in_use_on_main
    "APP_NOT_FOUND", "START_FAILED" -> R.string.ui_virtual_display_app_launch_failed
    "NO_CONVERSATION" -> R.string.ui_virtual_display_requires_conversation
    else -> R.string.ui_virtual_display_create_failed
}
