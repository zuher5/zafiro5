package com.niki914.zafiro.app.ui.model

import android.os.Build
import androidx.annotation.StringRes
import androidx.lifecycle.viewModelScope
import com.niki914.shizuku.display.WirelessDebugging
import com.niki914.uikit.base.ComposeMVIViewModel
import com.niki914.zafiro.accessibility.driver.SystemAccessibilityDriver
import com.niki914.zafiro.api.util.runCatchingCancellable
import com.niki914.zafiro.app.R
import com.niki914.zafiro.app.screen.AppScreens
import com.niki914.zafiro.business.permission.Channel
import com.niki914.zafiro.business.permission.Permission
import com.niki914.zafiro.business.permission.PermissionManager
import com.niki914.zafiro.business.permission.PermissionState
import com.niki914.zafiro.repo.XRepo
import com.niki914.zafiro.service.requireService
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

internal data class DisplayConnectionState(
    val visible: Boolean = false,
    val savedWireless: Boolean = false,
    val wireless: Boolean = false,
    val busy: Boolean = false,
    val pairingPort: String = "",
    val code: String = "",
    val connectPort: String = "",
    @StringRes val accessibility: Int = R.string.vd_access_off,
    @StringRes val message: Int? = null,
) {
    val pairing get() = pairingPort.isNotEmpty() || code.isNotEmpty()
    val canConnect get() = !busy && (!wireless ||
        ((connectPort.isEmpty() || connectPort.toIntOrNull() in 1..65535) &&
            (!pairing || (code.length == 6 && pairingPort.toIntOrNull() in 1..65535 && pairingPort != connectPort))))

    override fun toString() = "DisplayConnectionState(visible=$visible, wireless=$wireless, busy=$busy)"
}

internal sealed interface DisplayConnectionIntent {
    data object Open : DisplayConnectionIntent
    data object Close : DisplayConnectionIntent
    data object Switch : DisplayConnectionIntent
    data object Connect : DisplayConnectionIntent
    data object DeveloperSettings : DisplayConnectionIntent
    data object AccessibilitySettings : DisplayConnectionIntent
    data object Retry : DisplayConnectionIntent
    data class PairingPort(val text: String) : DisplayConnectionIntent
    class Code(val text: String) : DisplayConnectionIntent
    data class ConnectPort(val text: String) : DisplayConnectionIntent
}

internal enum class DisplayConnectionEffect { DeveloperSettings }

internal class DisplayConnectionViewModel : ComposeMVIViewModel<DisplayConnectionIntent, DisplayConnectionState, DisplayConnectionEffect>() {
    private val permissions get() = requireService<PermissionManager>()
    private var operation: Job? = null
    private var monitor: Job? = null

    override fun initUiState() = DisplayConnectionState()

    init {
        viewModelScope.launch {
            val saved = XRepo.wirelessVirtualDisplay()
            updateState { if (visible) this else copy(savedWireless = saved, wireless = saved) }
        }
    }

