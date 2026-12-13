package dev.jellyfinrust.client.player.mpv

import com.sun.jna.Memory
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.lang.ref.Reference
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** Loads the staged libmpv, plays the test clip, and renders one frame through the software render API. */
class MpvSmokeTest {
    @Test
    fun rendersAFrameOfTheClip() {
        val api = MpvLibraryLoader.load(listOf(MpvTestSupport.libraryDirOrSkip()))
        val handle = assertNotNull(api.mpv_create(), "mpv_create failed")
        try {
            for ((name, value) in listOf("vo" to "libmpv", "ao" to "null", "config" to "no", "terminal" to "no", "pause" to "yes")) {
                assertEquals(0, api.mpv_set_option_string(handle, name, value), "option $name")
            }
            assertEquals(0, api.mpv_initialize(handle))

            val apiType = nativeString("sw")
            val contextRef = PointerByReference()
            val createParams = renderParams(MpvConstants.RENDER_PARAM_API_TYPE to apiType)
            assertEquals(0, api.mpv_render_context_create(contextRef, handle, createParams[0].pointer))
            val context = contextRef.value
            val updates = Semaphore(0)
            val callback = MpvRenderUpdateCallback { updates.release() }
            api.mpv_render_context_set_update_callback(context, callback, null)
            try {
                assertEquals(0, api.mpv_command(handle, arrayOf("loadfile", MpvTestSupport.clipPath, null)))
                awaitEvent(api, handle, MpvConstants.EVENT_FILE_LOADED, timeoutMs = 5_000)
                awaitFrame(api, context, updates, timeoutMs = 5_000)

                val width = 64
                val height = 36
                val stride = align64(width * 4)
                assertEquals(256, stride)
                val buffer = AlignedMemory(stride.toLong() * height)
                assertEquals(0L, Pointer.nativeValue(buffer.pointer) % 64, "buffer is 64-byte aligned")
                val size = Memory(8).apply { setInt(0, width); setInt(4, height) }
                val stridePointer = Memory(8).apply { setLong(0, stride.toLong()) }
                val params = renderParams(
                    MpvConstants.RENDER_PARAM_SW_SIZE to size,
                    MpvConstants.RENDER_PARAM_SW_FORMAT to nativeString("bgr0"),
                    MpvConstants.RENDER_PARAM_SW_STRIDE to stridePointer,
                    MpvConstants.RENDER_PARAM_SW_POINTER to buffer.pointer,
                )
                assertEquals(0, api.mpv_render_context_render(context, params[0].pointer))

                val pixels = buffer.pointer.getByteArray(0, stride * height)
                val colour = pixels.indices.filter { it % 4 != 3 }.any { pixels[it] != 0.toByte() }
                assertTrue(colour, "the frame isn't all black")
                val duration = assertNotNull(api.getPropertyString(handle, "duration")).toDouble()
                assertEquals(2.0, duration, 0.1)
                Reference.reachabilityFence(callback) // mpv holds it until the context is freed
            } finally {
                api.mpv_render_context_free(context)
            }
        } finally {
            api.mpv_terminate_destroy(handle)
        }
    }

    private fun awaitEvent(api: MpvApi, handle: Pointer, eventId: Int, timeoutMs: Long) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val event = MpvEvent(api.mpv_wait_event(handle, 0.25))
            if (event.event_id == eventId) return
            if (event.event_id == MpvConstants.EVENT_END_FILE) {
                fail("the clip ended early: ${MpvEventEndFile(event.data!!).reason}")
            }
        }
        fail("no event $eventId within $timeoutMs ms")
    }

    private fun awaitFrame(api: MpvApi, context: Pointer, updates: Semaphore, timeoutMs: Long) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            updates.tryAcquire(100, TimeUnit.MILLISECONDS)
            if (api.mpv_render_context_update(context) and MpvConstants.RENDER_UPDATE_FRAME != 0L) return
        }
        fail("no frame within $timeoutMs ms")
    }
}
