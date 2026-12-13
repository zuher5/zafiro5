package com.niki914.zafiro.app.screen

import android.content.Context
import android.os.Build
import android.view.MotionEvent
import android.view.WindowManager
import com.niki914.shizuku.display.StartAppResult
import com.niki914.shizuku.display.VirtualDisplayController
import com.niki914.zafiro.accessibility.driver.SystemAccessibilityDriver
import com.niki914.zafiro.accessibility.port.A11yDisplayPort
import com.niki914.zafiro.accessibility.port.A11yDisplayScreen
import com.niki914.zafiro.accessibility.table.DisplayNodeTable
import com.niki914.zafiro.api.screen.ActResult
import com.niki914.zafiro.api.screen.ImageFrame
import com.niki914.zafiro.api.screen.ScreenAction
import com.niki914.zafiro.api.screen.ScreenId
import com.niki914.zafiro.api.screen.ScreenImageUnavailable
import com.niki914.zafiro.api.screen.ScreenInfo
import com.niki914.zafiro.api.screen.ScreenKind
import com.niki914.zafiro.api.screen.ScreenSnapshot
import com.niki914.zafiro.api.screen.ScreenTreeUnavailable
import com.niki914.zafiro.api.screen.ShowResult
import com.niki914.zafiro.api.screen.ShowTarget
import com.niki914.zafiro.api.screen.VirtualDisplayContext
import com.niki914.zafiro.api.screen.VirtualDisplayOrientation
import com.niki914.zafiro.api.util.runCatchingCancellable
import com.niki914.zafiro.business.application.ApplicationService
import com.niki914.zafiro.business.permission.Channel
import com.niki914.zafiro.business.permission.Permission
import com.niki914.zafiro.business.permission.PermissionManager
import com.niki914.zafiro.business.permission.PermissionState
import com.niki914.zafiro.chat.agentic.device.AppInfoProvider
import com.niki914.zafiro.service.requireService
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 虚拟屏唯一视图阶段：大窗、小窗与主对话页卡片共同订阅，避免状态位分散撕裂。
 */
internal sealed interface VirtualDisplayStage {
    data class AppPicker(val backgroundApp: Running? = null) : VirtualDisplayStage
    data class Launching(val packageName: String, val appName: String) : VirtualDisplayStage
    data class Running(val packageName: String, val appName: String) : VirtualDisplayStage
}

/**
 * 节点与代理动作依赖无障碍。预览、截图和手动操作由虚拟屏自己提供。
 */
