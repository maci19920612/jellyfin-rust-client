@file:OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class, BetaInteropApi::class)
@file:Suppress("DEPRECATION") // OpenGL ES: the only GPU output libmpv's render API has.

package dev.jellyfinrust.client.player.mpv

import cnames.structs.mpv_handle
import dev.jellyfinrust.client.platform.IosAppState
import dev.jellyfinrust.client.player.mpv.native.mpv_opengl_fbo
import dev.jellyfinrust.client.player.mpv.native.mpv_opengl_init_params
import cnames.structs.mpv_render_context
import dev.jellyfinrust.client.player.mpv.native.mpv_render_context_create
import dev.jellyfinrust.client.player.mpv.native.mpv_render_context_free
import dev.jellyfinrust.client.player.mpv.native.mpv_render_context_render
import dev.jellyfinrust.client.player.mpv.native.mpv_render_context_set_update_callback
import dev.jellyfinrust.client.player.mpv.native.mpv_render_context_update
import dev.jellyfinrust.client.player.mpv.native.mpv_render_param
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.cstr
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.CoreFoundation.CFBundleGetBundleWithIdentifier
import platform.CoreFoundation.CFBundleGetFunctionPointerForName
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.EAGL.EAGLContext
import platform.EAGL.kEAGLRenderingAPIOpenGLES3
import platform.EAGL.presentRenderbuffer
import platform.EAGL.renderbufferStorage
import platform.QuartzCore.CAEAGLLayer
import platform.darwin.dispatch_async
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_sync
import platform.gles2.GL_COLOR_ATTACHMENT0
import platform.gles2.GL_COLOR_BUFFER_BIT
import platform.gles2.GL_FRAMEBUFFER
import platform.gles2.GL_FRAMEBUFFER_COMPLETE
import platform.gles2.GL_RENDERBUFFER
import platform.gles2.GL_RENDERBUFFER_HEIGHT
import platform.gles2.GL_RENDERBUFFER_WIDTH
import platform.gles2.glBindFramebuffer
import platform.gles2.glBindRenderbuffer
import platform.gles2.glCheckFramebufferStatus
import platform.gles2.glClear
import platform.gles2.glClearColor
import platform.gles2.glDeleteFramebuffers
import platform.gles2.glDeleteRenderbuffers
import platform.gles2.glFinish
import platform.gles2.glFramebufferRenderbuffer
import platform.gles2.glGenFramebuffers
import platform.gles2.glGenRenderbuffers
import platform.gles2.glGetRenderbufferParameteriv
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Draws mpv's frames with the GPU into the layer of the player's view. Everything that touches
 * OpenGL or the render context runs on [queue], one step at a time, woken by mpv's update callback.
 * Without a layer, or while the app is in the background (where iOS forbids GPU work), nothing is
 * drawn; frames that still arrive without a layer are dropped, so playback never waits. In the
 * background the player switches the video track off, so no frames arrive there at all. Its end
 * keeps to that too: [stop] ends the drawing anywhere, [release] frees what the GPU holds only on screen.
 */
internal class MpvGlRenderer(handle: CPointer<mpv_handle>) {
    private val queue = dispatch_queue_create("dev.jellyfinrust.mpv.render", null)
    private val gl: EAGLContext = EAGLContext(kEAGLRenderingAPIOpenGLES3) // every device iOS 18 runs on has it
    private val self = StableRef.create(this)
    private val stepsQueued = AtomicInt(0)

    // Used only on the queue.
    private var context: CPointer<mpv_render_context>? = null
    private var layer: CAEAGLLayer? = null
    private var framebuffer = 0u
    private var renderbuffer = 0u
    private var width = 0
    private var height = 0
    private var background = !IosAppState.inForeground

    /** The render context of a renderer that has stopped ([stop]), until it is freed ([release]). */
    private var retired: CPointer<mpv_render_context>? = null

    /** No frame of the current file was drawn yet. */
    private var black = true
    private var drawn = 0
    private var gpuUses = 0

    /** The size frames are drawn at, in pixels, how many were, and whether the last one is gone: for tests. */
    internal val drawSize: Pair<Int, Int> get() = onQueue { width to height }
    internal val framesDrawn: Int get() = onQueue { drawn }
    internal val showsBlack: Boolean get() = onQueue { black }

    /** How many times the GPU's context was taken, for whatever: for tests. */
    internal val gpuWork: Int get() = onQueue { gpuUses }

    private fun <T : Any> onQueue(read: () -> T): T {
        lateinit var value: T
        dispatch_sync(queue) { value = read() }
        return value
    }

