package com.niki914.zafiro.app.screen

import com.niki914.logging.Logger
import com.niki914.shizuku.display.VirtualDisplayController
import com.niki914.shizuku.display.VirtualDisplayPrepareResult
import com.niki914.zafiro.api.screen.CloseResult
import com.niki914.zafiro.api.screen.OpenKind
import com.niki914.zafiro.api.screen.OpenResult
import com.niki914.zafiro.api.screen.PhoneScreenId
import com.niki914.zafiro.api.screen.Screen
import com.niki914.zafiro.api.screen.ScreenId
import com.niki914.zafiro.api.screen.ScreenInfo
import com.niki914.zafiro.api.screen.Screens
import com.niki914.zafiro.api.screen.ShowResult
import com.niki914.zafiro.api.screen.VirtualDisplayContext
import com.niki914.zafiro.api.screen.VirtualDisplayOrientation
import com.niki914.zafiro.api.telemetry.Metrics
import com.niki914.zafiro.api.util.runCatchingCancellable
import com.niki914.zafiro.app.R
import com.niki914.zafiro.app.ui.helper.ZafiroToast
import com.niki914.zafiro.business.permission.Permission
import com.niki914.zafiro.business.permission.PermissionManager
import com.niki914.zafiro.business.permission.PermissionState
import com.niki914.zafiro.service.requireService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * 前台会话绑定的虚拟屏只读状态（纯内存派生，不落盘）。
 */
internal data class ForegroundVirtualDisplayState(
    val screenId: ScreenId,
    val stage: StateFlow<VirtualDisplayStage>,
    val isOverlayShowing: Boolean,
)

object AppScreens : Screens {
    private const val TAG = "niki914_zafiro_AppScreens"

    private val access = PhoneScreenAccess()
    private val phone = PhoneDisplayScreen(access = access)
    private val gate = Mutex()
    private val cardScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val virtualScreens = ConcurrentHashMap<ScreenId, VirtualDisplayScreen>()
    private val conversationScreens = ConcurrentHashMap<String, ScreenId>()
    @Volatile
    private var foregroundConversationId: String? = null
    private val overlayVisibleConversations = ConcurrentHashMap.newKeySet<String>()
    @Volatile
    private var activeOverlayScreenId: ScreenId? = null

    private val _foregroundState = MutableStateFlow<ForegroundVirtualDisplayState?>(null)
    internal val foregroundState: StateFlow<ForegroundVirtualDisplayState?> = _foregroundState.asStateFlow()

    private val opening = Mutex()
    private var activeController: VirtualDisplayController? = null
    internal val recovery get() = ScreenAccessMonitor.readiness.state

    private fun bindingKey(conversationId: String?): String? {
        return conversationId?.takeIf { it.isNotBlank() }
    }

    private fun refreshForegroundState() {
        val key = bindingKey(foregroundConversationId)
        val screenId = key?.let { conversationScreens[it] }
        val screen = screenId?.let { virtualScreens[it] }
        _foregroundState.value = screen?.let {
            ForegroundVirtualDisplayState(
                screenId = it.id,
                stage = it.stage,
                isOverlayShowing = activeOverlayScreenId == it.id && VirtualDisplayCard.isShowing,
            )
        }
    }

    override fun list(callerConversationId: String?): List<ScreenInfo> {
        val extra = if (callerConversationId != null) {
            val targetScreenId = conversationScreens[callerConversationId]
            targetScreenId?.let { virtualScreens[it]?.info() }
        } else {
            null
        }
        return if (extra != null) {
            listOf(phone.info(), extra)
        } else {
            listOf(phone.info())
        }
    }

    override fun contains(id: ScreenId) = id == PhoneScreenId || virtualScreens.containsKey(id)

    override fun get(id: ScreenId, callerConversationId: String?): Screen? {
        if (id == PhoneScreenId) return phone
        val screen = virtualScreens[id] ?: return null
        return screen.forAgent(callerConversationId)
    }

    override suspend fun open(
        kind: OpenKind,
        ownerConversationId: String?,
        orientation: VirtualDisplayOrientation,
    ): OpenResult {
        if (kind != OpenKind.VirtualDisplay) return OpenResult.Unsupported(kind)
        val key = bindingKey(ownerConversationId) ?: return OpenResult.Rejected("NO_CONVERSATION")
        access.prepare(PhoneScreenAccess.Need.VirtualDisplay)?.let { denied ->
            return OpenResult.Rejected(denied.code)
        }
        val result = openVirtual(key, orientation)
        if (result is OpenResult.Rejected) ScreenAccessMonitor.report(key, result.code)
        return result
    }