internal class VirtualDisplayScreen(
    private val frames: VirtualDisplayFrames,
    private val controller: VirtualDisplayController,
    private val access: PhoneScreenAccess = PhoneScreenAccess(),
    ownerConversationId: String,
) : A11yDisplayScreen(
    ScreenId("vd-${frames.displayId}"),
    ScreenKind.VirtualDisplay,
    A11yDisplayPort(frames.displayId),
    DisplayNodeTable(),
) {
    private val _stage = MutableStateFlow<VirtualDisplayStage>(VirtualDisplayStage.AppPicker())
    val stage: StateFlow<VirtualDisplayStage> = _stage.asStateFlow()
    private val _accessIssue = MutableStateFlow<String?>(null)
    val accessIssue = _accessIssue.asStateFlow()
    private val launchGate = Mutex()
    @Volatile private var lease = ScreenLease(ownerConversationId, this)
    val ownerConversationId get() = lease.owner
    private var nodeGeneration = SystemAccessibilityDriver.generation.value
    val isAlive: Boolean get() = !frames.released && controller.isAlive

    fun forAgent(caller: String?) = lease.takeIf { isAlive && (caller == null || caller == it.owner) }

    suspend fun transferTo(owner: String) = launchGate.withLock {
        lease.revoke()
        invalidateNodes()
        clearAccessIssue()
        lease = ScreenLease(owner, this)
    }

    fun clearAccessIssue() { _accessIssue.value = null }

    private suspend fun checkControl(): PhoneScreenDenial? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return PhoneScreenDenial("DISPLAY_TREE_UNSUPPORTED", "Reading a virtual display requires Android 11 or newer.")
        }
        _accessIssue.value = "CHECKING"
        val denied = try {
            access.prepare(PhoneScreenAccess.Need.VirtualControl)
        } finally {
            _accessIssue.compareAndSet("CHECKING", null)
        }
        currentCoroutineContext().ensureActive()
        _accessIssue.value = denied?.code
        if (denied != null) return denied
        if (!isAlive) return PhoneScreenDenial("DISPLAY_FAILED", "Virtual display disconnected.")
        val generation = SystemAccessibilityDriver.generation.value
        if (nodeGeneration != generation) {
            invalidateNodes()
            nodeGeneration = generation
        }
        return null
    }

    fun invalidateNodes() {
        nodes.clear()
        port.invalidateNodes()
    }

    fun info(): ScreenInfo = ScreenInfo(id, kind, frames.width, frames.height)

    fun currentContext(): VirtualDisplayContext {
        return when (val current = _stage.value) {
            is VirtualDisplayStage.Running -> VirtualDisplayContext(
                screenId = id,
                packageName = current.packageName,
                appName = current.appName,
            )
            is VirtualDisplayStage.Launching -> VirtualDisplayContext(
                screenId = id,
                packageName = current.packageName,
                appName = current.appName,
            )
            is VirtualDisplayStage.AppPicker -> current.backgroundApp?.let {
                VirtualDisplayContext(
                    screenId = id,
                    packageName = it.packageName,
                    appName = it.appName,
                )
            } ?: VirtualDisplayContext(screenId = id)
        }
    }

    override suspend fun snapshot(): ScreenSnapshot {
        checkControl()?.let { denied ->
            throw ScreenTreeUnavailable(denied.message, denied.code)
        }
        val generation = nodeGeneration
        val snapshot = super.snapshot()
        if (generation != SystemAccessibilityDriver.generation.value || !isAlive || !access.authorized()) {
            invalidateNodes()
            throw ScreenTreeUnavailable("The display connection changed. Read again.", "NODE_STALE")
        }
        return snapshot
    }

    override suspend fun image(): ImageFrame {
        access.prepare(PhoneScreenAccess.Need.VirtualImage)?.let { denied ->
            throw ScreenImageUnavailable(denied.code, denied.message)
        }
        if (!isAlive) throw ScreenImageUnavailable("DISPLAY_FAILED")
        val frame = frames.capture(id)
        if (!isAlive || !access.consented()) throw ScreenImageUnavailable("DISPLAY_FAILED")
        return frame
    }

    override suspend fun act(action: ScreenAction): ActResult {
        checkControl()?.let { denied ->
            return ActResult.Failed(denied.code, null)
        }
        val generation = nodeGeneration
        return try {
            val result = super.act(action)
            if (generation != SystemAccessibilityDriver.generation.value || !isAlive || !access.authorized()) {
                ActResult.Failed("ACTION_UNVERIFIED", null)
            } else result
        } catch (_: ScreenTreeUnavailable) {
            // The action has already run. A missing follow-up snapshot must not trigger a replay.
            ActResult.Failed("ACTION_UNVERIFIED", null)
        }
    }

    override suspend fun show(target: ShowTarget): ShowResult {
        val owner = ownerConversationId
        access.prepare(PhoneScreenAccess.Need.OpenApp)?.let { denied ->
            return ShowResult.Failed(denied.code)
        }
        return when (target) {
            is ShowTarget.PackageName -> launch(target.packageName, owner)
            is ShowTarget.Uri -> ShowResult.Unsupported("uri")
            is ShowTarget.InAppPreview -> ShowResult.Unsupported("in_app_preview")
        }
    }

    fun enterAppPicker() {
        val current = _stage.value
        val background = when (current) {
            is VirtualDisplayStage.Running -> current
            is VirtualDisplayStage.AppPicker -> current.backgroundApp
            is VirtualDisplayStage.Launching -> null
        }
        _stage.value = VirtualDisplayStage.AppPicker(backgroundApp = background)
    }

    fun returnFromAppPicker(): Boolean {
        val current = _stage.value as? VirtualDisplayStage.AppPicker ?: return false
        val target = current.backgroundApp ?: return false
        _stage.value = target
        return true
    }

    internal suspend fun launch(packageName: String, owner: String): ShowResult = launchGate.withLock {
        if (!isAlive || owner != ownerConversationId) return ShowResult.Failed("DISPLAY_FAILED")
        val previous = _stage.value
        val resolvedName = runCatchingCancellable {
            AppInfoProvider.cache().findByPackageName(packageName)?.appName
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: packageName
        currentCoroutineContext().ensureActive()
        if (!isAlive) return ShowResult.Failed("DISPLAY_FAILED")
        _stage.value = VirtualDisplayStage.Launching(
            packageName = packageName,
            appName = resolvedName,
        )
        frames.beginLaunch()
        invalidateNodes()
        val result = try {
            controller.startApp(port.displayId, packageName)
        } finally {
            frames.endLaunch()
        }
        when (result) {
            StartAppResult.Ok -> {
                _stage.value = VirtualDisplayStage.Running(
                    packageName = packageName,
                    appName = resolvedName,
                )
                RecentVirtualDisplayAppsStore.record(packageName)
                ShowResult.Shown(packageName)
            }
            StartAppResult.InUseOnMain -> {
                restoreStageAfterLaunchFailure(previous)
                ShowResult.Failed("IN_USE_ON_MAIN")
            }
            StartAppResult.NotFound -> {
                restoreStageAfterLaunchFailure(previous)
                ShowResult.Failed("APP_NOT_FOUND")
            }
            StartAppResult.Failed -> {
                restoreStageAfterLaunchFailure(previous)
                ShowResult.Failed("START_FAILED")
            }
        }
    }

    private fun restoreStageAfterLaunchFailure(previous: VirtualDisplayStage) {
        _stage.value = when (previous) {
            is VirtualDisplayStage.Launching -> VirtualDisplayStage.AppPicker()
            else -> previous
        }
    }

    fun preview() = frames.frames

    fun setHighQuality(enabled: Boolean) = frames.setHighQuality(enabled)

    fun setPaused(isPaused: Boolean) = frames.setPaused(isPaused)

    val width: Int get() = frames.width
    val height: Int get() = frames.height

    fun injectTouch(event: MotionEvent) = controller.injectTouch(frames.displayId, event)

    suspend fun back() = isAlive && controller.navigateBack(frames.displayId)

    fun closeLocal() {
        lease.revoke()
        frames.release()
        invalidateNodes()
    }
}

internal fun virtualDisplaySize(
    context: Context,
    orientation: VirtualDisplayOrientation,
): Triple<Int, Int, Int> {
    val manager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    val (width, height) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && manager != null) {
        val bounds = manager.maximumWindowMetrics.bounds
        bounds.width() to bounds.height()
    } else {
        val metrics = context.resources.displayMetrics
        metrics.widthPixels to metrics.heightPixels
    }
    val short = minOf(width, height)
    val long = maxOf(width, height)
    return when (orientation) {
        VirtualDisplayOrientation.Portrait -> Triple(short, long, context.resources.configuration.densityDpi)
        VirtualDisplayOrientation.Landscape -> Triple(long, short, (short * 160 / 720).coerceAtLeast(120))
    }
}

internal suspend fun permissionGranted(permission: Permission): Boolean {
    val manager = requireService<PermissionManager>()
    if (manager.status(permission) == PermissionState.GRANTED) return true
    return manager.request(permission, Channel.JUMP_SETTINGS).finalState == PermissionState.GRANTED
}

internal fun applicationContext(): Context = requireService<ApplicationService>().getApplication()
