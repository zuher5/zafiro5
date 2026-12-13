package com.niki914.zafiro.app.screen

import com.niki914.zafiro.accessibility.port.A11yDisplayScreen
import com.niki914.zafiro.accessibility.driver.SystemAccessibilityDriver
import com.niki914.zafiro.accessibility.port.DefaultDisplayPort
import com.niki914.zafiro.accessibility.table.DisplayNodeTable
import com.niki914.zafiro.api.screen.ActResult
import com.niki914.zafiro.api.screen.ActionStatus
import com.niki914.zafiro.api.screen.ImageFrame
import com.niki914.zafiro.api.screen.NodeInfo
import com.niki914.zafiro.api.screen.PhoneScreenId
import com.niki914.zafiro.api.screen.PointerAction
import com.niki914.zafiro.api.screen.ScreenAction
import com.niki914.zafiro.api.screen.ScreenImageUnavailable
import com.niki914.zafiro.api.screen.ScreenInfo
import com.niki914.zafiro.api.screen.ScreenKind
import com.niki914.zafiro.api.screen.ScreenSnapshot
import com.niki914.zafiro.api.screen.ScreenTreeUnavailable
import com.niki914.zafiro.api.screen.ShowResult
import com.niki914.zafiro.api.screen.ShowTarget
import com.niki914.zafiro.api.screen.Target
import com.niki914.zafiro.app.ui.viewer.InAppPreviewBridge
import com.niki914.zafiro.business.permission.Permission
import com.niki914.zafiro.business.permission.PermissionManager
import com.niki914.zafiro.business.permission.PermissionState
import com.niki914.zafiro.service.requireService
import com.niki914.zafiro.chat.agentic.device.AppLauncher
import com.niki914.zafiro.chat.agentic.device.UriOpener

class PhoneDisplayScreen(
    port: DefaultDisplayPort = DefaultDisplayPort(),
    nodes: DisplayNodeTable = DisplayNodeTable(),
    private val access: PhoneScreenAccess = PhoneScreenAccess(),
) : A11yDisplayScreen(PhoneScreenId, ScreenKind.Phone, port, nodes) {

    private val pointer: PhonePointerPlay = PhonePointer.play
    private var nodeGeneration = SystemAccessibilityDriver.generation.value

    internal fun invalidateNodes() {
        nodes.clear()
        port.invalidateNodes()
    }

    private fun generation(): Long {
        val current = SystemAccessibilityDriver.generation.value
        if (nodeGeneration != current) {
            invalidateNodes()
            nodeGeneration = current
        }
        return current
    }

    private fun valid(expected: Long) = expected == SystemAccessibilityDriver.generation.value && access.authorized()

    fun info(): ScreenInfo {
        val (width, height) = port.getDisplayMetrics()
        return ScreenInfo(id, kind, width, height)
    }

    override suspend fun snapshot(): ScreenSnapshot {
        access.prepare(PhoneScreenAccess.Need.Control)?.let { denied ->
            throw ScreenTreeUnavailable(denied.message, denied.code)
        }
        val expected = generation()
        val snapshot = super.snapshot()
        if (!valid(expected)) {
            invalidateNodes()
            throw ScreenTreeUnavailable("Connection changed. Read again.", "NODE_STALE")
        }
        return snapshot
    }

    override suspend fun image(): ImageFrame {
        access.prepare(PhoneScreenAccess.Need.Capture)?.let { denied ->
            throw ScreenImageUnavailable(denied.code, denied.message)
        }
        val expected = generation()
        val frame = super.image()
        if (!valid(expected)) throw ScreenImageUnavailable("SERVICE_NOT_CONNECTED")
        return frame
    }

    override suspend fun act(action: ScreenAction): ActResult {
        access.prepare(PhoneScreenAccess.Need.Control)?.let { denied ->
            return ActResult.Failed(denied.code, null)
        }
        val expected = generation()
        return try {
            val result = dispatch(action, expected)
            if (valid(expected)) result else ActResult.Failed("ACTION_UNVERIFIED", null)
        } catch (_: ScreenTreeUnavailable) {
            ActResult.Failed("ACTION_UNVERIFIED", null)
        }
    }

    private suspend fun dispatch(action: ScreenAction, expected: Long): ActResult {
        if (requireService<PermissionManager>().status(Permission.OVERLAY) != PermissionState.GRANTED) {
            return super.act(action)
        }
        return when (val cue = phoneCue(action, ::locate)) {
            is PhoneCue.Reject -> ActResult.Failed(cue.code, null)
            PhoneCue.Skip -> super.act(action)
            is PhoneCue.Arrive -> pointer.afterArrival(cue.x.toFloat(), cue.y.toFloat()) {
                if (valid(expected)) super.act(action) else ActResult.Failed("NODE_STALE", null)
            }
            is PhoneCue.Glide -> pointer.glide(
                cue.x1.toFloat(),
                cue.y1.toFloat(),
                cue.x2.toFloat(),
                cue.y2.toFloat(),
                cue.durationMs,
            ) {
                if (!valid(expected)) return@glide ActResult.Failed("NODE_STALE", null)
                acted(
                    port.inject(
                        PointerAction.Swipe(cue.x1, cue.y1, cue.x2, cue.y2, cue.durationMs),
                    ),
                )
            }
        }
    }

    private fun locate(target: Target): Pair<Int, Int>? {
        return when (target) {
            is Target.Point -> target.x to target.y
            is Target.Node -> nodes.resolve(target.token)?.let(::centerOf)
        }
    }

    private suspend fun acted(status: ActionStatus): ActResult {
        return when (status) {
            ActionStatus.Done -> ActResult.Done(readSnapshot(), tabs = null)
            is ActionStatus.Failed -> ActResult.Failed(status.code, null)
        }
    }

    private fun centerOf(node: NodeInfo): Pair<Int, Int> {
        val bounds = node.bounds
        return (bounds.left + bounds.right) / 2 to (bounds.top + bounds.bottom) / 2
    }

    override suspend fun show(target: ShowTarget): ShowResult {
        access.prepare(PhoneScreenAccess.Need.OpenApp)?.let { denied ->
            return ShowResult.Failed(denied.code)
        }
        return when (target) {
            is ShowTarget.PackageName -> AppLauncher.launch(packageName = target.packageName, appName = null)
            is ShowTarget.Uri -> UriOpener.open(target.uri)
            is ShowTarget.InAppPreview -> showInAppPreview(target.url)
        }
    }

    private fun showInAppPreview(url: String): ShowResult {
        val trimmed = url.trim()
        if (trimmed.isBlank()) {
            return ShowResult.Failed("MISSING_REQUIRED_FIELD")
        }
        InAppPreviewBridge.open(trimmed)
        return ShowResult.Shown("Preview opened.")
    }
}