    init {
        var failure: String? = null
        dispatch_sync(queue) {
            onGl {
                memScoped {
                    val created = alloc<CPointerVar<mpv_render_context>>()
                    val init = alloc<mpv_opengl_init_params>()
                    init.get_proc_address = staticCFunction(::glFunction)
                    init.get_proc_address_ctx = null
                    val result = mpv_render_context_create(
                        created.ptr, handle,
                        params(PARAM_API_TYPE to "opengl".cstr.getPointer(this), PARAM_OPENGL_INIT to init.ptr),
                    )
                    if (result < 0) failure = mpvError(result) else context = created.value
                }
            }
        }
        failure?.let {
            self.dispose()
            throw IllegalStateException("The video renderer couldn't start: $it")
        }
        mpv_render_context_set_update_callback(context, staticCFunction(::onMpvUpdate), self.asCPointer())
    }

    /**
     * The view has (or has resized) [target]; call it on the main thread. False when no buffer could
     * be made for it, so the view should try again. In the background it only remembers the layer.
     */
    fun setLayer(target: CAEAGLLayer): Boolean = onQueue {
        if (context == null) return@onQueue true // stopped: the view of a player that is gone
        layer = target
        if (background) true else drawInLayer(target)
    }

    /** The view is gone: nothing may draw into its layer any more. A later view's layer stays. Doesn't wait. */
    fun clearLayer(target: CAEAGLLayer) = dispatch_async(queue) {
        if (layer == target) { // not ===: Kotlin may wrap the same object twice
            layer = null
            width = 0
            height = 0
        }
    }

    /** iOS ends apps that use the GPU in the background, so this returns only once the last frame is done. */
    fun setInBackground(inBackground: Boolean) = dispatch_sync(queue) {
        if (background == inBackground) return@dispatch_sync
        if (inBackground && context != null) onGl { glFinish() }
        background = inBackground
        if (!inBackground && context != null) layer?.let { drawInLayer(it) } ?: onGl { step(redraw = false) }
    }

    /** Takes the last file's picture off the screen; mpv doesn't ask for that itself. Black until the next frame. */
    fun blank() = dispatch_async(queue) {
        black = true
        if (context != null && !background && layer != null && width > 0) onGl { presentBlack() }
    }

    /** Makes the buffer for [target]'s current size and draws the current picture into it. */
    private fun drawInLayer(target: CAEAGLLayer): Boolean {
        var ready = false
        onGl {
            if (framebuffer == 0u) createBuffers()
            glBindRenderbuffer(GL_RENDERBUFFER.toUInt(), renderbuffer)
            val stored = gl.renderbufferStorage(GL_RENDERBUFFER.toULong(), fromDrawable = target)
            glBindFramebuffer(GL_FRAMEBUFFER.toUInt(), framebuffer)
            glFramebufferRenderbuffer(GL_FRAMEBUFFER.toUInt(), GL_COLOR_ATTACHMENT0.toUInt(), GL_RENDERBUFFER.toUInt(), renderbuffer)
            ready = stored && glCheckFramebufferStatus(GL_FRAMEBUFFER.toUInt()) == GL_FRAMEBUFFER_COMPLETE.toUInt()
            memScoped {
                val size = alloc<IntVar>()
                glGetRenderbufferParameteriv(GL_RENDERBUFFER.toUInt(), GL_RENDERBUFFER_WIDTH.toUInt(), size.ptr)
                width = if (ready) size.value else 0
                glGetRenderbufferParameteriv(GL_RENDERBUFFER.toUInt(), GL_RENDERBUFFER_HEIGHT.toUInt(), size.ptr)
                height = if (ready) size.value else 0
            }
            if (ready) step(redraw = true) // a paused picture is drawn again at the new size
        }
        return ready
    }

    /**
     * Stops drawing for good: no frame, layer or wake-up of mpv's does anything from here on. It uses
     * no GPU, so it may be called in the background. Call it once, and not from mpv's threads.
     */
    fun stop() = dispatch_sync(queue) {
        val c = context ?: return@dispatch_sync
        context = null
        layer = null
        width = 0
        height = 0
        mpv_render_context_set_update_callback(c, null, null)
        retired = c
    }

    /**
     * Frees the render context and the buffers of a renderer that has stopped, before the mpv handle
     * is destroyed. That is GPU work, for which iOS ends an app in the background: there nothing is
     * done and the answer is false, to be asked again when the app is back on screen. The answer is
     * true once, when it is done.
     *
     * Whether the app is in the background is read on the queue, where [setInBackground] sets it
     * before the notification of it returns: so iOS waits for a release that has begun.
     */
    fun release(): Boolean {
        var done = false
        dispatch_sync(queue) {
            if (background) return@dispatch_sync
            val c = retired
            retired = null
            onGl {
                if (c != null) mpv_render_context_free(c)
                deleteBuffers()
            }
            done = true
        }
        // No callback runs after the context is freed; steps still queued hold this object themselves.
        if (done) self.dispose()
        return done
    }

