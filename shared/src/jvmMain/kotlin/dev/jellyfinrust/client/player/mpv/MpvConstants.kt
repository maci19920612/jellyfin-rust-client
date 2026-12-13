package dev.jellyfinrust.client.player.mpv

/** Enum values from mpv 0.36 `client.h` and `render.h`; they are stable across later versions. */
object MpvConstants {
    // mpv_format
    const val FORMAT_NONE = 0
    const val FORMAT_STRING = 1
    const val FORMAT_FLAG = 3
    const val FORMAT_INT64 = 4
    const val FORMAT_DOUBLE = 5
    const val FORMAT_NODE = 6

    // mpv_event_id
    const val EVENT_NONE = 0
    const val EVENT_SHUTDOWN = 1
    const val EVENT_LOG_MESSAGE = 2
    const val EVENT_COMMAND_REPLY = 5
    const val EVENT_START_FILE = 6
    const val EVENT_END_FILE = 7
    const val EVENT_FILE_LOADED = 8
    const val EVENT_PROPERTY_CHANGE = 22

    // mpv_end_file_reason
    const val END_FILE_REASON_EOF = 0
    const val END_FILE_REASON_STOP = 2
    const val END_FILE_REASON_QUIT = 3
    const val END_FILE_REASON_ERROR = 4

    // mpv_render_param_type
    const val RENDER_PARAM_INVALID = 0
    const val RENDER_PARAM_API_TYPE = 1
    const val RENDER_PARAM_SKIP_RENDERING = 13
    const val RENDER_PARAM_SW_SIZE = 17
    const val RENDER_PARAM_SW_FORMAT = 18
    const val RENDER_PARAM_SW_STRIDE = 19
    const val RENDER_PARAM_SW_POINTER = 20

    // mpv_render_update_flag
    const val RENDER_UPDATE_FRAME = 1L
}
