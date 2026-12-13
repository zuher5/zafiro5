package com.niki914.zafiro.app.screen

import com.niki914.xsettings.XSettings
import com.niki914.zafiro.accessibility.driver.SystemAccessibilityDriver
import com.niki914.zafiro.api.AgentControl
import com.niki914.zafiro.api.model.ApprovalDecision
import com.niki914.zafiro.api.model.ApprovalRequest
import com.niki914.zafiro.api.util.runCatchingCancellable
import com.niki914.zafiro.business.permission.Permission
import com.niki914.zafiro.business.permission.PermissionManager
import com.niki914.zafiro.business.permission.PermissionState
import com.niki914.zafiro.service.findService
import com.niki914.zafiro.service.requireService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 屏幕控制、截图、应用启动与虚拟屏创建之前的知情同意与权限门。
 *
 * 无障碍驱动保持无状态，不认识同意书，也不申请权限。
 *
 * 门禁策略：
 * 1. 知情同意 [ensureConsent]：未获得 Phone Use 知情同意时，任何动作前置向用户弹窗审批。
 * 2. 权限与就绪：
 *    - [Need.Control]：读、点需要无障碍与悬浮窗权限，并等待驱动连接；
 *    - [Need.Capture]：截图需要无障碍权限，并等待驱动连接；
 *    - 虚拟屏只在读取节点和执行代理动作时等待无障碍，权限配置由用户发起；
 *    - [Need.OpenApp]：应用拉起仅需知情同意。
 */
open class PhoneScreenAccess(
    private val permissions: () -> PermissionManager = { requireService() },
    private val settings: () -> XSettings? = { findService() },
    private val askConsent: suspend () -> ApprovalDecision = {
        findService<AgentControl>()?.decideApproval(ApprovalRequest.ScreenControlConsent)
            ?: ApprovalDecision.Deny
    },
    private val connected: () -> Boolean = { SystemAccessibilityDriver.isConnected },
    private val waitUntilConnected: suspend () -> Boolean = { waitForDriverConnected(connected) },
    generation: StateFlow<Long> = SystemAccessibilityDriver.generation,
) {
    enum class Need { Control, Capture, OpenApp, VirtualDisplay, VirtualImage, VirtualControl }

    private val consentGate = Mutex()
    @Volatile private var declined = false
    internal val readiness = AccessibilityReadiness(generation, { permissions().accessibilityChanges() }) {
        when (permissions().status(Permission.ACCESSIBILITY)) {
            PermissionState.GRANTED -> if (connected()) AccessibilityStatus.Ready else AccessibilityStatus.Connecting
            PermissionState.DENIED_BY_USER -> AccessibilityStatus.Disabled
            else -> AccessibilityStatus.Unknown
        }
    }

    internal fun userRetry() {
        declined = false
        readiness.retry()
    }

    open suspend fun prepare(need: Need): PhoneScreenDenial? {
        ensureConsent()?.let { return it }
        when (need) {
            Need.OpenApp, Need.VirtualDisplay, Need.VirtualImage -> return null
            Need.VirtualControl -> return when (readiness.await()) {
                AccessibilityStatus.Ready -> null
                AccessibilityStatus.Disabled -> PhoneScreenDenial(
                    "ACCESSIBILITY_UNAVAILABLE", "Enable Accessibility for Zafiro from the virtual display controls.",
                )
                AccessibilityStatus.Unknown -> PhoneScreenDenial(
                    "ACCESSIBILITY_UNKNOWN", "Could not verify Accessibility. Check the virtual display controls.",
                )
                else -> PhoneScreenDenial(
                    "SERVICE_NOT_CONNECTED", "Accessibility is enabled but disconnected. Check the virtual display controls.",
                )
            }
            Need.Control, Need.Capture -> Unit
        }
        if (connected()) return null

        ensureOne(Permission.ACCESSIBILITY)
        if (need == Need.Control) ensureOne(Permission.OVERLAY)
        if (waitUntilConnected()) return null
        if (permissions().status(Permission.ACCESSIBILITY) != PermissionState.GRANTED) {
            return PhoneScreenDenial(
                code = "ACCESSIBILITY_UNAVAILABLE",
                message = "The Zafiro accessibility service is not available. " +
                    "Enable Zafiro in Settings > Accessibility, then retry.",
            )
        }
        return PhoneScreenDenial(
            code = "SERVICE_NOT_CONNECTED",
            message = "Accessibility is granted, but the service did not connect. Retry in a moment.",
        )
    }

    private suspend fun ensureConsent(): PhoneScreenDenial? = consentGate.withLock {
        val store = settings() ?: return unavailableSettings()
        if (store.phoneUseConsentGranted.value) return null
        // A service can receive a task before MainActivity hydrates the settings flows.
        if (runCatchingCancellable { store.readPhoneUseConsent() }.getOrElse { return unavailableSettings() }) return null
        if (declined || askConsent() != ApprovalDecision.Allow) {
            declined = true
            return PhoneScreenDenial("CONSENT_DENIED", "Screen control was declined. Wait for the user to retry.")
        }
        runCatchingCancellable { store.setPhoneUseConsentGranted(true) }.getOrElse { return unavailableSettings() }
        null
    }

    private fun unavailableSettings() = PhoneScreenDenial("SETTINGS_UNAVAILABLE", "Could not load or save Phone Use consent.")

    private suspend fun ensureOne(permission: Permission) {
        val manager = permissions()
        if (manager.status(permission) == PermissionState.GRANTED) return
        manager.request(permission)
    }
}

data class PhoneScreenDenial(
    val code: String,
    val message: String,
)

/** 授权后系统绑定无障碍服务是异步的。300ms 起步，最多再等 9 次。 */
internal suspend fun waitForDriverConnected(connected: () -> Boolean): Boolean {
    if (connected()) return true
    delay(300)
    repeat(9) {
        if (connected()) return true
        delay(300)
    }
    return connected()
}
