package com.niki914.zafiro.app.screen

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal enum class AccessibilityStatus { Ready, Disabled, Connecting, TimedOut, Unknown }

/** Only the first caller waits for Android to bind. A timeout belongs to that service generation. */
internal class AccessibilityReadiness(
    private val generation: StateFlow<Long>,
    private val permissionChanges: () -> Flow<Unit>,
    private val observe: () -> AccessibilityStatus,
) {
    private val gate = Mutex()
    private val _waiting = MutableStateFlow(false)
    val waiting = _waiting.asStateFlow()
    @Volatile private var timedOutAt: Long? = null

    fun retry() { timedOutAt = null }

    suspend fun await(): AccessibilityStatus = gate.withLock {
        val start = generation.value
        val status = observe()
        if (status != AccessibilityStatus.Connecting) {
            timedOutAt = null
            return status
        }
        if (timedOutAt == start) return AccessibilityStatus.TimedOut
        val changes = merge(generation.map { Unit }, permissionChanges())
        suspend fun waitForChange(ms: Long) = withTimeoutOrNull(ms) {
            changes.map { observe() }.first { it != AccessibilityStatus.Connecting }
        }
        try {
            waitForChange(3_000L)?.let { return it }
            _waiting.value = true
            waitForChange(5_000L)?.let { return it }
            val last = observe()
            if (last != AccessibilityStatus.Connecting) return last
            timedOutAt = start
            AccessibilityStatus.TimedOut
        } finally {
            _waiting.value = false
        }
    }
}
