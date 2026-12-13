package dev.jellyfinrust.client.player.mpv

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.ptr.PointerByReference

/** The parts of libmpv's C API (`client.h`, `render.h`) the player uses. Handles are `mpv_handle*`. */
@Suppress("FunctionName")
interface MpvApi : Library {
    // Core
    fun mpv_create(): Pointer?
    fun mpv_initialize(handle: Pointer): Int
    fun mpv_terminate_destroy(handle: Pointer)
    fun mpv_set_option_string(handle: Pointer, name: String, data: String): Int
    fun mpv_set_property_string(handle: Pointer, name: String, data: String): Int

    /** A string the caller frees with [mpv_free]; see [getPropertyString]. */
    fun mpv_get_property_string(handle: Pointer, name: String): Pointer?
    fun mpv_free(data: Pointer)

    /** [args] ends with `null`; JNA passes it as a NULL-terminated `char**`. */
    fun mpv_command(handle: Pointer, args: Array<String?>): Int
    fun mpv_command_string(handle: Pointer, args: String): Int

    /** Returns at once; the outcome arrives as an `EVENT_COMMAND_REPLY` carrying [replyUserdata]. */
    fun mpv_command_async(handle: Pointer, replyUserdata: Long, args: Array<String?>): Int

    // Events
    fun mpv_observe_property(handle: Pointer, replyUserdata: Long, name: String, format: Int): Int

    /** Never null: a timeout returns an event with id `EVENT_NONE`. Only one thread may call it. */
    fun mpv_wait_event(handle: Pointer, timeout: Double): Pointer
    fun mpv_wakeup(handle: Pointer)
    fun mpv_request_log_messages(handle: Pointer, minLevel: String): Int
    fun mpv_error_string(error: Int): String

    // Render API. [params] points to an array of mpv_render_param ending with RENDER_PARAM_INVALID.
    fun mpv_render_context_create(result: PointerByReference, handle: Pointer, params: Pointer): Int
    fun mpv_render_context_set_update_callback(context: Pointer, callback: MpvRenderUpdateCallback?, callbackContext: Pointer?)
    fun mpv_render_context_update(context: Pointer): Long
    fun mpv_render_context_render(context: Pointer, params: Pointer): Int
    fun mpv_render_context_free(context: Pointer)
}

/** `mpv_render_update_fn`: called on an mpv thread when a new frame is due. It must return quickly. */
fun interface MpvRenderUpdateCallback : Callback {
    fun invoke(callbackContext: Pointer?)
}

/** `mpv_event`. */
@Structure.FieldOrder("event_id", "error", "reply_userdata", "data")
class MpvEvent(pointer: Pointer) : Structure(pointer) {
    @JvmField var event_id: Int = 0
    @JvmField var error: Int = 0
    @JvmField var reply_userdata: Long = 0
    @JvmField var data: Pointer? = null

    init {
        read()
    }
}

/** `mpv_event_property`. */
@Structure.FieldOrder("name", "format", "data")
class MpvEventProperty(pointer: Pointer) : Structure(pointer) {
    @JvmField var name: String = ""
    @JvmField var format: Int = 0
    @JvmField var data: Pointer? = null

    init {
        read()
    }
}

/** `mpv_event_end_file` (only the fields this client reads; later fields were added at the end). */
@Structure.FieldOrder("reason", "error")
class MpvEventEndFile(pointer: Pointer) : Structure(pointer) {
    @JvmField var reason: Int = 0
    @JvmField var error: Int = 0

    init {
        read()
    }
}

/** `mpv_event_log_message`. */
@Structure.FieldOrder("prefix", "level", "text", "log_level")
class MpvEventLogMessage(pointer: Pointer) : Structure(pointer) {
    @JvmField var prefix: String? = null
    @JvmField var level: String? = null
    @JvmField var text: String? = null
    @JvmField var log_level: Int = 0

    init {
        read()
    }
}

/** `mpv_render_param`. Build arrays with [renderParams]. */
@Structure.FieldOrder("type", "data")
class MpvRenderParam() : Structure() {
    @JvmField var type: Int = 0
    @JvmField var data: Pointer? = null
}

/**
 * A contiguous, written `mpv_render_param` array ending with `RENDER_PARAM_INVALID`; pass
 * `[0].pointer`. Keep the array and every pointer it holds reachable while mpv uses them.
 */
fun renderParams(vararg params: Pair<Int, Pointer?>): Array<MpvRenderParam> {
    @Suppress("UNCHECKED_CAST")
    val array = MpvRenderParam().toArray(params.size + 1) as Array<MpvRenderParam>
    params.forEachIndexed { i, (type, data) ->
        array[i].type = type
        array[i].data = data
    }
    array[params.size].type = MpvConstants.RENDER_PARAM_INVALID
    array[params.size].data = null
    array.forEach { it.write() }
    return array
}

/** A NUL-terminated UTF-8 copy of [value] in native memory. */
fun nativeString(value: String): Memory {
    val bytes = value.encodeToByteArray()
    return Memory(bytes.size + 1L).apply {
        write(0, bytes, 0, bytes.size)
        setByte(bytes.size.toLong(), 0)
    }
}

/** Reads a property as a string and frees mpv's copy; null when the property is unavailable. */
fun MpvApi.getPropertyString(handle: Pointer, name: String): String? {
    val value = mpv_get_property_string(handle, name) ?: return null
    return try {
        value.getString(0, "UTF-8")
    } finally {
        mpv_free(value)
    }
}
