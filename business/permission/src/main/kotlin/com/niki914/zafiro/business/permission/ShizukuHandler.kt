package com.niki914.zafiro.business.permission

import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.provider.Settings
import com.niki914.logging.Logger
import com.niki914.shizuku.ShizukuClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext

internal class ShizukuHandler(
    private val context: Context,
    private val accessibilityService: ComponentName? = null,
    private val client: ShizukuClient = ShizukuClient.create(context),
) : ChannelHandler {

    private val packageName: String = context.packageName

    override val channel = Channel.SHIZUKU
    override val minSdk = MinSdk(23)

    override fun status(permission: Permission): PermissionState {
        if (!permission.isSupported) return PermissionState.UNAVAILABLE
        return when (permission) {
            Permission.SHIZUKU -> {
                if (!client.isBinderAlive) {
                    Logger.d(TAG, "status($permission): binder not alive -> UNAVAILABLE")
                    return PermissionState.UNAVAILABLE
                }
                when {
                    client.isAuthorized -> PermissionState.GRANTED
                    else -> PermissionState.DENIED_BY_USER
                }
            }
            else -> TargetStatus.query(context, permission, accessibilityService)
        }
    }

    override suspend fun request(permission: Permission): PermissionState {
        if (!permission.isSupported) return PermissionState.UNAVAILABLE
        if (!client.isBinderAlive) {
            // WHY: check isBinderAlive before isInstalled because Sui (Magisk) provides a binder without the Shizuku app installed.
            if (!client.isInstalled) {
                Logger.d(TAG, "request($permission): shizuku not installed -> UNAVAILABLE")
                return PermissionState.UNAVAILABLE
            }
            Logger.d(
                TAG,
                "request($permission): binder absent, waiting up to ${BINDER_TIMEOUT_MILLIS}ms",
            )
            if (!client.awaitBinder(BINDER_TIMEOUT_MILLIS)) {
                Logger.d(TAG, "request($permission): binder still absent -> UNAVAILABLE")
                return PermissionState.UNAVAILABLE
            }
        }

        if (!client.isAuthorized) {
            Logger.d(TAG, "request($permission): showing Shizuku dialog")
            val authorized = client.requestPermission(AUTH_TIMEOUT_MILLIS)
            Logger.d(TAG, "request($permission): authorized=$authorized")
            if (!authorized) return PermissionState.DENIED_BY_USER
        }

        if (permission == Permission.SHIZUKU) {
            return PermissionState.GRANTED
        }
        val mechanism = PermissionSpec.appLevelMechanism(permission, Build.VERSION.SDK_INT)
            ?: return PermissionState.UNAVAILABLE
        return ShellGrants.grant(
            mechanism = mechanism,
            run = ::run,
            packageName = packageName,
            accessibilityService = accessibilityService,
            verify = { TargetStatus.query(context, permission, accessibilityService) },
        )
    }

    fun observeScreenPermissions() = merge(client.availabilityChanges(), callbackFlow<Unit> {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) { trySend(Unit) }
        }
        val resolver = context.contentResolver
        val uri = Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        resolver.registerContentObserver(uri, false, observer)
        awaitClose { resolver.unregisterContentObserver(observer) }
    })

    suspend fun requestAccessibilityConnection(activate: Boolean): PermissionState = withContext(Dispatchers.IO) {
        val service = accessibilityService ?: return@withContext PermissionState.UNAVAILABLE
        fun eligible() = client.isAuthorized && context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == false
        suspend fun execute(command: String): ShellOutcome? = shell(command, 5_000L)
        if (!eligible()) return@withContext PermissionState.UNAVAILABLE
        val current = status(Permission.ACCESSIBILITY)
        if (current != PermissionState.GRANTED) {
            if (!activate || current != PermissionState.DENIED_BY_USER) return@withContext current
            return@withContext ShellGrants.grant(GrantMechanism.Accessibility, ::execute, packageName, service) {
                status(Permission.ACCESSIBILITY)
            }
        }

        val enabled = ShellGrants.enabledServices(::execute) ?: return@withContext PermissionState.FAILED
        if (enabled.none { ComponentName.unflattenFromString(it) == service }) return@withContext PermissionState.DENIED_BY_USER
        currentCoroutineContext().ensureActive()
        if (!eligible() || status(Permission.ACCESSIBILITY) != PermissionState.GRANTED) {
            return@withContext PermissionState.DENIED_BY_USER
        }
        ShellGrants.reapply(::execute, service) { status(Permission.ACCESSIBILITY) }
    }

    // WHY: a stale system binding survives settings rewrites, so only stopping the package clears the dead connection.
    suspend fun restartAccessibility(): Boolean = withContext(Dispatchers.IO) {
        val service = accessibilityService ?: return@withContext false
        if (!client.isAuthorized) return@withContext false
        val enabled = ShellGrants.enabledServices { shell(it, 1_500L) } ?: return@withContext false
        if (enabled.none { ComponentName.unflattenFromString(it) == service }) return@withContext false
        // WHY: a binding that keeps failing must not turn the restart into an endless restart loop.
        val prefs = context.getSharedPreferences(RESTART_PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(RESTART_KEY, 0L) < RESTART_COOLDOWN_MILLIS) return@withContext false
        if (!prefs.edit().putLong(RESTART_KEY, now).commit()) return@withContext false
        val merged = (enabled.filterNot { ComponentName.unflattenFromString(it) == service } + service.flattenToShortString())
            .joinToString(":").replace("'", "'\\''")
        // WHY: the package kill terminates this process, so the shell re-registers the service after Android drops the binding.
        val command = "am force-stop $packageName; sleep 3;" +
                " settings put secure enabled_accessibility_services '$merged';" +
                " settings put secure accessibility_enabled 1"
        shell(command, EXEC_TIMEOUT_MILLIS)
        true
    }

    private suspend fun shell(command: String, timeout: Long): ShellOutcome? {
        currentCoroutineContext().ensureActive()
        if (!client.isAuthorized) return null
        if (context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true) return null
        val result = client.exec(command, timeout)
        return ShellOutcome(exitCode = result.exitCode, stdout = result.stdout)
    }

    private suspend fun run(command: String): ShellOutcome? {
        val result = client.exec(command, EXEC_TIMEOUT_MILLIS)
        if (result.stderr.isNotEmpty()) {
            Logger.d(TAG, "exec stderrLines=${result.stderr.size}")
        }
        Logger.d(TAG, "exec exit=${result.exitCode} stdoutLines=${result.stdout.size}")
        return if (result.exitCode == -1 && result.stdout.isEmpty() && result.stderr.isNotEmpty()) {
            null
        } else {
            ShellOutcome(exitCode = result.exitCode, stdout = result.stdout)
        }
    }

    private val Permission.isSupported: Boolean
        get() = this == Permission.SHIZUKU ||
                isAppLevelGrantable(accessibilityService != null)

    companion object {
        const val TAG = "niki914_zafiro_ShizukuHandler"
        const val AUTH_TIMEOUT_MILLIS = 30_000L
        const val BINDER_TIMEOUT_MILLIS = 8_000L
        const val EXEC_TIMEOUT_MILLIS = 10_000L
        private const val RESTART_PREFS = "screen_access_recovery"
        private const val RESTART_KEY = "accessibility_restarted_at"
        private const val RESTART_COOLDOWN_MILLIS = 10 * 60_000L
    }
}
