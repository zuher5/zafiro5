// 保护：即使服务已连接也必须取得代理授权，等待期间撤销授权必须阻止操作。
package com.niki914.zafiro.app.screen

import com.niki914.xsettings.XSettings
import com.niki914.zafiro.api.AgentControl
import com.niki914.zafiro.api.Approver
import com.niki914.zafiro.api.model.AgentState
import com.niki914.zafiro.api.model.ApprovalDecision
import com.niki914.zafiro.api.model.ApprovalRequest
import com.niki914.zafiro.api.screen.ActResult
import com.niki914.zafiro.api.screen.ScreenAction
import com.niki914.zafiro.api.screen.ScreenImageUnavailable
import com.niki914.zafiro.api.screen.ScreenTreeUnavailable
import com.niki914.zafiro.app.screen.PhoneScreenAccess.Need
import com.niki914.zafiro.business.permission.Channel
import com.niki914.zafiro.business.permission.Permission
import com.niki914.zafiro.business.permission.PermissionManager
import com.niki914.zafiro.business.permission.PermissionResult
import com.niki914.zafiro.business.permission.PermissionScope
import com.niki914.zafiro.business.permission.PermissionState
import com.niki914.zafiro.service.ServiceRegistry
import com.niki914.zafiro.service.installService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class PhoneScreenAccessTest {
    private val consent = MutableStateFlow(false)
    private var decision: ApprovalDecision = ApprovalDecision.Deny
    private var asked = 0
    private var bound = true
    private var granted = true
    private var waiting: suspend () -> String? = { error("Unexpected recovery") }
    private val access = object : PhoneScreenAccess() {
        override suspend fun loadConsent() = Unit
        override fun connected() = bound
        override fun unlocked() = true
        override suspend fun awaitConnection() = waiting()
    }

    @Before
    fun install() {
        installService<XSettings>(object : XSettings {
            override val appLanguageTag = MutableStateFlow("")
            override val floatingBallAutoExpand = MutableStateFlow(false)
            override val phoneUseConsentGranted = consent
            override suspend fun setPhoneUseConsentGranted(granted: Boolean) { consent.value = granted }
        })
        installService<PermissionManager>(object : PermissionManager {
            override fun status(permission: Permission) =
                if (granted) PermissionState.GRANTED else PermissionState.DENIED_BY_USER
            override suspend fun request(permission: Permission): PermissionResult = error("Unexpected interactive request")
            override suspend fun request(permission: Permission, vararg channels: Channel): PermissionResult = error("Unexpected prompt")
            override fun applyScope(vararg channels: Channel): PermissionScope = error("Unexpected prompt")
        })
        installService<AgentControl>(object : AgentControl {
            override val status = MutableStateFlow<AgentState>(AgentState.Idle())
            override fun stop() = Unit
            override fun addApprover(approver: Approver) = Unit
            override fun removeApprover(approver: Approver) = Unit
            override suspend fun decideApproval(request: ApprovalRequest): ApprovalDecision {
                asked++
                return decision
            }
        })
    }

    @After fun clear() = ServiceRegistry.clearForTest()

    @Test fun evenAnAlreadyConnectedServiceCannotBypassConsent() = runTest {
        for (need in Need.entries) assertEquals("CONSENT_DENIED", access.prepare(need)?.code)
    }

    @Test fun agentCanUseDisplayFramesAndLaunchAppsWithConsentAlone() = runTest {
        bound = false
        granted = false
        decision = ApprovalDecision.Allow
        for (need in listOf(Need.VirtualDisplay, Need.OpenApp, Need.VirtualImage)) assertNull(access.prepare(need))
        assertEquals(1, asked)
    }

    @Test fun revokedAuthorizationBeatsAStaleConnection() = runTest {
        consent.value = true
        granted = false
        waiting = { "ACCESSIBILITY_UNAVAILABLE" }
        for (need in listOf(Need.Control, Need.Capture, Need.VirtualControl)) {
            assertEquals("ACCESSIBILITY_UNAVAILABLE", access.prepare(need)?.code)
        }
    }

    @Test fun anAcceptedConnectionRequestIsNotEnough() = runTest {
        consent.value = true
        bound = false
        waiting = { null }
        assertEquals("SERVICE_NOT_CONNECTED", access.prepare(Need.VirtualControl)?.code)
    }

    @Test fun withdrawalDuringConnectionBlocksInput() = runTest {
        consent.value = true
        bound = false
        waiting = { consent.value = false; bound = true; null }
        val screen = PhoneDisplayScreen(access = access)
        assertEquals(ActResult.Failed("CONSENT_DENIED", null), screen.act(ScreenAction.Key(4)))
    }

    @Test fun readsAndScreenshotsPreserveTheSpecificDenial() = runTest {
        val screen = PhoneDisplayScreen(access = access)
        val tree = runCatching { screen.snapshot() }.exceptionOrNull() as ScreenTreeUnavailable
        val image = runCatching { screen.image() }.exceptionOrNull() as ScreenImageUnavailable
        assertEquals("CONSENT_DENIED", tree.code)
        assertEquals("CONSENT_DENIED", image.code)
    }
}
