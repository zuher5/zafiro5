package com.niki914.zafiro.app.screen

import com.niki914.zafiro.api.screen.ActResult
import com.niki914.zafiro.api.screen.Screen
import com.niki914.zafiro.api.screen.ScreenAction
import com.niki914.zafiro.api.screen.ScreenImageUnavailable
import com.niki914.zafiro.api.screen.ScreenTreeUnavailable
import com.niki914.zafiro.api.screen.ShowResult
import com.niki914.zafiro.api.screen.ShowTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select

// A tool can retain a Screen across a suspension, even after its conversation is replaced.
internal class ScreenLease(val owner: String, private val display: Screen) : Screen by display {
    private val expired = CompletableDeferred<Unit>()

    fun revoke() { expired.complete(Unit) }

    private suspend fun <T : Any> whileOwned(operation: suspend () -> T): T? = coroutineScope {
        if (expired.isCompleted) return@coroutineScope null
        val task = async { operation() }
        select<T?> {
            expired.onAwait { task.cancel(); null }
            task.onAwait { if (expired.isCompleted) null else it }
        }
    }

    override suspend fun snapshot() = whileOwned { display.snapshot() }
        ?: throw ScreenTreeUnavailable("Display ownership changed.", "SCREEN_UNAVAILABLE_IN_SESSION")

    override suspend fun image() = whileOwned { display.image() }
        ?: throw ScreenImageUnavailable("SCREEN_UNAVAILABLE_IN_SESSION")

    override suspend fun act(action: ScreenAction) = whileOwned { display.act(action) }
        ?: ActResult.Failed("ACTION_UNVERIFIED", null)

    override suspend fun show(target: ShowTarget) = whileOwned { display.show(target) }
        ?: ShowResult.Failed("SCREEN_UNAVAILABLE_IN_SESSION")
}
