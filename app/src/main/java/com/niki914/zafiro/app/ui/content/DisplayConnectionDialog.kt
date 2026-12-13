package com.niki914.zafiro.app.ui.content

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.niki914.uikit.control.ZafiroSwitch
import com.niki914.uikit.dialog.ZafiroDialog
import com.niki914.uikit.dialog.ZafiroDialogButton
import com.niki914.uikit.infra.component.SettingsListItem
import com.niki914.zafiro.api.util.runCatchingCancellable
import com.niki914.zafiro.app.R
import com.niki914.zafiro.app.ui.helper.ZafiroToast
import com.niki914.zafiro.app.ui.home.dialog.ConsentDialog
import com.niki914.zafiro.app.ui.model.DisplayConnectionEffect
import com.niki914.zafiro.app.ui.model.DisplayConnectionIntent
import com.niki914.zafiro.app.ui.model.DisplayConnectionState
import com.niki914.zafiro.app.ui.model.DisplayConnectionViewModel
import com.niki914.zafiro.app.ui.model.displayError
import com.niki914.zafiro.business.permission.PermissionState

@Composable
internal fun DisplayConnectionDialog(viewModel: DisplayConnectionViewModel) {
    val state by viewModel.uiStateFlow.collectAsState()
    val context = LocalContext.current
    LaunchedEffect(viewModel, context) {
        viewModel.uiEffect.collect { effect ->
            runCatchingCancellable {
                val intent = when (effect) {
                    DisplayConnectionEffect.Accessibility -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    DisplayConnectionEffect.Overlay -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.fromParts("package", context.packageName, null))
                    DisplayConnectionEffect.Shizuku -> requireNotNull(
                        context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api"),
                    )
                }
                context.startActivity(intent)
            }.onFailure { ZafiroToast.show(R.string.vd_open_failed) }
        }
    }
    if (!state.visible) return
    val send = viewModel::sendIntent
    if (state.confirming) {
        ConsentDialog(
            onAgree = { send(DisplayConnectionIntent.Confirm(true)) },
            onDeny = { send(DisplayConnectionIntent.Confirm(false)) },
            titleRes = R.string.screen_control_consent_title,
            bodyRes = R.string.vd_agent_consent,
            agreeRes = R.string.screen_control_consent_agree,
            denyRes = R.string.screen_control_consent_deny,
        )
        return
    }
    ZafiroDialog(
        visible = true,
        onDismissRequest = { send(DisplayConnectionIntent.Close) },
        title = { Text(stringResource(R.string.vd_connection), style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                SettingsListItem(
                    title = stringResource(state.summary),
                    enabled = !state.requesting,
                    showChevron = state.shizuku != PermissionState.GRANTED,
                    onClick = { send(DisplayConnectionIntent.Authorize) },
                )
                ConnectionToggle(stringResource(R.string.vd_agent), state.consent) { send(DisplayConnectionIntent.Consent) }
                ConnectionToggle(stringResource(R.string.vd_auto), state.automatic, state.consent,
                    stringResource(R.string.vd_auto_info)) { send(DisplayConnectionIntent.Automatic) }
                AccessibilityRow(state, send)
                SettingsListItem(
                    title = stringResource(R.string.vd_access_settings),
                    showChevron = true,
                    onClick = { send(DisplayConnectionIntent.AccessibilitySettings) },
                )
                SettingsListItem(
                    title = stringResource(if (state.overlay) R.string.vd_overlay_ready else R.string.vd_overlay_required),
                    showChevron = true,
                    onClick = { send(DisplayConnectionIntent.OverlaySettings) },
                )
                ConnectionToggle(stringResource(R.string.vd_landscape), state.landscape) {
                    send(DisplayConnectionIntent.Orientation)
                }
            }
        },
        actions = {
            ZafiroDialogButton(text = stringResource(R.string.vd_check),
                onClick = { send(DisplayConnectionIntent.Refresh) }, isPrimary = false)
            ZafiroDialogButton(text = stringResource(android.R.string.ok),
                onClick = { send(DisplayConnectionIntent.Close) }, isPrimary = true)
        },
    )
}

@Composable
private fun AccessibilityRow(state: DisplayConnectionState, send: (DisplayConnectionIntent) -> Unit) {
    val recovery = state.recovery
    val error = state.error ?: recovery.error
    val status = when {
        state.connected -> stringResource(R.string.vd_access_ready)
        state.pendingActivation -> stringResource(state.summary)
        recovery.running && recovery.attempt > 0 -> stringResource(R.string.vd_attempt, recovery.attempt)
        recovery.running -> stringResource(R.string.vd_access_wait)
        !state.accessibility -> stringResource(R.string.vd_access_off)
        error != null -> stringResource(displayError(error))
        else -> stringResource(R.string.vd_disconnected)
    }
    val retry = state.consent && state.automatic && !state.connected && !state.pendingActivation && !recovery.running
    SettingsListItem(
        title = status,
        summary = when {
            retry -> stringResource(if (state.accessibility) R.string.vd_retry else R.string.vd_reactivate)
            else -> null
        },
        currentState = if (!recovery.running && recovery.attempt > 0) "${recovery.attempt}/2" else null,
        showChevron = retry,
        onClick = if (retry) ({ send(DisplayConnectionIntent.Activate) }) else null,
    )
}

@Composable
private fun ConnectionToggle(
    title: String,
    checked: Boolean,
    enabled: Boolean = true,
    summary: String? = null,
    onToggle: () -> Unit,
) {
    SettingsListItem(
        title = title,
        summary = summary,
        enabled = enabled,
        trailingContent = { ZafiroSwitch(checked = checked, enabled = enabled, onCheckedChange = null) },
        onClick = onToggle,
    )
}
