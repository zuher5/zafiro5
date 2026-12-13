package com.niki914.shizuku.display

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import com.niki914.shizuku.privileged.ShellContext

/** Entry point for a paired, on-device debugging session. Only the requesting app owns the Binder. */
internal object WirelessDisplayMain {
    const val BINDER_KEY = "display_service"

    @SuppressLint("PrivateApi")
    @Suppress("DEPRECATION")
    @JvmStatic fun main(args: Array<String>) {
        require(Process.myUid() == ShellContext.SHELL_UID && args.size == 3)
        val (pkg, uidText, action) = args
        val uid = uidText.toInt()
        require(pkg == "com.niki914.zafiro" || pkg == "com.niki914.zafiro.debug")
        require(action.startsWith("$pkg.display."))
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
        val service = ShizukuVirtualDisplayService(uid)
        Handler(Looper.getMainLooper()).postDelayed({
            if (!service.hasClient) service.shutdown()
        }, 15_000L)

        // app_process has no registered Application thread. Send only to the waiting package and user.
        val intent = Intent(action).setPackage(pkg).addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)
            .putExtras(Bundle().apply { putBinder(BINDER_KEY, service) })
        val am = ActivityManager::class.java.getMethod("getService").invoke(null)!!
        val broadcast = am.javaClass.methods.first { it.name == "broadcastIntent" && it.parameterCount == 13 }
        broadcast.invoke(am, null, intent, null, null, 0, null, null, null, -1, null, false, false, uid / 100_000)
        Looper.loop()
    }
}
