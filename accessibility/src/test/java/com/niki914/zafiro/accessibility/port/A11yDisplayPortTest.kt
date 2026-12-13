// 保护：已派发但未收到完成回调的手势不能通过 shell 再执行一次。
package com.niki914.zafiro.accessibility.port

import android.graphics.Bitmap
import android.view.accessibility.AccessibilityNodeInfo
import com.niki914.zafiro.accessibility.driver.AccessibilityDriver
import com.niki914.zafiro.accessibility.driver.GestureOutcome
import com.niki914.zafiro.accessibility.shell.ShellPointerDriver
import com.niki914.zafiro.api.screen.ActionStatus
import com.niki914.zafiro.api.screen.PointerAction
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class A11yDisplayPortTest {

    @Test
    fun gestureSuccessDoesNotCallShell() = runBlocking {
        var shellCalls = 0
        val port = port(gestureResult = GestureOutcome.Completed) {
            shellCalls += 1
            true
        }

        val status = port.inject(PointerAction.Tap(1, 2))

        assertTrue(status is ActionStatus.Done)
        assertEquals(0, shellCalls)
    }

    @Test
    fun acceptedGestureWithoutConfirmationIsNeverReplayed() = runBlocking {
        val port = port(displayId = 39, gestureResult = GestureOutcome.Unverified) {
            error("Gesture replayed")
        }
        val result = port.inject(PointerAction.Tap(20, 40))
        assertEquals(ActionStatus.Failed("ACTION_UNVERIFIED"), result)
    }

    @Test
    fun onlyRejectedGesturesFallBackToShellOnce() = runBlocking {
        var shellCalls = 0
        val port = port(gestureResult = GestureOutcome.Rejected) {
            shellCalls += 1
            false
        }

        val status = port.inject(PointerAction.Tap(1, 2))

        assertTrue(status is ActionStatus.Failed)
        assertEquals("ACTION_FAILED", (status as ActionStatus.Failed).code)
        assertEquals(1, shellCalls)
    }

    @Test
    fun globalKeySuccessDoesNotCallShell() = runBlocking {
        var shellCalls = 0
        val port = port(globalResult = true) {
            shellCalls += 1
            false
        }

        val status = port.inject(PointerAction.Key(4))

        assertTrue(status is ActionStatus.Done)
        assertEquals(0, shellCalls)
    }

    @Test
    fun rejectsGlobalSystemKeyOnSecondaryDisplay() = runBlocking {
        var shellCalls = 0
        val port = port(displayId = 39) {
            shellCalls += 1
            true
        }

        // WHY: 3 is KeyEvent.KEYCODE_HOME.
        val status = port.inject(PointerAction.Key(3))

        assertTrue(status is ActionStatus.Failed)
        assertEquals("UNSUPPORTED_GLOBAL_KEY_ON_VIRTUAL_SCREEN", (status as ActionStatus.Failed).code)
        assertEquals(0, shellCalls)
    }

    @Test
    fun allowsBackKeyOnSecondaryDisplay() = runBlocking {
        var lastCmd = ""
        val port = port(displayId = 39) { cmd ->
            lastCmd = cmd
            true
        }

        // WHY: 4 is KeyEvent.KEYCODE_BACK.
        val status = port.inject(PointerAction.Key(4))

        assertTrue(status is ActionStatus.Done)
        assertEquals("input -d 39 keyevent 4", lastCmd)
    }

    private fun port(
        displayId: Int = 0,
        gestureResult: GestureOutcome = GestureOutcome.Rejected,
        globalResult: Boolean = false,
        shell: suspend (String) -> Boolean,
    ): A11yDisplayPort {
        return A11yDisplayPort(
            displayId = displayId,
            driver = FakeDriver(gestureResult, globalResult),
            shell = ShellPointerDriver(shell),
        )
    }

    private class FakeDriver(
        private val gestureResult: GestureOutcome,
        private val globalResult: Boolean,
    ) : AccessibilityDriver {
        override val isConnected: Boolean = true

        override fun getActiveWindowRoot(displayId: Int): AccessibilityNodeInfo? = null

        override suspend fun dispatchGesture(
            displayId: Int,
            startX: Float,
            startY: Float,
            endX: Float,
            endY: Float,
            duration: Long,
        ): GestureOutcome = gestureResult

        override suspend fun takeScreenshot(displayId: Int): Bitmap? = null

        override fun performNodeAction(
            node: AccessibilityNodeInfo,
            action: Int,
            text: String?,
        ): Boolean = false

        override fun getDisplayMetrics(displayId: Int): Pair<Int, Int> = 100 to 100

        override fun performGlobalAction(action: Int): Boolean = globalResult
    }
}
