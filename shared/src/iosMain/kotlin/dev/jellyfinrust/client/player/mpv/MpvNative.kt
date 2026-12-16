@file:OptIn(ExperimentalForeignApi::class)

package dev.jellyfinrust.client.player.mpv

import dev.jellyfinrust.client.player.mpv.native.mpv_error_string
import dev.jellyfinrust.client.player.mpv.native.mpv_free
import dev.jellyfinrust.client.player.mpv.native.mpv_get_property_string
import cnames.structs.mpv_handle
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.cstr
import kotlinx.cinterop.get
import kotlinx.cinterop.set
import kotlinx.cinterop.toKString
import platform.Foundation.NSLog

/** [args] as the NULL-terminated `char**` mpv's commands take, valid inside this scope. */
internal fun MemScope.cArgs(args: List<String>): CPointer<CPointerVar<ByteVar>> {
    val array = allocArray<CPointerVar<ByteVar>>(args.size + 1)
    args.forEachIndexed { i, arg -> array[i] = arg.cstr.getPointer(this) }
    array[args.size] = null
    return array
}

/** Reads a property as a string and frees mpv's copy; null when the property is unavailable. */
internal fun CPointer<mpv_handle>.property(name: String): String? {
    val value = mpv_get_property_string(this, name) ?: return null
    return try {
        value.toKString()
    } finally {
        mpv_free(value)
    }
}

internal fun mpvError(code: Int): String = mpv_error_string(code)?.toKString() ?: "error $code"

/** mpv's messages may quote a URL with its ApiKey, which is hidden. */
internal fun mpvLog(message: String) {
    // The text goes in as the format itself (Kotlin strings don't pass as varargs), so its percent signs are escaped.
    NSLog("mpv: " + withoutTokens(message).replace("%", "%%"))
}
