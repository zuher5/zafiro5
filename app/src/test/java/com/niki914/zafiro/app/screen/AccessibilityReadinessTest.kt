// 保护：多个会话等待同一次系统重连，超时后不循环等待，撤销权限立即停止。
package com.niki914.zafiro.app.screen

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AccessibilityReadinessTest {
    private val generation = MutableStateFlow(0L)
    private val enabled = MutableStateFlow(true)
    private val gate = AccessibilityReadiness(generation, { enabled.map { Unit } }) {
        when {
            !enabled.value -> AccessibilityStatus.Disabled
            generation.value % 2L == 1L -> AccessibilityStatus.Ready
            else -> AccessibilityStatus.Connecting
        }
    }

    @Test fun lateBindingServesBothConversations() = runTest {
        val first = async { gate.await() }
        val second = async { gate.await() }
        advanceTimeBy(4_000)
        assertTrue(gate.waiting.value)
        generation.value++
        assertEquals(AccessibilityStatus.Ready, first.await())
        assertEquals(AccessibilityStatus.Ready, second.await())
    }

    @Test fun cancellationDoesNotBlockTheNextConversation() = runTest {
        val first = async { gate.await() }
        val second = async { gate.await() }
        runCurrent()
        first.cancelAndJoin()
        generation.value++
        assertEquals(AccessibilityStatus.Ready, second.await())
    }

    @Test fun revokedPermissionEndsTheWaitImmediately() = runTest {
        val result = async { gate.await() }
        advanceTimeBy(350)
        enabled.value = false
        assertEquals(AccessibilityStatus.Disabled, result.await())
        assertEquals(350L, currentTime)
    }

    @Test fun repeatedRequestsShareTheDeadlineUntilTheServiceChanges() = runTest {
        val other = async { gate.await() }
        assertEquals(AccessibilityStatus.TimedOut, gate.await())
        other.await()
        gate.await()
        assertEquals(8_000L, currentTime)
        generation.value++
        assertEquals(AccessibilityStatus.Ready, gate.await())
    }

    @Test fun manualRetryAllowsAnotherBoundedWait() = runTest {
        gate.await()
        gate.retry()
        val retry = async { gate.await() }
        advanceTimeBy(100)
        generation.value++
        assertEquals(AccessibilityStatus.Ready, retry.await())
    }
}