    internal suspend fun openFromPicker(
        conversationId: String,
        packageName: String,
        orientation: VirtualDisplayOrientation,
    ): OpenResult {
        val key = bindingKey(conversationId) ?: return OpenResult.Rejected("NO_CONVERSATION")
        val opened = openVirtual(key, orientation)
        if (opened !is OpenResult.Opened) return opened
        val screen = virtualScreens[opened.info.id] ?: return OpenResult.Rejected("DISPLAY_FAILED")
        return when (val result = screen.launch(packageName, key)) {
            is ShowResult.Shown -> opened
            is ShowResult.Failed -> OpenResult.Rejected(result.code)
            else -> OpenResult.Rejected("START_FAILED")
        }
    }

    private suspend fun openVirtual(key: String, orientation: VirtualDisplayOrientation): OpenResult = opening.withLock {
        gate.withLock {
            val active = activeController
            if (active != null && active.isAlive) return openVirtualLocked(key, active, orientation)
            if (active != null) dropController(active)
        }
        val controller = VirtualDisplayController.create(applicationContext())
        var retained = false
        try {
            val status = controller.prepare {
                cardScope.launch { gate.withLock { dropController(controller) } }
            }
            status.errorCode()?.let { return OpenResult.Rejected(it) }
            gate.withLock {
                if (!controller.isAlive) return OpenResult.Rejected("DISPLAY_FAILED")
                val result = openVirtualLocked(key, controller, orientation)
                if (result is OpenResult.Opened) {
                    activeController = controller
                    retained = true
                }
                result
            }
        } finally {
            if (!retained) controller.close()
        }
    }

    internal suspend fun checkController() = gate.withLock {
        activeController?.takeUnless { it.isAlive }?.let { dropController(it) }
    }

    private suspend fun dropController(controller: VirtualDisplayController) {
        if (activeController !== controller) return
        virtualScreens.values.toList().forEach { dismiss(it) }
        ZafiroToast.show(R.string.vd_connection_lost)
    }

    internal fun invalidateNodes() {
        phone.invalidateNodes()
        virtualScreens.values.forEach { it.invalidateNodes() }
    }

    override suspend fun close(id: ScreenId, callerConversationId: String?): CloseResult {
        if (id == PhoneScreenId) return CloseResult.Rejected("PHONE_NOT_CLOSABLE")
        return gate.withLock {
            val screen = virtualScreens[id] ?: return@withLock CloseResult.Rejected("UNKNOWN_SCREEN")
            if (screen.ownerConversationId != callerConversationId) {
                return@withLock CloseResult.Rejected("PERMISSION_DENIED")
            }
            dismiss(screen)
            CloseResult.Closed
        }
    }

    override suspend fun closeForConversation(conversationId: String): CloseResult {
        val key = bindingKey(conversationId) ?: return CloseResult.Rejected("UNKNOWN_SCREEN")
        return gate.withLock {
            val screenId = conversationScreens[key] ?: return@withLock CloseResult.Rejected("UNKNOWN_SCREEN")
            val screen = virtualScreens[screenId] ?: return@withLock CloseResult.Rejected("UNKNOWN_SCREEN")
            dismiss(screen)
            CloseResult.Closed
        }
    }

    override fun hasVirtualScreen(conversationId: String?): Boolean {
        val key = bindingKey(conversationId) ?: return false
        val screenId = conversationScreens[key] ?: return false
        return virtualScreens[screenId]?.isAlive == true
    }

    override fun virtualDisplayContext(conversationId: String?): VirtualDisplayContext? {
        if (!access.consented()) return null
        val key = bindingKey(conversationId) ?: return null
        val screenId = conversationScreens[key] ?: return null
        return virtualScreens[screenId]?.takeIf { it.ownerConversationId == key && it.isAlive }?.currentContext()
    }

    override fun isOverlayShowing(conversationId: String?): Boolean {
        val key = bindingKey(conversationId) ?: return false
        val screenId = conversationScreens[key] ?: return false
        return activeOverlayScreenId == screenId && VirtualDisplayCard.isShowing
    }

