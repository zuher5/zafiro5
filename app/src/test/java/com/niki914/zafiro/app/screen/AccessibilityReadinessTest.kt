// 保护：多个任务共用恢复预算，撤销、取消和耗尽次数后不得再次激活服务。
package com.niki914.zafiro.app.screen

import com.niki914.zafiro.business.permission.PermissionState
import com.niki914.zafiro.business.permission.PermissionState.DENIED_BY_USER
import com.niki914.zafiro.business.permission.PermissionState.GRANTED
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AccessibilityReadinessTest {
    private var status = ScreenAccessStatus(true, true, true, GRANTED, false, GRANTED)
    private val changes = MutableStateFlow(0L)
    private val attempts = mutableListOf<Pair<Long, Boolean>>()
    private var restarts = 0
    private fun update(next: ScreenAccessStatus) {
        status = next
        changes.value++
    }

    private fun TestScope.coordinator(
        call: suspend (Boolean) -> PermissionState = { GRANTED },
    ) = AccessibilityReadiness(this, changes, { status }, { first ->
        attempts += currentTime to first
        call(first)
    }, {
        restarts++
        false
    }, { currentTime })

    @Test fun naturalReconnectDoesNotInvokeShizuku() = runTest {
        val shared = coordinator()
        val task = async { shared.await() }
        advanceTimeBy(2_000)
        update(status.copy(connected = true))
        assertNull(task.await())
        assertTrue(attempts.isEmpty())
    }

    @Test fun lateWaiterSharesBothAttemptsAndDoesNotResetExhaustedBudget() = runTest {
        val shared = coordinator()
        val first = async { shared.await() }
        advanceTimeBy(12_000)
        val late = async { shared.await() }
        assertEquals(listOf("SERVICE_NOT_CONNECTED", "SERVICE_NOT_CONNECTED", "SERVICE_NOT_CONNECTED"),
            listOf(first.await(), late.await(), shared.await()))
        assertEquals(listOf(3_000L to false, 16_000L to false), attempts)
        assertEquals(24_000L, currentTime)
    }

    @Test fun stalledShizukuCallCannotExtendTheDeadline() = runTest {
        val shared = coordinator { delay(40_000); GRANTED }
        assertEquals("SERVICE_NOT_CONNECTED", shared.await())
        assertEquals(29_000L, currentTime)
    }

    @Test fun cancellingOneWaiterKeepsRecoveryAliveForAnother() = runTest {
        val shared = coordinator()
        val first = async { shared.await() }
        val second = async { shared.await() }
        advanceTimeBy(4_000)
        first.cancelAndJoin()
        advanceTimeBy(13_000)
        update(status.copy(connected = true))
        assertNull(second.await())
        assertEquals(2, attempts.size)
    }

    @Test fun cancellingLastWaiterStopsRecoveryDuringBackoff() = runTest {
        val shared = coordinator()
        val pending = async { shared.await() }
        advanceTimeBy(12_000)
        pending.cancelAndJoin()
        advanceTimeBy(20_000)
        assertEquals(1, attempts.size)
    }

    @Test fun automaticRecoveryActivatesDisabledServiceWithoutManualRetry() = runTest {
        status = status.copy(accessibility = DENIED_BY_USER)
        val shared = coordinator { initial ->
            if (initial) update(status.copy(accessibility = GRANTED))
            GRANTED
        }
        val pending = async { shared.await() }
        runCurrent()
        update(status.copy(connected = true))
        assertNull(pending.await())
        assertEquals(listOf(0L to true), attempts)
    }

    @Test fun disabledServiceStaysOffWhenAutoRecoveryIsOff() = runTest {
        status = status.copy(accessibility = DENIED_BY_USER, automatic = false)
        assertEquals("ACCESSIBILITY_UNAVAILABLE", coordinator().await())
        assertTrue(attempts.isEmpty())
    }

    @Test fun failedActivationRetriesOnceAfterBackoff() = runTest {
        status = status.copy(accessibility = DENIED_BY_USER)
        var calls = 0
        val shared = coordinator { initial ->
            calls++
            if (calls == 2) update(status.copy(accessibility = GRANTED))
            if (calls == 1) PermissionState.FAILED else if (initial) GRANTED else PermissionState.FAILED
        }
        val pending = async { shared.await() }
        runCurrent()
        advanceTimeBy(5_000)
        runCurrent()
        update(status.copy(connected = true))
        assertNull(pending.await())
        assertEquals(listOf(0L to true, 5_000L to true), attempts)
    }

    @Test fun optOutAbortsAnInFlightRequest() = runTest {
        val shared = coordinator { delay(10_000); GRANTED }
        val pending = async { shared.await() }
        advanceTimeBy(3_500)
        update(status.copy(automatic = false))
        assertEquals("SERVICE_NOT_CONNECTED", pending.await())
        assertEquals(3_500L, currentTime)
    }

    @Test fun userRetryWakesAnExhaustedCycleWithoutReactivatingAnEnabledService() = runTest {
        val shared = coordinator()
        assertEquals("SERVICE_NOT_CONNECTED", shared.await())
        val retry = async { shared.await(userActivation = true) }
        advanceTimeBy(100)
        update(status.copy(connected = true))
        assertNull(retry.await())
        assertEquals(24_000L to false, attempts.last())
    }

    @Test fun unknownPermissionCannotTriggerActivationEvenFromSetup() = runTest {
        status = status.copy(accessibility = PermissionState.UNKNOWN)
        val shared = coordinator()
        assertEquals("ACCESSIBILITY_UNAVAILABLE", shared.await(userActivation = true))
        assertTrue(attempts.isEmpty())
    }

    @Test fun enabledServiceThatNeverBindsRestartsTheProcessOnce() = runTest {
        assertEquals("SERVICE_NOT_CONNECTED", coordinator().await())
        assertEquals(1, restarts)
        assertEquals(2, attempts.size)
    }

    @Test fun shizukuReturningDuringNormalWaitCanAssist() = runTest {
        status = status.copy(shizuku = PermissionState.UNAVAILABLE)
        val shared = coordinator()
        val pending = async { shared.await() }
        advanceTimeBy(4_000)
        update(status.copy(shizuku = GRANTED))
        advanceTimeBy(100)
        update(status.copy(connected = true))
        assertNull(pending.await())
        assertEquals(listOf(4_000L to false), attempts)
    }

    @Test fun passiveWaitingDoesNotActivateTheService() = runTest {
        status = status.copy(automatic = false)
        assertEquals("SERVICE_NOT_CONNECTED", coordinator().await())
        assertEquals(5_000L, currentTime)
        assertTrue(attempts.isEmpty())
    }

    @Test fun lockAndRevocationStopAnyPendingRetry() = runTest {
        val original = status
        for (blocked in listOf(original.copy(unlocked = false), original.copy(consent = false), original.copy(shizuku = DENIED_BY_USER))) {
            update(original)
            val shared = coordinator()
            val pending = async { shared.await() }
            advanceTimeBy(4_000)
            update(blocked)
            assertEquals(blocked.blocked() ?: blocked.shizukuError, pending.await())
        }
        assertEquals(3, attempts.size)
    }
}
