package com.niki914.zafiro.app.screen

import com.niki914.xsettings.XSettings
import com.niki914.zafiro.accessibility.driver.SystemAccessibilityDriver
import com.niki914.zafiro.api.AgentControl
import com.niki914.zafiro.api.model.ApprovalDecision
import com.niki914.zafiro.api.model.ApprovalRequest
import com.niki914.zafiro.business.permission.Permission
import com.niki914.zafiro.business.permission.PermissionManager
import com.niki914.zafiro.business.permission.PermissionState
import com.niki914.zafiro.chat.agentic.currentAgentControl
import com.niki914.zafiro.chat.agentic.currentAgentConversationId
import com.niki914.zafiro.service.findService
import com.niki914.zafiro.service.requireService
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

open class PhoneScreenAccess {
    private val permissions: PermissionManager get() = requireService()
    private val settings: XSettings? get() = findService()

    private val consentGate = Mutex()
    protected open suspend fun loadConsent() = ScreenAccessMonitor.ensureLoaded()
    protected open fun unlocked() = ScreenAccessMonitor.unlocked()
    protected open fun connected() = SystemAccessibilityDriver.isConnected
    protected open suspend fun awaitConnection() = ScreenAccessMonitor.waitForAccess(currentAgentConversationId())

    internal fun consented() = settings?.phoneUseConsentGranted?.value == true && unlocked()
    internal fun authorized() = consented() && connected() &&
        permissions.status(Permission.ACCESSIBILITY) == PermissionState.GRANTED

    private suspend fun askConsent(): ApprovalDecision =
        (currentAgentControl() ?: findService<AgentControl>())?.decideApproval(ApprovalRequest.ScreenControlConsent)
            ?: ApprovalDecision.Deny

    enum class Need { Control, Capture, OpenApp, VirtualDisplay, VirtualImage, VirtualControl }

    open suspend fun prepare(need: Need): PhoneScreenDenial? {
        val owner = currentAgentConversationId()
        val denial = checkAccess(need)
        currentCoroutineContext().ensureActive()
        if (owner != null && (need == Need.Control || need == Need.Capture || need == Need.VirtualControl)) {
            ScreenAccessMonitor.report(owner, denial?.code)
            if (denial == null) currentAgentControl()?.let { ScreenAccessMonitor.watchTurn(owner, it) }
        }
        return denial
    }

    private suspend fun checkAccess(need: Need): PhoneScreenDenial? {
        loadConsent()
        if (!unlocked()) return denial("DEVICE_LOCKED")
        consentGate.withLock {
            if (settings?.phoneUseConsentGranted?.value != true) {
                if (askConsent() != ApprovalDecision.Allow) return denial("CONSENT_DENIED")
                settings?.setPhoneUseConsentGranted(true)
            }
        }
        if (!consented()) return denial("CONSENT_DENIED")
        when (need) {
            Need.OpenApp, Need.VirtualDisplay, Need.VirtualImage -> return null
            Need.Control, Need.Capture, Need.VirtualControl -> Unit
        }
        if (!authorized()) awaitConnection()?.let { return denial(it) }
        return when {
            !consented() -> denial("CONSENT_DENIED")
            permissions.status(Permission.ACCESSIBILITY) != PermissionState.GRANTED -> denial("ACCESSIBILITY_UNAVAILABLE")
            !connected() -> denial("SERVICE_NOT_CONNECTED")
            else -> null
        }
    }

    private fun denial(code: String) = PhoneScreenDenial(
        code,
        when (code) {
            "CONSENT_DENIED" -> "Screen control was not authorized. Stop and wait for the user."
            "DEVICE_LOCKED" -> "The device is locked. Wait for the user to unlock it."
            else -> "Screen control is unavailable ($code). Ask the user to check General > Screen control."
        },
    )
}

data class PhoneScreenDenial(
    val code: String,
    val message: String,
)
