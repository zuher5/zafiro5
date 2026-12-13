package com.niki914.shizuku.display

import android.content.Context
import android.os.Binder
import android.os.IBinder
import android.view.MotionEvent
import android.view.Surface
import com.niki914.shizuku.ShizukuClient
import com.niki914.shizuku.internal.runCatchingCancellable
import com.niki914.shizuku.service.ShizukuUserServiceConnection
import com.niki914.shizuku.service.ShizukuUserServiceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

sealed interface StartAppResult {
    data object Ok : StartAppResult
    data object InUseOnMain : StartAppResult
    data object NotFound : StartAppResult
    data object Failed : StartAppResult
}

sealed interface VirtualDisplayPrepareResult {
    data object Ready : VirtualDisplayPrepareResult
    data object Denied : VirtualDisplayPrepareResult
    data object Unavailable : VirtualDisplayPrepareResult
    data object BindFailed : VirtualDisplayPrepareResult
    data object WirelessUnavailable : VirtualDisplayPrepareResult
    data object WirelessUnsupported : VirtualDisplayPrepareResult
}

/**
 * 虚拟屏控制器门面：纯 Kotlin 接口，隐藏 IPC 与 AIDL 实现细节。
 */
interface VirtualDisplayController {
    val isAlive: Boolean
    suspend fun prepare(wireless: Boolean, port: Int?, onDisconnect: () -> Unit): VirtualDisplayPrepareResult
    suspend fun create(surface: Surface, width: Int, height: Int, dpi: Int): Int
    suspend fun release(displayId: Int)
    suspend fun startApp(displayId: Int, packageName: String): StartAppResult
    fun injectTouch(displayId: Int, event: MotionEvent)
    suspend fun navigateBack(displayId: Int): Boolean
    suspend fun close()

    companion object {
        fun create(
            context: Context,
            client: ShizukuClient = ShizukuClient.create(context),
        ): VirtualDisplayController {
            return RealVirtualDisplayController(context.applicationContext, client)
        }
    }
}

internal class RealVirtualDisplayController(
    private val context: Context,
    private val client: ShizukuClient,
) : VirtualDisplayController {

    private val hostToken = Binder()
    @Volatile
    private var connection: ShizukuUserServiceConnection<IShizukuVirtualDisplayService>? = null
    private var deathRecipient: IBinder.DeathRecipient? = null
    override val isAlive: Boolean get() = connection?.isAlive == true

    override suspend fun prepare(wireless: Boolean, port: Int?, onDisconnect: () -> Unit): VirtualDisplayPrepareResult {
        if (isAlive) return VirtualDisplayPrepareResult.Ready
        val handle = if (wireless) {
            if (!WirelessDebugging.supported) return VirtualDisplayPrepareResult.WirelessUnsupported
            runCatchingCancellable { WirelessDebugging.bind(context, port) }.getOrNull()
                ?: return VirtualDisplayPrepareResult.WirelessUnavailable
        } else {
            if (!client.isBinderAlive && (!client.isInstalled || !client.awaitBinder())) {
                return VirtualDisplayPrepareResult.Unavailable
            }
            if (!client.isAuthorized) return VirtualDisplayPrepareResult.Denied
            ShizukuUserServiceManager.bind(
                context = context,
                serviceClass = ShizukuVirtualDisplayService::class.java,
                processSuffix = PROCESS_SUFFIX,
                asInterface = IShizukuVirtualDisplayService.Stub::asInterface,
            ) ?: return VirtualDisplayPrepareResult.BindFailed
        }
        connection = handle
        val recipient = IBinder.DeathRecipient { onDisconnect() }
        deathRecipient = recipient
        runCatchingCancellable {
            handle.service.asBinder().linkToDeath(recipient, 0)
            handle.service.registerClient(hostToken)
        }.onFailure {
            close()
            return if (wireless) VirtualDisplayPrepareResult.WirelessUnavailable else VirtualDisplayPrepareResult.BindFailed
        }
        return VirtualDisplayPrepareResult.Ready
    }

    override suspend fun create(surface: Surface, width: Int, height: Int, dpi: Int): Int =
        withContext(Dispatchers.IO) {
            val remote = connection?.service ?: return@withContext -1
            runCatchingCancellable {
                remote.createVirtualDisplay(surface, width, height, dpi)
            }.getOrDefault(-1)
        }

    override suspend fun release(displayId: Int) {
        withContext(Dispatchers.IO) {
            runCatchingCancellable { connection?.service?.releaseDisplay(displayId) }
        }
    }

    override suspend fun startApp(displayId: Int, packageName: String): StartAppResult =
        withContext(Dispatchers.IO) {
            val remote = connection?.service ?: return@withContext StartAppResult.Failed
            val code = runCatchingCancellable {
                remote.startApp(displayId, packageName)
            }.getOrDefault(ShizukuVirtualDisplayService.START_ERROR)

            when (code) {
                ShizukuVirtualDisplayService.START_OK -> StartAppResult.Ok
                ShizukuVirtualDisplayService.START_IN_USE_ON_MAIN -> StartAppResult.InUseOnMain
                ShizukuVirtualDisplayService.START_NOT_FOUND -> StartAppResult.NotFound
                else -> StartAppResult.Failed
            }
        }

    override fun injectTouch(displayId: Int, event: MotionEvent) {
        val remote = connection?.service ?: return
        runCatchingCancellable {
            remote.injectMotionEvent(displayId, event)
        }
    }

    override suspend fun navigateBack(displayId: Int): Boolean = withContext(Dispatchers.IO) {
        runCatchingCancellable { connection?.service?.navigateBack(displayId) == true }.getOrDefault(false)
    }

    override suspend fun close() {
        val current = connection ?: return
        connection = null
        val recipient = deathRecipient
        deathRecipient = null
        withContext(NonCancellable + Dispatchers.IO) {
            if (recipient != null) runCatchingCancellable { current.service.asBinder().unlinkToDeath(recipient, 0) }
            runCatchingCancellable { current.service.destroy() }
            runCatchingCancellable { current.close() }
        }
    }

    companion object {
        private const val PROCESS_SUFFIX = "vd_service"
    }
}
