package dev.jellyfinrust.client.player.mpv

import com.sun.jna.Memory
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.lang.reflect.Proxy
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean

/**
 * An [MpvApi] without libmpv, for testing how [MpvPlayer] starts and shuts down. `mpv_wait_event`
 * returns only after [wakeupsPerEvent] calls to `mpv_wakeup`, like a slow event thread.
 */
class FakeMpvApi(private val wakeupsPerEvent: Int = 1) {
    private val wakeups = Semaphore(0)
    private val inWaitEvent = AtomicBoolean(false)

    @Volatile var destroyed = false
        private set

    @Volatile var destroyedWhileWaiting = false
        private set

    /** The properties set, in order, as "name=value". */
    val properties = java.util.concurrent.CopyOnWriteArrayList<String>()

    val api: MpvApi = Proxy.newProxyInstance(MpvApi::class.java.classLoader, arrayOf(MpvApi::class.java)) { proxy, method, args ->
        when (method.name) {
            "toString" -> "FakeMpvApi"
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args?.get(0)
            "mpv_create" -> Pointer(0x1000)
            "mpv_wait_event" -> {
                inWaitEvent.set(true)
                wakeups.acquire(wakeupsPerEvent)
                inWaitEvent.set(false)
                Memory(32).apply { clear() } // EVENT_NONE
            }
            "mpv_wakeup" -> wakeups.release()
            "mpv_terminate_destroy" -> {
                if (inWaitEvent.get()) destroyedWhileWaiting = true
                destroyed = true
                null
            }
            "mpv_render_context_create" -> {
                (args[0] as PointerByReference).value = Pointer(0x2000)
                0
            }
            "mpv_render_context_update" -> 0L
            "mpv_get_property_string" -> null
            "mpv_set_property_string" -> {
                properties += "${args[1]}=${args[2]}"
                0
            }
            "mpv_error_string" -> "fake error"
            "mpv_render_context_set_update_callback", "mpv_render_context_free", "mpv_free" -> null
            else -> 0
        }
    } as MpvApi
}
