// 保护：转移虚拟屏后，旧会话不能收到截图或继续发送输入。
package com.niki914.zafiro.app.screen

import com.niki914.zafiro.api.screen.ActResult
import com.niki914.zafiro.api.screen.ImageFrame
import com.niki914.zafiro.api.screen.Screen
import com.niki914.zafiro.api.screen.ScreenAction
import com.niki914.zafiro.api.screen.ScreenId
import com.niki914.zafiro.api.screen.ScreenImageUnavailable
import com.niki914.zafiro.api.screen.ScreenKind
import com.niki914.zafiro.api.screen.ScreenSnapshot
import com.niki914.zafiro.api.screen.ShowResult
import com.niki914.zafiro.api.screen.ShowTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenLeaseTest {
    @Test fun ownershipChangeCancelsCaptureAndRejectsRetainedHandles() = runTest {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val display = object : Screen {
            override val id = ScreenId("vd-3")
            override val kind = ScreenKind.VirtualDisplay
            override suspend fun snapshot(): ScreenSnapshot = error("Unexpected read")
            override suspend fun act(action: ScreenAction): ActResult = error("Unexpected input")
            override suspend fun show(target: ShowTarget): ShowResult = error("Unexpected launch")
            override suspend fun image(): ImageFrame {
                started.complete(Unit)
                try { delay(5_000) } finally { cancelled.complete(Unit) }
                return ImageFrame(id, 1, 1, byteArrayOf(1))
            }
        }
        val old = ScreenLease("old", display)
        val capture = async { runCatching { old.image() }.exceptionOrNull() }
        started.await()
        old.revoke()
        assertTrue(capture.await() is ScreenImageUnavailable)
        assertTrue(cancelled.isCompleted)
        assertEquals(ActResult.Failed("ACTION_UNVERIFIED", null), old.act(ScreenAction.Key(4)))
    }
}