    override fun reopenOverlay(conversationId: String?): Boolean {
        val key = bindingKey(conversationId) ?: return false
        val screenId = conversationScreens[key] ?: return false
        if (!virtualScreens.containsKey(screenId)) return false
        cardScope.launch {
            if (requireService<PermissionManager>().status(Permission.OVERLAY) != PermissionState.GRANTED) {
                ScreenAccessMonitor.report(key, "OVERLAY_REQUIRED")
                return@launch
            }
            gate.withLock {
                if (bindingKey(foregroundConversationId) != key) return@withLock
                if (conversationScreens[key] != screenId) return@withLock
                val currentScreen = virtualScreens[screenId] ?: return@withLock
                overlayVisibleConversations.add(key)
                bindOverlay(currentScreen)
                // 选择应用没有预览画面，点开直接进大窗里的列表。
                if (currentScreen.stage.value is VirtualDisplayStage.AppPicker) {
                    VirtualDisplayCard.expandIfShowing()
                }
                refreshForegroundState()
            }
        }
        return true
    }

    override fun expandOverlay(conversationId: String?): Boolean {
        val key = bindingKey(conversationId) ?: return false
        val screenId = conversationScreens[key] ?: return false
        if (activeOverlayScreenId != screenId || !VirtualDisplayCard.isShowing) return false
        cardScope.launch {
            gate.withLock {
                if (activeOverlayScreenId == screenId && VirtualDisplayCard.isShowing) {
                    VirtualDisplayCard.expandIfShowing()
                }
            }
        }
        return true
    }

    /** 响应前台会话切换，将悬浮窗视口热重绑到当前会话的虚拟屏。 */
    override fun bindForegroundConversation(conversationId: String?) {
        cardScope.launch {
            gate.withLock {
                foregroundConversationId = conversationId
                syncOverlay()
            }
        }
    }

    private suspend fun syncOverlay() {
        val key = bindingKey(foregroundConversationId)
        val target = key?.let { conversationScreens[it] }?.let { virtualScreens[it] }
        val visible = key != null && overlayVisibleConversations.contains(key) &&
            requireService<PermissionManager>().status(Permission.OVERLAY) == PermissionState.GRANTED
        virtualScreens.values.forEach { it.setPaused(!visible || it !== target) }
        if (visible && target != null) {
            bindOverlay(target)
        } else {
            activeOverlayScreenId = null
            VirtualDisplayCard.hide()
        }
        refreshForegroundState()
    }

    override suspend fun transferVirtualScreen(fromConversationId: String, toConversationId: String) {
        val from = bindingKey(fromConversationId) ?: return
        val to = bindingKey(toConversationId) ?: return
        gate.withLock {
            if (conversationScreens.containsKey(to)) return@withLock
            val id = conversationScreens[from] ?: return@withLock
            val screen = virtualScreens[id] ?: return@withLock
            screen.transferTo(to)
            ScreenAccessMonitor.forget(from)
            conversationScreens.remove(from, id)
            conversationScreens[to] = id
            if (overlayVisibleConversations.remove(from)) overlayVisibleConversations.add(to)
            syncOverlay()
        }
    }

    /** 当会话被销毁时彻底释放该会话持有的虚拟屏 */
    override fun onConversationDestroyed(conversationId: String) {
        ScreenAccessMonitor.forget(conversationId)
        val targetScreenId = conversationScreens[conversationId] ?: return
        val screen = virtualScreens[targetScreenId] ?: return
        cardScope.launch {
            gate.withLock {
                if (screen.ownerConversationId == conversationId) dismiss(screen)
            }
        }
    }

