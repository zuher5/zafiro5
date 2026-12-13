package com.niki914.zafiro.app.screen

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.core.graphics.createBitmap
import com.niki914.logging.Logger
import com.niki914.shizuku.display.VirtualDisplayController
import com.niki914.zafiro.api.screen.ImageFrame
import com.niki914.zafiro.api.screen.ScreenId
import com.niki914.zafiro.api.screen.ScreenImageUnavailable
import com.niki914.zafiro.api.util.runCatchingCancellable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.nio.Buffer
import java.nio.ByteBuffer

/**
 * 唯一的 ImageReader 消费者。小窗缩放和原尺寸截图共用渲染线程，编码在外部进行。
 */
internal class VirtualDisplayFrames private constructor(
    val width: Int,
    val height: Int,
    private val reader: ImageReader,
    private val thread: HandlerThread,
    private val handler: Handler,
) {
    var displayId: Int = -1
        private set

    @Volatile
    private var highQuality: Boolean = false

    @Volatile
    private var paused: Boolean = true

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val previews = MutableStateFlow<Bitmap?>(null)
    val frames: StateFlow<Bitmap?> = previews.asStateFlow()

    private var fullFrame: Bitmap? = null
    private var held: Image? = null
    private var captured: CompletableDeferred<Bitmap?>? = null
    private val captureGate = Mutex()
    @Volatile private var launchAt = 0L
    @Volatile private var launching = false
    private var lastProcessedAt = 0L
    private var pending = false

    @Volatile
    var released = false
        private set

    fun beginLaunch() {
        launching = true
        launchAt = System.nanoTime()
        handler.post {
            held?.close()
            held = null
            fullFrame = null
            previews.value = null
            captured?.complete(null)
            captured = null
        }
    }

    fun endLaunch() {
        launching = false
        handler.post { scheduleNext() }
    }

    suspend fun capture(screen: ScreenId): ImageFrame = captureGate.withLock {
        val request = CompletableDeferred<Bitmap?>()
        val start = launchAt
        if (released || launching || !handler.post {
                if (released || launching || launchAt != start) request.complete(null)
                else {
                    captured = request
                    drawLatest()
                }
            }) throw ScreenImageUnavailable("FRAME_UNAVAILABLE")
        val frame = try {
            withTimeoutOrNull(2_000L) { request.await() } ?: throw ScreenImageUnavailable("FRAME_UNAVAILABLE")
        } finally {
            request.cancel()
            handler.post { if (captured === request) captured = null }
        }
        try {
            val png = withContext(Dispatchers.Default) {
                val pixels = IntArray(width)
                val visible = (0 until height).any { y ->
                    frame.getPixels(pixels, 0, width, 0, y, width, 1)
                    pixels.any { it and 0x00ffffff != 0 }
                }
                if (!visible) throw ScreenImageUnavailable("FRAME_UNAVAILABLE")
                ByteArrayOutputStream().use { bytes ->
                    if (!frame.compress(Bitmap.CompressFormat.PNG, 100, bytes)) throw ScreenImageUnavailable("CODEC_UNAVAILABLE")
                    bytes.toByteArray()
                }
            }
            if (released || launching || launchAt != start) throw ScreenImageUnavailable("FRAME_UNAVAILABLE")
            ImageFrame(screen, width, height, png)
        } finally {
            frame.recycle()
        }
    }

    fun setHighQuality(enabled: Boolean) {
        if (highQuality != enabled) {
            highQuality = enabled
        }
    }

    fun setPaused(isPaused: Boolean) {
        if (released) return
        handler.post {
            if (released || paused == isPaused) return@post
            paused = isPaused
            if (!isPaused) {
                scheduleNext()
            }
        }
    }

    init {
        reader.setOnImageAvailableListener({
            if (released) return@setOnImageAvailableListener
            if ((paused || launching) && captured == null) {
                // Drain the queue even at zero preview FPS. Keep one buffer for a static scene.
                val image = acquire() ?: return@setOnImageAvailableListener
                held?.close()
                held = image
            } else scheduleNext()
        }, handler)
    }

    fun release() {
        if (released) return
        released = true
        reader.setOnImageAvailableListener(null, null)
        handler.post {
            captured?.complete(null)
            captured = null
            held?.close()
            held = null
            reader.close()
            fullFrame = null
            previews.value = null
            thread.quitSafely()
        }
    }

    private fun scheduleNext() {
        if (pending || released || launching || (paused && captured == null)) return
        pending = true
        val interval = if (highQuality) FRAME_INTERVAL_HIGH_QUALITY_MS else FRAME_INTERVAL_LOW_POWER_MS
        val wait = lastProcessedAt + interval - SystemClock.uptimeMillis()
        val task = Runnable {
            pending = false
            lastProcessedAt = SystemClock.uptimeMillis()
            drawLatest()
        }
        if (wait > 0) handler.postDelayed(task, wait) else handler.post(task)
    }

    private fun acquire(): Image? {
        val image = runCatchingCancellable {
            reader.acquireLatestImage()
        }.onFailure { error ->
            Logger.w(TAG, "acquireLatestImage failed", error)
        }.getOrNull() ?: return null
        if (image.timestamp > 0 && image.timestamp < launchAt) {
            image.close()
            return null
        }
        return image
    }

    private fun drawLatest() {
        if (released || launching || (paused && captured == null)) return
        val image = acquire()?.also { held?.close() } ?: held
        held = null
        if (image == null) {
            fullFrame?.let { publish(it) }
            return
        }

        try {
            val plane = image.planes[0]
            val strideWidth = plane.rowStride / plane.pixelStride
            var bitmap = fullFrame
            if (bitmap == null || bitmap.width != strideWidth || bitmap.height != height) {
                bitmap = createBitmap(strideWidth, height)
                fullFrame = bitmap
            }
            val buffer = plane.buffer
            (buffer as Buffer).rewind()
            if (buffer.remaining() >= bitmap.byteCount) {
                bitmap.copyPixelsFromBuffer(buffer)
            } else {
                val tempBuffer = ByteBuffer.allocateDirect(bitmap.byteCount)
                tempBuffer.put(buffer)
                (tempBuffer as Buffer).rewind()
                bitmap.copyPixelsFromBuffer(tempBuffer)
            }
            publish(bitmap)
        } catch (error: Exception) { // githooks:ignore bare-catch 保护渲染线程不被底层图形异常击垮
            fullFrame = null
            captured?.complete(null)
            captured = null
            Logger.w(TAG, "drawLatest failed", error)
        } finally {
            image.close()
        }
    }

    private fun publish(bitmap: Bitmap) {
        if (released || launching) return
        fun copy(w: Int, h: Int): Bitmap = createBitmap(w, h).also {
            Canvas(it).drawBitmap(bitmap, Rect(0, 0, width, height), Rect(0, 0, w, h), paint)
        }
        captured?.let { request ->
            captured = null
            if (request.isActive) request.complete(copy(width, height))
        }
        if (!paused) {
            val w = if (highQuality) width else minOf(PREVIEW_MINI_MAX_WIDTH, width)
            previews.value = copy(w, maxOf(1, height * w / width))
        }
    }

    companion object {
        private const val TAG = "niki914_zafiro_VirtualDisplayFrames"
        private const val FRAME_INTERVAL_LOW_POWER_MS = 80L
        private const val FRAME_INTERVAL_HIGH_QUALITY_MS = 16L
        private const val PREVIEW_MINI_MAX_WIDTH = 360

        suspend fun open(
            controller: VirtualDisplayController,
            width: Int,
            height: Int,
            dpi: Int,
        ): VirtualDisplayFrames? {
            val thread = HandlerThread("zafiro-vd-render").apply { start() }
            val handler = Handler(thread.looper)
            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
            val frames = VirtualDisplayFrames(width, height, reader, thread, handler)
            try {
                val id = controller.create(reader.surface, width, height, dpi)
                if (id <= 0) return null
                frames.displayId = id
                return frames
            } finally {
                if (frames.displayId <= 0) frames.release()
            }
        }
    }
}