    /** Called on one of mpv's threads, which must not be held up. Wake-ups meanwhile become one step. */
    fun requestStep() {
        if (stepsQueued.addAndFetch(1) > 1) return
        dispatch_async(queue) {
            stepsQueued.store(0)
            // Not in the background, where the last frames of a video track being switched off still wake this: the GPU's context is not even taken there.
            if (context != null && !background) onGl { step(redraw = false) }
        }
    }

    private fun step(redraw: Boolean) {
        val c = context ?: return
        if (background) return // mpv may use the GPU even for a frame it is told to skip; the player has the video track off there
        val newFrame = mpv_render_context_update(c) and MpvConstants.RENDER_UPDATE_FRAME.toULong() != 0uL
        if (!newFrame && !redraw) return
        val draw = layer != null && width > 0 && height > 0
        if (!draw && !newFrame) return
        if (newFrame) black = false
        if (draw && black) return presentBlack()
        memScoped {
            if (!draw) {
                val skip = alloc<IntVar>().apply { value = 1 }
                mpv_render_context_render(c, params(PARAM_SKIP_RENDERING to skip.ptr))
                return
            }
            glBindFramebuffer(GL_FRAMEBUFFER.toUInt(), framebuffer)
            val target = alloc<mpv_opengl_fbo>()
            target.fbo = framebuffer.toInt()
            target.w = width
            target.h = height
            target.internal_format = 0
            val flip = alloc<IntVar>().apply { value = 1 }
            // mpv holds a new frame until it is due; a redraw is wanted now, with the main thread waiting.
            val wait = alloc<IntVar>().apply { value = if (redraw) 0 else 1 }
            val params = params(PARAM_OPENGL_FBO to target.ptr, PARAM_FLIP_Y to flip.ptr, PARAM_BLOCK_FOR_TARGET_TIME to wait.ptr)
            if (mpv_render_context_render(c, params) < 0) return
        }
        present()
    }

    private fun presentBlack() {
        glBindFramebuffer(GL_FRAMEBUFFER.toUInt(), framebuffer)
        glClearColor(0f, 0f, 0f, 1f)
        glClear(GL_COLOR_BUFFER_BIT.toUInt())
        present()
    }

    private fun present() {
        glBindRenderbuffer(GL_RENDERBUFFER.toUInt(), renderbuffer)
        gl.presentRenderbuffer(GL_RENDERBUFFER.toULong())
        drawn++
    }

    private fun createBuffers() = memScoped {
        val id = alloc<UIntVar>()
        glGenFramebuffers(1, id.ptr)
        framebuffer = id.value
        glGenRenderbuffers(1, id.ptr)
        renderbuffer = id.value
    }

    private fun deleteBuffers() = memScoped {
        if (framebuffer == 0u) return@memScoped
        val id = alloc<UIntVar>()
        id.value = framebuffer
        glDeleteFramebuffers(1, id.ptr)
        id.value = renderbuffer
        glDeleteRenderbuffers(1, id.ptr)
        framebuffer = 0u
        renderbuffer = 0u
    }

    /** Runs [block] with this renderer's GL context, leaving the thread without one: the queue's threads are shared. */
    private inline fun onGl(crossinline block: () -> Unit) = autoreleasepool {
        gpuUses++
        EAGLContext.setCurrentContext(gl)
        try {
            block()
        } finally {
            EAGLContext.setCurrentContext(null)
        }
    }

    private companion object {
        // mpv_render_param_type
        const val PARAM_API_TYPE = 1u
        const val PARAM_OPENGL_INIT = 2u
        const val PARAM_OPENGL_FBO = 3u
        const val PARAM_FLIP_Y = 4u
        const val PARAM_BLOCK_FOR_TARGET_TIME = 12u
        const val PARAM_SKIP_RENDERING = 13u
    }
}

/** An `mpv_render_param` array ending with the invalid (zero) one. */
private fun MemScope.params(vararg params: Pair<UInt, COpaquePointer>): CPointer<mpv_render_param> {
    val array = allocArray<mpv_render_param>(params.size + 1)
    params.forEachIndexed { i, (type, data) ->
        array[i].type = type
        array[i].data = data
    }
    array[params.size].type = 0u
    array[params.size].data = null
    return array
}

private fun onMpvUpdate(renderer: COpaquePointer?) {
    renderer?.asStableRef<MpvGlRenderer>()?.get()?.requestStep()
}

@Suppress("UNUSED_PARAMETER")
private fun glFunction(context: COpaquePointer?, name: CPointer<kotlinx.cinterop.ByteVar>?): COpaquePointer? {
    val function = CFStringCreateWithCString(null, name?.toKString() ?: return null, kCFStringEncodingUTF8)
    val id = CFStringCreateWithCString(null, "com.apple.opengles", kCFStringEncodingUTF8)
    return try {
        CFBundleGetFunctionPointerForName(CFBundleGetBundleWithIdentifier(id), function)
    } finally {
        CFRelease(function)
        CFRelease(id)
    }
}
