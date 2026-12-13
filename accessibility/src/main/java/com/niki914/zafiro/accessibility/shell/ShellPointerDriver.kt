package com.niki914.zafiro.accessibility.shell

import android.view.Display
import com.niki914.shizuku.ShizukuClient
import com.niki914.zafiro.accessibility.driver.SystemAccessibilityDriver

class ShellPointerDriver(
    private val executor: suspend (String) -> Boolean = ::defaultShellExec,
) {
    suspend fun tap(displayId: Int, x: Int, y: Int): Boolean {
        val cmd = if (displayId == Display.DEFAULT_DISPLAY) {
            "input tap $x $y"
        } else {
            "input -d $displayId tap $x $y"
        }
        return executor(cmd)
    }

    suspend fun swipe(
        displayId: Int,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Long,
    ): Boolean {
        val cmd = if (displayId == Display.DEFAULT_DISPLAY) {
            "input swipe $x1 $y1 $x2 $y2 $durationMs"
        } else {
            "input -d $displayId swipe $x1 $y1 $x2 $y2 $durationMs"
        }
        return executor(cmd)
    }

    suspend fun key(displayId: Int, keyCode: Int): Boolean {
        val cmd = if (displayId == Display.DEFAULT_DISPLAY) {
            "input keyevent $keyCode"
        } else {
            "input -d $displayId keyevent $keyCode"
        }
        return executor(cmd)
    }

    companion object {
        private suspend fun defaultShellExec(command: String): Boolean {
            val context = SystemAccessibilityDriver.serviceContext ?: return false
            val client = ShizukuClient.create(context)
            if (!client.isAuthorized || context !== SystemAccessibilityDriver.serviceContext) return false
            return client.exec(command, timeoutMillis = 5_000L).isSuccess
        }
    }
}