    private fun updateAccessibility() {
        val status = when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.R -> R.string.vd_old_android
            permissions.status(Permission.ACCESSIBILITY) != PermissionState.GRANTED -> R.string.vd_access_off
            SystemAccessibilityDriver.isConnected -> R.string.vd_access_ready
            else -> R.string.vd_access_wait
        }
        updateState { copy(accessibility = status) }
    }

    override suspend fun handleIntent(intent: DisplayConnectionIntent) {
        if (currentState.busy && intent != DisplayConnectionIntent.Close) return
        when (intent) {
            DisplayConnectionIntent.Open -> {
                val saved = XRepo.wirelessVirtualDisplay()
                updateState { DisplayConnectionState(visible = true, savedWireless = saved, wireless = saved) }
                monitor?.cancel()
                monitor = viewModelScope.launch {
                    merge(permissions.accessibilityChanges(), SystemAccessibilityDriver.generation.map { Unit })
                        .collect { updateAccessibility() }
                }
            }
            DisplayConnectionIntent.Close -> {
                operation?.cancel()
                monitor?.cancel()
                updateState { DisplayConnectionState(savedWireless = savedWireless, wireless = savedWireless) }
            }
            DisplayConnectionIntent.Switch -> updateState {
                copy(wireless = !wireless, message = null, code = "", pairingPort = "", connectPort = "")
            }
            is DisplayConnectionIntent.Code -> updateState { copy(code = intent.text.digits(6), message = null) }
            is DisplayConnectionIntent.PairingPort -> updateState { copy(pairingPort = intent.text.digits(5), message = null) }
            is DisplayConnectionIntent.ConnectPort -> updateState { copy(connectPort = intent.text.digits(5), message = null) }
            DisplayConnectionIntent.DeveloperSettings -> sendEffect(DisplayConnectionEffect.DeveloperSettings)
            DisplayConnectionIntent.AccessibilitySettings -> {
                permissions.request(Permission.ACCESSIBILITY, Channel.JUMP_SETTINGS)
                AppScreens.retryAgentAccess()
                updateAccessibility()
            }
            DisplayConnectionIntent.Retry -> {
                AppScreens.retryAgentAccess()
                updateAccessibility()
                updateState { copy(message = R.string.vd_retry_done) }
            }
            DisplayConnectionIntent.Connect -> {
                val input = currentState
                if (!input.canConnect) return
                updateState { copy(busy = true, code = "", message = null) }
                operation = viewModelScope.launch {
                    val error = runCatchingCancellable { connect(input) }.getOrElse { "CONNECTION_FAILED" }
                    updateState {
                        copy(
                            busy = false,
                            savedWireless = if (error == null) input.wireless else savedWireless,
                            message = error?.let(::displayError) ?: R.string.vd_connected,
                        )
                    }
                }
            }
        }
    }

    private suspend fun connect(input: DisplayConnectionState): String? {
        if (input.wireless && input.pairing) {
            if (!WirelessDebugging.pair(input.pairingPort.toInt(), input.code)) return "PAIR_FAILED"
            updateState { copy(pairingPort = "") }
        } else if (!input.wireless && permissions.status(Permission.SHIZUKU) != PermissionState.GRANTED) {
            val result = permissions.request(Permission.SHIZUKU)
            if (result.finalState != PermissionState.GRANTED) {
                return if (result.finalState == PermissionState.DENIED_BY_USER) "SHIZUKU_DENIED" else "SHIZUKU_UNAVAILABLE"
            }
        }
        return AppScreens.configureConnection(input.wireless, input.connectPort.toIntOrNull())
    }

    private fun String.digits(limit: Int) = filter { it in '0'..'9' }.take(limit)
}

@StringRes internal fun displayError(code: String) = when (code) {
    "SHIZUKU_DENIED" -> R.string.vd_shizuku_denied
    "SHIZUKU_UNAVAILABLE" -> R.string.vd_shizuku_off
    "SHIZUKU_BIND_FAILED" -> R.string.vd_shizuku_bind
    "WIRELESS_UNSUPPORTED", "DISPLAY_TREE_UNSUPPORTED" -> R.string.vd_old_android
    "WIRELESS_UNAVAILABLE" -> R.string.vd_wireless_failed
    "PAIR_FAILED" -> R.string.vd_pair_failed
    "DISPLAY_IN_USE" -> R.string.vd_in_use
    "IN_USE_ON_MAIN" -> R.string.ui_virtual_display_app_in_use_on_main
    "START_FAILED", "APP_NOT_FOUND" -> R.string.ui_virtual_display_app_launch_failed
    "NO_CONVERSATION" -> R.string.ui_virtual_display_requires_conversation
    "ACCESSIBILITY_UNAVAILABLE" -> R.string.vd_access_off
    "SERVICE_NOT_CONNECTED" -> R.string.vd_access_wait
    else -> R.string.vd_display_failed
}
