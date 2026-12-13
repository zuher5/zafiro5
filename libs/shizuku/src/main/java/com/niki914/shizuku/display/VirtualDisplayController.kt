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
}

/**
 * 虚拟屏控制器门面：纯 Kotlin 接口，隐藏 IPC 与 AIDL 实现细节。
 */
interface VirtualDisplayController {
    val isAlive: Boolean
    suspend fun prepare(onDisconnect: () -> Unit = {}): VirtualDisplayPrepareResult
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
            val appContext = context.applicationContext
            return RealVirtualDisplayController(
                client = client,
                bindService = {
                    ShizukuUserServiceManager.bind(
                        context = appContext,
                        serviceClass = ShizukuVirtualDisplayService::class.java,
                        processSuffix = RealVirtualDisplayController.PROCESS_SUFFIX,
                        asInterface = IShizukuVirtualDisplayService.Stub::asInterface,
                    )
                },
            )
        }
    }
}

internal class RealVirtualDisplayController(
    private val client: ShizukuClient,
    private val bindService: suspend () -> ShizukuUserServiceConnection<IShizukuVirtualDisplayService>?,
    private val createHostToken: () -> IBinder = { Binder() },
) : VirtualDisplayController {

    private val hostToken: IBinder by lazy(createHostToken)
    @Volatile
    private var connection: ShizukuUserServiceConnection<IShizukuVirtualDisplayService>? = null
    private var recipient: IBinder.DeathRecipient? = null
    override val isAlive get() = connection?.isAlive == true && client.isAuthorized

    override suspend fun prepare(onDisconnect: () -> Unit): VirtualDisplayPrepareResult {
        if (!client.isBinderAlive) {
            if (!client.isInstalled) return VirtualDisplayPrepareResult.Unavailable
            if (!client.awaitBinder()) return VirtualDisplayPrepareResult.Unavailable
        }
        if (!client.isBinderAlive) return VirtualDisplayPrepareResult.Unavailable
        if (!client.isAuthorized) return VirtualDisplayPrepareResult.Denied
        if (isAlive) return VirtualDisplayPrepareResult.Ready
        close()

        val newConnection = bindService() ?: return VirtualDisplayPrepareResult.BindFailed
        connection = newConnection
        val death = IBinder.DeathRecipient { if (connection === newConnection) onDisconnect() }
        recipient = death
        runCatchingCancellable {
            newConnection.service.asBinder().linkToDeath(death, 0)
            newConnection.service.registerClient(hostToken)
        }.onFailure {
            close()
            return VirtualDisplayPrepareResult.BindFailed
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
        runCatchingCancellable { isAlive && connection?.service?.navigateBack(displayId) == true }.getOrDefault(false)
    }

    override suspend fun close() {
        val current = connection ?: return
        connection = null
        val death = recipient
        recipient = null
        withContext(NonCancellable + Dispatchers.IO) {
            if (death != null) runCatchingCancellable { current.service.asBinder().unlinkToDeath(death, 0) }
            runCatchingCancellable { current.service.destroy() }
            runCatchingCancellable { current.close() }
        }
    }

    companion object {
        internal const val PROCESS_SUFFIX = "vd_service"
    }
}
