package com.niki914.zafiro.app.ui.content

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.niki914.uikit.button.ZafiroTonalButton
import com.niki914.uikit.dialog.ZafiroDialog
import com.niki914.uikit.dialog.ZafiroDialogButton
import com.niki914.uikit.textfield.ZafiroOutlinedTextField
import com.niki914.zafiro.api.util.runCatchingCancellable
import com.niki914.zafiro.app.R
import com.niki914.zafiro.app.ui.helper.ZafiroToast
import com.niki914.zafiro.app.ui.model.DisplayConnectionEffect
import com.niki914.zafiro.app.ui.model.DisplayConnectionIntent
import com.niki914.zafiro.app.ui.model.DisplayConnectionViewModel

@Composable
internal fun DisplayConnectionDialog(vm: DisplayConnectionViewModel) {
    val state by vm.uiStateFlow.collectAsState()
    val context = LocalContext.current
    val send = vm::sendIntent
    val close = { send(DisplayConnectionIntent.Close) }
    LaunchedEffect(vm, context) {
        vm.uiEffect.collect { effect ->
            when (effect) {
                DisplayConnectionEffect.DeveloperSettings -> runCatchingCancellable {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                }.onFailure { ZafiroToast.show(R.string.vd_developer_settings) }
            }
        }
    }
    if (!state.visible) return
    val wirelessSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    ZafiroDialog(
        visible = true,
        title = { Text(stringResource(R.string.vd_connection), style = MaterialTheme.typography.titleLarge) },
        onDismissRequest = close,
        actions = {
            ZafiroDialogButton(stringResource(R.string.crash_dialog_close), onClick = close)
            ZafiroDialogButton(
                text = stringResource(if (state.wireless && state.pairing) R.string.vd_pair else R.string.vd_connect),
                onClick = { send(DisplayConnectionIntent.Connect) },
                enabled = state.canConnect && (!state.wireless || wirelessSupported),
                isPrimary = true,
            )
        },
        content = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(if (state.wireless) R.string.vd_wireless else R.string.vd_shizuku),
                    style = MaterialTheme.typography.titleMedium)
                if (wirelessSupported || state.wireless) {
                    ZafiroTonalButton(
                        text = stringResource(if (state.wireless) R.string.vd_use_shizuku else R.string.vd_use_wireless),
                        onClick = { send(DisplayConnectionIntent.Switch) },
                        enabled = !state.busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (state.wireless && wirelessSupported) {
                    Text(stringResource(R.string.vd_pair_help), style = MaterialTheme.typography.bodyMedium)
                    ZafiroTonalButton(
                        text = stringResource(R.string.vd_developer_settings),
                        onClick = { send(DisplayConnectionIntent.DeveloperSettings) },
                        enabled = !state.busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    ZafiroOutlinedTextField(state.pairingPort, { send(DisplayConnectionIntent.PairingPort(it)) },
                        modifier = Modifier.fillMaxWidth(), placeholder = stringResource(R.string.vd_pair_port), singleLine = true, enabled = !state.busy)
                    ZafiroOutlinedTextField(state.code, { send(DisplayConnectionIntent.Code(it)) },
                        modifier = Modifier.fillMaxWidth(), placeholder = stringResource(R.string.vd_pair_code), singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), enabled = !state.busy)
                    ZafiroOutlinedTextField(state.connectPort, { send(DisplayConnectionIntent.ConnectPort(it)) },
                        modifier = Modifier.fillMaxWidth(), placeholder = stringResource(R.string.vd_connect_port), singleLine = true, enabled = !state.busy)
                }
                if (!wirelessSupported) Text(stringResource(R.string.vd_old_android))
                val message = if (state.busy) R.string.vd_connecting else state.message
                if (message != null) Text(stringResource(message), style = MaterialTheme.typography.bodyMedium)
                if (wirelessSupported) {
                    Text(stringResource(state.accessibility), style = MaterialTheme.typography.bodyMedium)
                    ZafiroTonalButton(
                        text = stringResource(R.string.vd_access_settings),
                        onClick = { send(DisplayConnectionIntent.AccessibilitySettings) },
                        enabled = !state.busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                ZafiroTonalButton(
                    text = stringResource(R.string.vd_retry),
                    onClick = { send(DisplayConnectionIntent.Retry) },
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
    )
}
