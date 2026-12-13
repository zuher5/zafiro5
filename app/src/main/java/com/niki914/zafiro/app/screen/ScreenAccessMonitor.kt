package com.niki914.zafiro.app.screen

import android.app.Application
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import android.os.UserManager
import androidx.core.content.ContextCompat
import com.niki914.zafiro.accessibility.driver.SystemAccessibilityDriver
import com.niki914.zafiro.api.util.runCatchingCancellable
import com.niki914.zafiro.business.permission.Permission
import com.niki914.zafiro.business.permission.PermissionManager
import com.niki914.zafiro.business.permission.PermissionState
import com.niki914.zafiro.repo.XRepo
import com.niki914.zafiro.service.requireService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal object ScreenAccessMonitor {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val permissions: PermissionManager get() = requireService()
    private val events = MutableStateFlow(0L)
    val changes = events.asStateFlow()
    private val loaded by lazy {
        scope.async {
            runCatchingCancellable {
                XRepo.phoneUseConsentGranted()
                XRepo.accessibilityAutoRecovery()
                XRepo.virtualDisplayLandscape()
            }
        }
    }
    val readiness = AccessibilityReadiness(
        scope, changes, ::status,
        request = { activate -> permissions.requestAccessibilityConnection(activate) },
        now = SystemClock::elapsedRealtime,
    )

    suspend fun ensureLoaded() { loaded.await() }

    fun unlocked(): Boolean {
        val app = applicationContext()
        return app.getSystemService(UserManager::class.java)?.isUserUnlocked == true &&
            app.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == false
    }

    fun status(): ScreenAccessStatus {
        val manager = permissions
        val enabled = manager.status(Permission.ACCESSIBILITY)
        return ScreenAccessStatus(
            consent = XRepo.phoneUseConsentGrantedSetting.value,
            automatic = XRepo.accessibilityAutoRecoverySetting.value,
            unlocked = unlocked(),
            accessibility = if (enabled == PermissionState.UNKNOWN) manager.status(Permission.ACCESSIBILITY) else enabled,
            connected = SystemAccessibilityDriver.isConnected,
            shizuku = manager.status(Permission.SHIZUKU),
        )
    }

    fun refresh() { events.update { it + 1 } }

    fun start(app: Application) {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_USER_UNLOCKED)
        }
        ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) { refresh() }
        }, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        scope.launch { permissions.observeScreenPermissions().catch { refresh() }.collect { refresh() } }
        scope.launch {
            ensureLoaded()
            combine(
                SystemAccessibilityDriver.generation,
                XRepo.phoneUseConsentGrantedSetting,
                XRepo.accessibilityAutoRecoverySetting,
            ) { generation, consent, _ -> generation to consent }.collect { (_, consent) ->
                AppScreens.invalidateNodes()
                if (!consent) AppScreens.clearAccessIssues()
                refresh()
            }
        }
        scope.launch {
            ensureLoaded()
            changes.collect {
                readiness.changed()
                val current = status()
                if (current.ready) AppScreens.clearAccessIssues()
                if (current.blocked() != null) AppScreens.invalidateNodes()
                if (current.shizuku != PermissionState.GRANTED) AppScreens.checkController()
            }
        }
    }
}
