package com.niki914.zafiro.app.screen

import com.niki914.zafiro.api.util.runCatchingCancellable
import com.niki914.zafiro.business.permission.PermissionState
import com.niki914.zafiro.business.permission.PermissionState.GRANTED
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class ScreenAccessStatus(
    val consent: Boolean,
    val automatic: Boolean,
    val unlocked: Boolean,
    val accessibility: PermissionState,
    val connected: Boolean,
    val shizuku: PermissionState,
) {
    val ready get() = consent && unlocked && accessibility == GRANTED && connected
    val shizukuError get() = when (shizuku) {
        GRANTED -> null
        PermissionState.DENIED_BY_USER -> "SHIZUKU_DENIED"
        else -> "SHIZUKU_UNAVAILABLE"
    }

    fun blocked(): String? = when {
        !consent -> "CONSENT_DENIED"
        !unlocked -> "DEVICE_LOCKED"
        accessibility == GRANTED -> null
        automatic && accessibility == PermissionState.DENIED_BY_USER -> null
        else -> "ACCESSIBILITY_UNAVAILABLE"
    }
}

internal enum class RecoveryPhase { Idle, Waiting, Requesting, Connecting, Backoff, Ready, Failed }

internal data class RecoveryState(
    val phase: RecoveryPhase = RecoveryPhase.Idle,
    val attempt: Int = 0,
    val startedAt: Long = 0L,
    val error: String? = null,
) {
    val running get() = phase == RecoveryPhase.Waiting || phase == RecoveryPhase.Requesting ||
        phase == RecoveryPhase.Connecting || phase == RecoveryPhase.Backoff
}

internal class AccessibilityReadiness(
    private val scope: CoroutineScope,
    private val changes: StateFlow<Long>,
    private val status: () -> ScreenAccessStatus,
    private val request: suspend (activate: Boolean) -> PermissionState,
    private val restart: suspend () -> Boolean,
    private val now: () -> Long,
) {
    private val progress = MutableStateFlow(RecoveryState())
    val state = progress.asStateFlow()
    private val gate = Mutex()
    private var cycle: Deferred<String?>? = null
    private var waiters = 0

    suspend fun changed() = gate.withLock {
        if (cycle != null) return@withLock
        val previous = progress.value
        val current = status()
        if (current.ready) progress.value = previous.copy(phase = RecoveryPhase.Ready, error = null)
        else if (previous.phase == RecoveryPhase.Ready || (previous.error == "DEVICE_LOCKED" && current.unlocked)) {
            progress.value = RecoveryState()
        }
    }

    suspend fun await(userActivation: Boolean = false): String? {
        val pending = gate.withLock {
            val current = status()
            if (current.ready) {
                if (cycle == null) progress.value = progress.value.copy(phase = RecoveryPhase.Ready, error = null)
                return null
            }
            current.blocked()?.let { return it }
            if (cycle == null) {
                if (!userActivation) progress.value.error?.let { return it }
                progress.value = RecoveryState(RecoveryPhase.Waiting, startedAt = now())
                cycle = scope.async(start = CoroutineStart.LAZY) {
                    val remaining = 29_000L - (now() - progress.value.startedAt)
                    val result = withTimeoutOrNull(remaining) {
                        runCatchingCancellable { recover(userActivation, current.automatic) }
                    }?.getOrDefault("SERVICE_NOT_CONNECTED")
                    currentCoroutineContext().ensureActive()
                    val error = result ?: if (status().ready) null else "SERVICE_NOT_CONNECTED"
                    progress.value = progress.value.copy(
                        phase = if (error == null) RecoveryPhase.Ready else RecoveryPhase.Failed,
                        error = error,
                    )
                    error
                }
            }
            waiters++
            checkNotNull(cycle)
        }
        return try {
            pending.await()
        } finally {
            withContext(NonCancellable) {
                gate.withLock {
                    waiters--
                    if (waiters == 0) {
                        if (!pending.isCompleted) {
                            pending.cancel()
                            progress.value = if (progress.value.attempt == 0) RecoveryState() else
                                progress.value.copy(phase = RecoveryPhase.Failed, error = "SERVICE_NOT_CONNECTED")
                        }
                        cycle = null
                    }
                }
            }
        }
    }

    private suspend fun recover(immediate: Boolean, automatic: Boolean): String? {
        fun failure(s: ScreenAccessStatus): String? =
            s.blocked() ?: when {
                automatic && !s.automatic -> "SERVICE_NOT_CONNECTED"
                else -> null
            }

        suspend fun waitForChange(ms: Long, stop: (ScreenAccessStatus) -> Boolean) {
            withTimeoutOrNull(ms) { changes.first { stop(status()) } }
        }

        if (!automatic) {
            waitForChange(5_000L) { it.ready || failure(it) != null }
            val afterGrace = status()
            failure(afterGrace)?.let { return it }
            return if (afterGrace.ready) null else "SERVICE_NOT_CONNECTED"
        }

        // An enabled but unbound service may still attach on its own; a disabled one cannot.
        if (!immediate && status().accessibility == GRANTED) {
            waitForChange(3_000L) { it.ready || failure(it) != null }
            val afterGrace = status()
            failure(afterGrace)?.let { return it }
            if (afterGrace.ready) return null
            if (afterGrace.shizuku != GRANTED) {
                waitForChange(2_000L) { it.ready || failure(it) != null || it.shizuku == GRANTED }
                failure(status())?.let { return it }
                if (status().ready) return null
            }
        }

        for (number in 1..2) {
            val before = status()
            failure(before)?.let { return it }
            if (before.ready) return null
            if (!before.automatic) return "SERVICE_NOT_CONNECTED"
            before.shizukuError?.let { return it }
            val activate = before.accessibility != GRANTED
            progress.value = progress.value.copy(phase = RecoveryPhase.Requesting, attempt = number)
            val accepted = coroutineScope {
                val interrupted = async {
                    changes.first {
                        val s = status()
                        s.ready || failure(s) != null || s.shizuku != GRANTED
                    }
                }
                val call = async { request(activate) }
                select<PermissionState> {
                    interrupted.onAwait { call.cancel(); PermissionState.FAILED }
                    call.onAwait { interrupted.cancel(); it }
                }
            }
            val after = status()
            failure(after)?.let { return it }
            if (after.ready) return null
            after.shizukuError?.let { return it }
            if (accepted == GRANTED) {
                progress.value = progress.value.copy(phase = RecoveryPhase.Connecting)
                waitForChange(8_000L) { it.ready || failure(it) != null || it.shizuku != GRANTED }
                val connected = status()
                failure(connected)?.let { return it }
                if (connected.ready) return null
                connected.shizukuError?.let { return it }
            }
            if (number == 1) {
                progress.value = progress.value.copy(phase = RecoveryPhase.Backoff)
                waitForChange(5_000L) { it.ready || failure(it) != null || it.shizuku != GRANTED }
            } else if (accepted != GRANTED) {
                return "SERVICE_NOT_CONNECTED"
            }
        }
        val last = status()
        failure(last)?.let { return it }
        // WHY: an enabled service that never binds means the system kept a dead connection, which only a restart clears.
        if (!last.ready && last.accessibility == GRANTED) {
            progress.value = progress.value.copy(phase = RecoveryPhase.Requesting)
            restart()
        }
        return "SERVICE_NOT_CONNECTED"
    }
}