    private suspend fun bindOverlay(screen: VirtualDisplayScreen) {
        val owner = screen.ownerConversationId
        fun ownsCard() = activeOverlayScreenId == screen.id && foregroundConversationId == owner && owner == screen.ownerConversationId &&
            virtualScreens[screen.id] === screen && screen.isAlive
        val binding = OverlayBinding(
            screenId = screen.id.value,
            frames = screen.preview(),
            stage = screen.stage,
            vdWidth = screen.width,
            vdHeight = screen.height,
            onClose = {
                cardScope.launch {
                    gate.withLock {
                        if (!ownsCard()) return@withLock
                        overlayVisibleConversations.remove(owner)
                        screen.setPaused(true)
                        if (activeOverlayScreenId == screen.id) {
                            activeOverlayScreenId = null
                            VirtualDisplayCard.hide()
                        }
                        refreshForegroundState()
                    }
                }
            },
            onNavKey = { _ ->
                cardScope.launch {
                    if (ownsCard() && !screen.back()) ZafiroToast.show(R.string.vd_back_failed)
                }
            },
            onEnterAppPicker = {
                if (ownsCard()) screen.enterAppPicker()
            },
            onReturnFromAppPicker = {
                if (ownsCard()) screen.returnFromAppPicker() else false
            },
            onQualityChanged = { highQuality ->
                screen.setHighQuality(highQuality)
            },
            onTouch = { event ->
                if (ownsCard()) screen.injectTouch(event)
            },
            onLaunchApp = { packageName ->
                cardScope.launch {
                    if (!ownsCard()) return@launch
                    val result = screen.launch(packageName, owner)
                    if (result is ShowResult.Failed) {
                        ZafiroToast.show(if (result.code == "IN_USE_ON_MAIN") R.string.ui_virtual_display_app_in_use_on_main else R.string.ui_virtual_display_app_launch_failed)
                    }
                }
            },
        )
        val shown = VirtualDisplayCard.bind(binding)
        activeOverlayScreenId = if (shown) screen.id else null
        screen.setPaused(!shown)
        if (!shown) {
            overlayVisibleConversations.remove(screen.ownerConversationId)
            ZafiroToast.show(R.string.vd_overlay_required)
        }
    }

    private suspend fun openVirtualLocked(
        key: String,
        vdController: VirtualDisplayController,
        orientation: VirtualDisplayOrientation,
    ): OpenResult {
        val existingId = conversationScreens[key]
        val existing = existingId?.let { virtualScreens[it] }
        if (existing != null) {
            if (key == bindingKey(foregroundConversationId)) {
                refreshForegroundState()
            }
            return OpenResult.Opened(existing.info())
        }
        return runCatchingCancellable {
            val (width, height, dpi) = virtualDisplaySize(applicationContext(), orientation)
            val frames = VirtualDisplayFrames.open(vdController, width, height, dpi)
            if (frames == null) {
                return@runCatchingCancellable OpenResult.Rejected("DISPLAY_FAILED")
            }
            val screen = VirtualDisplayScreen(
                frames = frames,
                controller = vdController,
                access = access,
                ownerConversationId = key,
            )
            virtualScreens[screen.id] = screen
            conversationScreens[key] = screen.id
            // 新建虚拟屏默认不弹悬浮窗，保持 0 FPS 休眠，等待用户从 Composer 顶槽或 /vd 主动打开
            screen.setPaused(true)
            refreshForegroundState()
            Metrics.screenOpen("virtual_display")

            OpenResult.Opened(screen.info())
        }.getOrElse { error ->
            Logger.e(TAG, "openVirtual failed unexpectedly", error)
            OpenResult.Rejected("UNKNOWN_ERROR")
        }
    }

    private suspend fun dismiss(screen: VirtualDisplayScreen) = withContext(NonCancellable) {
        if (!virtualScreens.remove(screen.id, screen)) return@withContext
        bindingKey(screen.ownerConversationId)?.let { key ->
            ScreenAccessMonitor.forget(key)
            conversationScreens.remove(key, screen.id)
            overlayVisibleConversations.remove(key)
        }
        if (activeOverlayScreenId == screen.id) {
            activeOverlayScreenId = null
            runCatchingCancellable { VirtualDisplayCard.hide() }
        }
        runCatchingCancellable { screen.closeLocal() }
        runCatchingCancellable { activeController?.release(screen.port.displayId) }
        if (virtualScreens.isEmpty()) {
            activeController?.close()
            activeController = null
        }
        refreshForegroundState()
    }
}

private fun VirtualDisplayPrepareResult.errorCode(): String? = when (this) {
    VirtualDisplayPrepareResult.Ready -> null
    VirtualDisplayPrepareResult.Denied -> "SHIZUKU_DENIED"
    VirtualDisplayPrepareResult.Unavailable -> "SHIZUKU_UNAVAILABLE"
    VirtualDisplayPrepareResult.BindFailed -> "SHIZUKU_BIND_FAILED"
}
