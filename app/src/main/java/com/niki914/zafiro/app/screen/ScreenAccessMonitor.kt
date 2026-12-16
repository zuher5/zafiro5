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
import com.niki914.zafiro.api.AgentControl
import com.niki914.zafiro.api.model.AgentState
import com.niki914.zafiro.api.util.runCatchingCancellable
import com.niki914.zafiro.business.permission.Permission
import com.niki914.zafiro.business.permission.PermissionManager
import com.niki914.zafiro.business.permission.PermissionState
import com.niki914.zafiro.repo.XRepo
import com.niki914.zafiro.service.requireService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

internal class ScreenAccessNotice(val error: String? = null)

internal object ScreenAccessMonitor {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val permissions: PermissionManager get() = requireService()
    private val events = MutableStateFlow(0L)
    val changes = events.asStateFlow()
    private val sessions = ConcurrentHashMap<String, Job>()
    private val notices = MutableStateFlow<Map<String, ScreenAccessNotice>>(emptyMap())
    val feedback = notices.asStateFlow()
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
        restart = { permissions.restartAccessibilityConnection() },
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

    fun forget(owner: String) {
        sessions.remove(owner)?.cancel()
        notices.update { it - owner }
    }

    fun report(owner: String, error: String?) {
        notices.update { if (error == null) it - owner else it + (owner to ScreenAccessNotice(error)) }
    }

    suspend fun waitForAccess(owner: String?): String? {
        if (owner == null) return readiness.await()
        val waiting = ScreenAccessNotice()
        notices.update { it + (owner to waiting) }
        var failure: String? = null
        return try {
            readiness.await().also { failure = it }
        } finally {
            notices.update { entries ->
                when {
                    entries[owner] !== waiting -> entries
                    failure == null -> entries - owner
                    else -> entries + (owner to ScreenAccessNotice(failure))
                }
            }
        }
    }

    // A turn can lose its service while the model is thinking between two screen operations.
    fun watchTurn(owner: String, agent: AgentControl) {
        if (sessions.containsKey(owner)) return
        val observer = scope.launch(start = CoroutineStart.LAZY) {
            val watcher = launch {
                SystemAccessibilityDriver.generation.collect {
                    val current = status()
                    if (!current.connected && current.automatic && current.blocked() == null) waitForAccess(owner)
                }
            }
            agent.status.first { it is AgentState.Idle || it is AgentState.Stopping }
            watcher.cancel()
        }
        if (sessions.putIfAbsent(owner, observer) == null) {
            observer.invokeOnCompletion { sessions.remove(owner, observer) }
            observer.start()
        } else observer.cancel()
    }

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
            combine(SystemAccessibilityDriver.generation, XRepo.phoneUseConsentGrantedSetting) { _, consent ->
                consent
            }.collect { consent ->
                AppScreens.invalidateNodes()
                if (!consent) sessions.keys.toList().forEach(::forget)
                refresh()
            }
        }
        scope.launch { XRepo.accessibilityAutoRecoverySetting.collect { refresh() } }
        scope.launch {
            ensureLoaded()
            changes.collect {
                val current = status()
                if (!current.ready && current.consent && current.unlocked && current.automatic &&
                    current.shizuku == PermissionState.GRANTED && current.blocked() == null) {
                    readiness.await()
                }
            }
        }
        scope.launch {
            ensureLoaded()
            changes.collect {
                readiness.changed()
                val current = status()
                notices.update { entries ->
                    entries.filterValues { notice ->
                        when (notice.error) {
                            null, "DISPLAY_TREE_UNSUPPORTED" -> true
                            "CONSENT_DENIED" -> !current.consent
                            "SHIZUKU_DENIED", "SHIZUKU_UNAVAILABLE" -> current.shizuku != PermissionState.GRANTED
                            "DEVICE_LOCKED" -> !current.unlocked
                            "OVERLAY_REQUIRED" -> permissions.status(Permission.OVERLAY) != PermissionState.GRANTED
                            else -> !current.ready
                        }
                    }
                }
                if (current.blocked() != null) AppScreens.invalidateNodes()
                if (current.shizuku != PermissionState.GRANTED) AppScreens.checkController()
            }
        }
    }
}
