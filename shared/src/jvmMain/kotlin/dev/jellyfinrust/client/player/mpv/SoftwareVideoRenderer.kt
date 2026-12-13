package dev.jellyfinrust.client.player.mpv

import androidx.compose.ui.unit.IntSize
import com.sun.jna.CallbackThreadInitializer
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import java.lang.ref.Reference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * Renders mpv's frames in software (`bgr0`) on its own thread, woken by mpv's update callback, at
 * the size the surface asks for. Each frame is rendered into a reused 64-byte-aligned buffer, then
 * copied into a new Skia [Image]; [draw] hands out the latest one. Nothing is rendered while hidden.
 */
class SoftwareVideoRenderer(private val api: MpvApi, handle: Pointer) {
    private val context: Pointer

    /** Held in a field: mpv keeps only the native function pointer, so the GC must not collect it. */
    private val onUpdate = MpvRenderUpdateCallback { requestUpdate() }

    private val lock = ReentrantLock()
    private val wake = lock.newCondition()
    private var updatePending = false
    private var redrawPending = false
    private var targetSize = IntSize.Zero
    private var visible = false
    private var released = false

    private val frameLock = Any()
    private var image: Image? = null
    private val frameCount = MutableStateFlow(0L)

    /** Counts published frames; collect it to know when to draw again. */
    val frames: StateFlow<Long> = frameCount.asStateFlow()

    private val thread: Thread

    init {
        val apiType = nativeString("sw")
        val params = renderParams(MpvConstants.RENDER_PARAM_API_TYPE to apiType)
        val result = PointerByReference()
        val status = api.mpv_render_context_create(result, handle, params[0].pointer)
        Reference.reachabilityFence(apiType)
        Reference.reachabilityFence(params)
        if (status < 0) throw MpvUnavailableException("The video renderer couldn't start: ${api.mpv_error_string(status)}")
        context = result.value
        // Keep mpv's callback thread attached to the JVM instead of attaching it for every frame.
        Native.setCallbackThreadInitializer(onUpdate, CallbackThreadInitializer(true, false, "mpv-render-update"))
        api.mpv_render_context_set_update_callback(context, onUpdate, null)
        thread = thread(name = "mpv-render", isDaemon = true) { renderLoop() }
    }

    /** The pixel size to render at; see [renderSize]. Below 16×16 nothing is rendered. */
    fun setTargetSize(size: IntSize) = lock.withLock {
        if (size != targetSize) {
            targetSize = size
            redrawPending = true
            wake.signalAll()
        }
    }

    fun setVisible(visible: Boolean) = lock.withLock {
        if (visible != this.visible) {
            this.visible = visible
            if (visible) redrawPending = true
            wake.signalAll()
        }
    }

    /** Runs [block] with the latest frame, if any. The frame stays valid only inside [block]. */
    fun draw(block: (Image) -> Unit) {
        synchronized(frameLock) { image?.let(block) }
    }

    /** Stops the render thread and frees the render context. Call before destroying the mpv handle. */
    fun release() {
        lock.withLock {
            if (released) return
            released = true
            wake.signalAll()
        }
        thread.join()
        api.mpv_render_context_set_update_callback(context, null, null)
        api.mpv_render_context_free(context)
        synchronized(frameLock) {
            image?.close()
            image = null
        }
    }

    private fun requestUpdate() = lock.withLock {
        updatePending = true
        wake.signalAll()
    }

    private fun renderLoop() {
        val skipFlag = Memory(4).apply { setInt(0, 1) }
        val skipParams = renderParams(MpvConstants.RENDER_PARAM_SKIP_RENDERING to skipFlag)
        var target: Target? = null
        try {
            while (true) {
                val size: IntSize
                val show: Boolean
                val redraw: Boolean
                lock.withLock {
                    while (!released && !updatePending && !redrawPending) wake.await()
                    if (released) return
                    redraw = redrawPending
                    updatePending = false
                    redrawPending = false
                    size = targetSize
                    show = visible
                }
                val newFrame = api.mpv_render_context_update(context) and MpvConstants.RENDER_UPDATE_FRAME != 0L
                if (!newFrame && !redraw) continue
                if (!show || size.width < MIN_SIDE || size.height < MIN_SIDE) {
                    // Consume the frame without drawing it, so playback doesn't wait for us.
                    if (newFrame) api.mpv_render_context_render(context, skipParams[0].pointer)
                    continue
                }
                val t = target?.takeIf { it.size == size } ?: Target(size).also {
                    target?.close()
                    target = it
                }
                if (api.mpv_render_context_render(context, t.params[0].pointer) >= 0) publish(t)
            }
        } finally {
            target?.close()
            Reference.reachabilityFence(skipFlag)
        }
    }

    private fun publish(target: Target) {
        val bytes = target.buffer.size
        val data = Data.makeUninitialized(bytes.toInt())
        val next = try {
            Pointer(data.writableData()).getByteBuffer(0, bytes).put(target.buffer.pointer.getByteBuffer(0, bytes))
            Image.makeRaster(target.info, data, target.stride)
        } finally {
            data.close() // the image keeps its own reference
        }
        val previous = synchronized(frameLock) {
            image.also { image = next }
        }
        // No draw can be using it: drawing holds frameLock, and the swap above waited for it.
        previous?.close()
        frameCount.update { it + 1 }
    }

    /** The buffer and render parameters for one frame size. */
    private class Target(val size: IntSize) : AutoCloseable {
        val stride = align64(size.width * 4)
        val buffer = AlignedMemory(stride.toLong() * size.height)
        val info = ImageInfo(size.width, size.height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
        private val sizeParam = Memory(8).apply {
            setInt(0, size.width)
            setInt(4, size.height)
        }
        private val formatParam = nativeString("bgr0")
        private val strideParam = Memory(Native.SIZE_T_SIZE.toLong()).apply {
            if (Native.SIZE_T_SIZE == 8) setLong(0, stride.toLong()) else setInt(0, stride)
        }
        val params = renderParams(
            MpvConstants.RENDER_PARAM_SW_SIZE to sizeParam,
            MpvConstants.RENDER_PARAM_SW_FORMAT to formatParam,
            MpvConstants.RENDER_PARAM_SW_STRIDE to strideParam,
            MpvConstants.RENDER_PARAM_SW_POINTER to buffer.pointer,
        )

        override fun close() {
            buffer.close()
        }
    }

    private companion object {
        const val MIN_SIDE = 16
    }
}
