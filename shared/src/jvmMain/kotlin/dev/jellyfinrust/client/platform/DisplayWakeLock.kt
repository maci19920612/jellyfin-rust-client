package dev.jellyfinrust.client.platform

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary
import dev.jellyfinrust.client.AppInfo
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Desktop operating system family used to select the display wake-lock backend. */
internal enum class DesktopOs { MacOs, Windows, Linux }

internal fun detectDesktopOs(osName: String): DesktopOs = when {
    osName.startsWith("Mac", ignoreCase = true) || osName.startsWith("Darwin", ignoreCase = true) -> DesktopOs.MacOs
    osName.startsWith("Windows", ignoreCase = true) -> DesktopOs.Windows
    else -> DesktopOs.Linux
}

/**
 * Platform-specific handle that asks the OS to keep the display on. Implementations are invoked
 * serially on a single background thread by [SerialDisplayWakeLock] (required on Windows, where
 * `SetThreadExecutionState` is per-thread, and avoids blocking the UI thread everywhere).
 */
internal interface DisplayWakeLock {
    /** Acquires the wake lock. Returns `true` if held, `false` if unavailable or failed. */
    fun acquire(): Boolean

    /** Releases a previously acquired wake lock. */
    fun release()
}

/**
 * Idempotent transition guard around a [DisplayWakeLock]: acquires only on `false -> true` and
 * releases only on `true -> false` after a successful acquire. Safe against backend exceptions.
 */
internal class DisplayWakeLockController(private val backend: DisplayWakeLock) {
    private var held = false

    @Synchronized
    fun setActive(active: Boolean) {
        if (active == held) return
        if (active) {
            held = try {
                backend.acquire()
            } catch (_: Throwable) {
                false
            }
        } else {
            held = false
            try {
                backend.release()
            } catch (_: Throwable) {
                // Best effort: the OS releases the lock when the process exits.
            }
        }
    }

    @Synchronized
    fun isHeld(): Boolean = held
}

/**
 * Serializes all [DisplayWakeLockController] transitions onto a single daemon thread so UI calls
 * never block, transitions stay strictly ordered, and thread-affine OS APIs (Windows
 * `SetThreadExecutionState`) always run on the same thread.
 */
internal class SerialDisplayWakeLock(
    private val controller: DisplayWakeLockController,
) {
    private val lock = Any()
    private var closed = false
    private val executor = createExecutor()

    fun setActive(active: Boolean) {
        synchronized(lock) {
            if (closed) return
            val exec = executor
            try {
                exec.execute { controller.setActive(active) }
            } catch (_: RejectedExecutionException) {
                // Shutting down.
            }
        }
    }

    /**
     * Releases any active lock on the worker thread and stops the executor, waiting briefly so
     * graceful shutdown releases explicitly instead of relying on process teardown.
     */
    fun close(timeoutMs: Long = CLOSE_TIMEOUT_MS) {
        val exec = synchronized(lock) {
            if (closed) return
            closed = true
            executor
        }
        try {
            exec.execute { controller.setActive(false) }
        } catch (_: RejectedExecutionException) {
            // Already shutting down.
        }
        exec.shutdown()
        try {
            exec.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun createExecutor() = Executors.newSingleThreadExecutor { task ->
        Thread(task, "display-wake-lock").apply { isDaemon = true }
    }

    private companion object {
        const val CLOSE_TIMEOUT_MS = 1_000L
    }
}

internal fun createDisplayWakeLock(osName: String = System.getProperty("os.name")): DisplayWakeLock =
    when (detectDesktopOs(osName)) {
        DesktopOs.MacOs -> MacOsDisplayWakeLock()
        DesktopOs.Windows -> WindowsDisplayWakeLock()
        DesktopOs.Linux -> LinuxDisplayWakeLock()
    }

private const val WAKE_LOCK_REASON = "Video playback"

// ---- macOS: IOKit IOPMAssertion ----

internal interface MacIoKit : Library {
    @Suppress("FunctionName")
    fun IOPMAssertionCreateWithName(
        assertionType: Pointer,
        assertionLevel: Int,
        assertionName: Pointer,
        assertionId: IntByReference,
    ): Int

    @Suppress("FunctionName")
    fun IOPMAssertionRelease(assertionId: Int): Int
}

internal interface MacCoreFoundation : Library {
    @Suppress("FunctionName")
    fun CFStringCreateWithCString(alloc: Pointer?, cStr: String, encoding: Int): Pointer?

    @Suppress("FunctionName")
    fun CFRelease(cf: Pointer)
}

/**
 * macOS wake lock backed by `IOPMAssertionCreateWithName` with `PreventUserIdleDisplaySleep`.
 * The kernel automatically releases the assertion if the process exits or crashes.
 */
internal class MacOsDisplayWakeLock(
    ioKitProvider: () -> MacIoKit = { Native.load("IOKit", MacIoKit::class.java) },
    cfProvider: () -> MacCoreFoundation = {
        Native.load("CoreFoundation", MacCoreFoundation::class.java, mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"))
    },
) : DisplayWakeLock {
    private val libraries: Pair<MacIoKit, MacCoreFoundation>? by lazy {
        try {
            ioKitProvider() to cfProvider()
        } catch (_: UnsatisfiedLinkError) {
            null
        }
    }
    private var assertionId: Int? = null

    override fun acquire(): Boolean {
        val (ioKit, cf) = libraries ?: return false
        val typeRef = cf.CFStringCreateWithCString(null, ASSERTION_TYPE_DISPLAY_SLEEP, CF_STRING_ENCODING_UTF8) ?: return false
        val nameRef = cf.CFStringCreateWithCString(null, WAKE_LOCK_REASON, CF_STRING_ENCODING_UTF8)
        if (nameRef == null) {
            cf.CFRelease(typeRef)
            return false
        }
        return try {
            val idRef = IntByReference(0)
            val result = ioKit.IOPMAssertionCreateWithName(typeRef, IOPM_ASSERTION_LEVEL_ON, nameRef, idRef)
            if (result == IO_RETURN_SUCCESS) {
                assertionId = idRef.value
                true
            } else {
                false
            }
        } finally {
            cf.CFRelease(nameRef)
            cf.CFRelease(typeRef)
        }
    }

    override fun release() {
        val id = assertionId ?: return
        assertionId = null
        val (ioKit, _) = libraries ?: return
        ioKit.IOPMAssertionRelease(id)
    }

    internal companion object {
        const val ASSERTION_TYPE_DISPLAY_SLEEP = "PreventUserIdleDisplaySleep"
        const val IOPM_ASSERTION_LEVEL_ON = 255
        const val IO_RETURN_SUCCESS = 0
        const val CF_STRING_ENCODING_UTF8 = 0x08000100
    }
}

// ---- Windows: Kernel32 SetThreadExecutionState ----

internal interface WinKernel32 : StdCallLibrary {
    @Suppress("FunctionName")
    fun SetThreadExecutionState(esFlags: Int): Int
}

/**
 * Windows wake lock backed by `SetThreadExecutionState`. Must always be called from the same
 * thread (guaranteed by [SerialDisplayWakeLock]). Windows clears the state automatically if the
 * thread or process exits or crashes.
 */
internal class WindowsDisplayWakeLock(
    kernel32Provider: () -> WinKernel32 = { Native.load("kernel32", WinKernel32::class.java) },
) : DisplayWakeLock {
    private val kernel32: WinKernel32? by lazy {
        try {
            kernel32Provider()
        } catch (_: UnsatisfiedLinkError) {
            null
        }
    }

    override fun acquire(): Boolean {
        val api = kernel32 ?: return false
        return api.SetThreadExecutionState(ES_CONTINUOUS or ES_SYSTEM_REQUIRED or ES_DISPLAY_REQUIRED) != 0
    }

    override fun release() {
        val api = kernel32 ?: return
        api.SetThreadExecutionState(ES_CONTINUOUS)
    }

    internal companion object {
        const val ES_CONTINUOUS = 0x80000000.toInt()
        const val ES_SYSTEM_REQUIRED = 0x00000001
        const val ES_DISPLAY_REQUIRED = 0x00000002
    }
}

// ---- Linux: D-Bus (org.freedesktop.portal.Inhibit, fallback org.freedesktop.ScreenSaver) ----

internal interface LibDBus : Library {
    fun dbus_error_init(error: Pointer)
    fun dbus_error_is_set(error: Pointer): Int
    fun dbus_error_free(error: Pointer)
    fun dbus_bus_get_private(type: Int, error: Pointer): Pointer?
    fun dbus_connection_set_exit_on_disconnect(connection: Pointer, exitOnDisconnect: Int)
    fun dbus_connection_close(connection: Pointer)
    fun dbus_connection_unref(connection: Pointer)
    fun dbus_message_new_method_call(destination: String, path: String, iface: String, method: String): Pointer?
    fun dbus_message_unref(message: Pointer)
    fun dbus_message_iter_init_append(message: Pointer, iter: Pointer)
    fun dbus_message_iter_append_basic(iter: Pointer, type: Int, value: Pointer): Int
    fun dbus_message_iter_open_container(iter: Pointer, type: Int, containedSignature: String?, sub: Pointer): Int
    fun dbus_message_iter_close_container(iter: Pointer, sub: Pointer): Int
    fun dbus_message_iter_init(message: Pointer, iter: Pointer): Int
    fun dbus_message_iter_get_arg_type(iter: Pointer): Int
    fun dbus_message_iter_get_basic(iter: Pointer, value: Pointer)
    fun dbus_connection_send_with_reply_and_block(
        connection: Pointer,
        message: Pointer,
        timeoutMs: Int,
        error: Pointer,
    ): Pointer?
}

/**
 * Best-effort Linux wake lock over a private D-Bus session connection. Tries
 * `org.freedesktop.portal.Inhibit` first, then falls back to `org.freedesktop.ScreenSaver`.
 * Does nothing (without error) when `libdbus-1`, a session bus, or both interfaces are absent.
 *
 * Because the lock lives on a private D-Bus connection, the bus automatically drops the inhibit if
 * the process exits or crashes.
 */
internal class LinuxDisplayWakeLock(
    dbusProvider: () -> LibDBus = ::loadLibDBus,
    private val hasSessionBus: () -> Boolean = ::defaultHasSessionBus,
) : DisplayWakeLock {
    private val dbus: LibDBus? by lazy {
        try {
            dbusProvider()
        } catch (_: UnsatisfiedLinkError) {
            null
        }
    }
    private var held: HeldInhibit? = null
    private val tokenCounter = AtomicInteger(0)

    override fun acquire(): Boolean {
        if (!hasSessionBus()) return false
        val api = dbus ?: return false
        val conn = openPrivateSessionBus(api) ?: return false
        try {
            val portalPath = tryPortalInhibit(api, conn)
            if (portalPath != null) {
                held = HeldInhibit.Portal(conn, portalPath)
                return true
            }
            val cookie = tryScreenSaverInhibit(api, conn)
            if (cookie != null) {
                held = HeldInhibit.ScreenSaver(conn, cookie)
                return true
            }
        } catch (_: Throwable) {
            // Fall through to close connection cleanly.
        }
        closeConnection(api, conn)
        return false
    }

    override fun release() {
        val current = held ?: return
        held = null
        val api = dbus ?: return
        try {
            when (current) {
                is HeldInhibit.Portal -> releasePortalInhibit(api, current.connection, current.requestPath)
                is HeldInhibit.ScreenSaver -> releaseScreenSaverInhibit(api, current.connection, current.cookie)
            }
        } finally {
            closeConnection(api, current.connection)
        }
    }

    private sealed class HeldInhibit(val connection: Pointer) {
        class Portal(connection: Pointer, val requestPath: String) : HeldInhibit(connection)
        class ScreenSaver(connection: Pointer, val cookie: Int) : HeldInhibit(connection)
    }

    private fun openPrivateSessionBus(api: LibDBus): Pointer? {
        val error = Memory(ERROR_STRUCT_BYTES)
        error.clear()
        api.dbus_error_init(error)
        return try {
            val conn = api.dbus_bus_get_private(DBUS_BUS_SESSION, error)
            if (conn == null || api.dbus_error_is_set(error) != 0) {
                conn?.let { closeConnection(api, it) }
                null
            } else {
                // Never let a bus disconnect terminate the JVM.
                api.dbus_connection_set_exit_on_disconnect(conn, 0)
                conn
            }
        } finally {
            api.dbus_error_free(error)
        }
    }

    private fun closeConnection(api: LibDBus, conn: Pointer) {
        api.dbus_connection_close(conn)
        api.dbus_connection_unref(conn)
    }

    private fun tryPortalInhibit(api: LibDBus, conn: Pointer): String? {
        val msg = api.dbus_message_new_method_call(
            PORTAL_DESTINATION,
            PORTAL_PATH,
            PORTAL_INHIBIT_INTERFACE,
            "Inhibit",
        ) ?: return null
        val error = Memory(ERROR_STRUCT_BYTES)
        error.clear()
        api.dbus_error_init(error)
        var reply: Pointer? = null
        return try {
            val keepAlive = mutableListOf<Memory>()
            val iter = Memory(ITER_STRUCT_BYTES)
            iter.clear()
            api.dbus_message_iter_init_append(msg, iter)
            if (!appendString(api, iter, "", keepAlive)) return null
            if (!appendUInt32(api, iter, PORTAL_FLAG_SUSPEND or PORTAL_FLAG_IDLE)) return null

            val dictIter = Memory(ITER_STRUCT_BYTES)
            dictIter.clear()
            if (api.dbus_message_iter_open_container(iter, DBUS_TYPE_ARRAY, "{sv}", dictIter) == 0) return null
            if (!appendStringDictEntry(api, dictIter, "reason", WAKE_LOCK_REASON, keepAlive)) return null
            if (!appendStringDictEntry(api, dictIter, "handle_token", "jfr_${tokenCounter.incrementAndGet()}", keepAlive)) return null
            if (api.dbus_message_iter_close_container(iter, dictIter) == 0) return null

            reply = api.dbus_connection_send_with_reply_and_block(conn, msg, CALL_TIMEOUT_MS, error)
            if (reply == null || api.dbus_error_is_set(error) != 0) return null
            readFirstString(api, reply, DBUS_TYPE_OBJECT_PATH)?.takeIf { it.startsWith("/") }
        } finally {
            reply?.let { api.dbus_message_unref(it) }
            api.dbus_error_free(error)
            api.dbus_message_unref(msg)
        }
    }

    private fun releasePortalInhibit(api: LibDBus, conn: Pointer, requestPath: String) {
        val msg = api.dbus_message_new_method_call(
            PORTAL_DESTINATION,
            requestPath,
            PORTAL_REQUEST_INTERFACE,
            "Close",
        ) ?: return
        val error = Memory(ERROR_STRUCT_BYTES)
        error.clear()
        api.dbus_error_init(error)
        var reply: Pointer? = null
        try {
            reply = api.dbus_connection_send_with_reply_and_block(conn, msg, CALL_TIMEOUT_MS, error)
        } finally {
            reply?.let { api.dbus_message_unref(it) }
            api.dbus_error_free(error)
            api.dbus_message_unref(msg)
        }
    }

    private fun tryScreenSaverInhibit(api: LibDBus, conn: Pointer): Int? {
        val msg = api.dbus_message_new_method_call(
            SCREENSAVER_DESTINATION,
            SCREENSAVER_PATH,
            SCREENSAVER_INTERFACE,
            "Inhibit",
        ) ?: return null
        val error = Memory(ERROR_STRUCT_BYTES)
        error.clear()
        api.dbus_error_init(error)
        var reply: Pointer? = null
        return try {
            val keepAlive = mutableListOf<Memory>()
            val iter = Memory(ITER_STRUCT_BYTES)
            iter.clear()
            api.dbus_message_iter_init_append(msg, iter)
            if (!appendString(api, iter, AppInfo.NAME, keepAlive)) return null
            if (!appendString(api, iter, WAKE_LOCK_REASON, keepAlive)) return null

            reply = api.dbus_connection_send_with_reply_and_block(conn, msg, CALL_TIMEOUT_MS, error)
            if (reply == null || api.dbus_error_is_set(error) != 0) return null
            readFirstUInt32(api, reply)
        } finally {
            reply?.let { api.dbus_message_unref(it) }
            api.dbus_error_free(error)
            api.dbus_message_unref(msg)
        }
    }

    private fun releaseScreenSaverInhibit(api: LibDBus, conn: Pointer, cookie: Int) {
        val msg = api.dbus_message_new_method_call(
            SCREENSAVER_DESTINATION,
            SCREENSAVER_PATH,
            SCREENSAVER_INTERFACE,
            "UnInhibit",
        ) ?: return
        val error = Memory(ERROR_STRUCT_BYTES)
        error.clear()
        api.dbus_error_init(error)
        var reply: Pointer? = null
        try {
            val iter = Memory(ITER_STRUCT_BYTES)
            iter.clear()
            api.dbus_message_iter_init_append(msg, iter)
            if (!appendUInt32(api, iter, cookie)) return
            reply = api.dbus_connection_send_with_reply_and_block(conn, msg, CALL_TIMEOUT_MS, error)
        } finally {
            reply?.let { api.dbus_message_unref(it) }
            api.dbus_error_free(error)
            api.dbus_message_unref(msg)
        }
    }

    private fun appendString(api: LibDBus, iter: Pointer, value: String, keepAlive: MutableList<Memory>): Boolean {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val cStr = Memory((bytes.size + 1).toLong())
        if (bytes.isNotEmpty()) cStr.write(0, bytes, 0, bytes.size)
        cStr.setByte(bytes.size.toLong(), 0)
        keepAlive += cStr
        // libdbus expects `const char **` for string arguments.
        val ptrRef = PointerByReference(cStr)
        return api.dbus_message_iter_append_basic(iter, DBUS_TYPE_STRING, ptrRef.pointer) != 0
    }

    private fun appendUInt32(api: LibDBus, iter: Pointer, value: Int): Boolean {
        val intRef = IntByReference(value)
        return api.dbus_message_iter_append_basic(iter, DBUS_TYPE_UINT32, intRef.pointer) != 0
    }

    private fun appendStringDictEntry(
        api: LibDBus,
        dictIter: Pointer,
        key: String,
        value: String,
        keepAlive: MutableList<Memory>,
    ): Boolean {
        val entryIter = Memory(ITER_STRUCT_BYTES)
        entryIter.clear()
        if (api.dbus_message_iter_open_container(dictIter, DBUS_TYPE_DICT_ENTRY, null, entryIter) == 0) return false
        if (!appendString(api, entryIter, key, keepAlive)) return false
        val variantIter = Memory(ITER_STRUCT_BYTES)
        variantIter.clear()
        if (api.dbus_message_iter_open_container(entryIter, DBUS_TYPE_VARIANT, "s", variantIter) == 0) return false
        if (!appendString(api, variantIter, value, keepAlive)) return false
        if (api.dbus_message_iter_close_container(entryIter, variantIter) == 0) return false
        return api.dbus_message_iter_close_container(dictIter, entryIter) != 0
    }

    private fun readFirstString(api: LibDBus, message: Pointer, expectedType: Int): String? {
        val iter = Memory(ITER_STRUCT_BYTES)
        iter.clear()
        if (api.dbus_message_iter_init(message, iter) == 0) return null
        if (api.dbus_message_iter_get_arg_type(iter) != expectedType) return null
        val ptrRef = PointerByReference()
        api.dbus_message_iter_get_basic(iter, ptrRef.pointer)
        return ptrRef.value?.getString(0, "UTF-8")
    }

    private fun readFirstUInt32(api: LibDBus, message: Pointer): Int? {
        val iter = Memory(ITER_STRUCT_BYTES)
        iter.clear()
        if (api.dbus_message_iter_init(message, iter) == 0) return null
        if (api.dbus_message_iter_get_arg_type(iter) != DBUS_TYPE_UINT32) return null
        val intRef = IntByReference()
        api.dbus_message_iter_get_basic(iter, intRef.pointer)
        return intRef.value
    }

    internal companion object {
        const val DBUS_BUS_SESSION = 0
        const val DBUS_TYPE_UINT32 = 'u'.code
        const val DBUS_TYPE_STRING = 's'.code
        const val DBUS_TYPE_OBJECT_PATH = 'o'.code
        const val DBUS_TYPE_VARIANT = 'v'.code
        const val DBUS_TYPE_ARRAY = 'a'.code
        const val DBUS_TYPE_DICT_ENTRY = 'e'.code

        // Over-allocated opaque buffers for DBusError (32B on LP64) and DBusMessageIter (72B on LP64).
        private const val ERROR_STRUCT_BYTES = 64L
        private const val ITER_STRUCT_BYTES = 128L
        private const val CALL_TIMEOUT_MS = 2_000

        const val PORTAL_DESTINATION = "org.freedesktop.portal.Desktop"
        const val PORTAL_PATH = "/org/freedesktop/portal/desktop"
        const val PORTAL_INHIBIT_INTERFACE = "org.freedesktop.portal.Inhibit"
        const val PORTAL_REQUEST_INTERFACE = "org.freedesktop.portal.Request"
        const val PORTAL_FLAG_SUSPEND = 4
        const val PORTAL_FLAG_IDLE = 8

        const val SCREENSAVER_DESTINATION = "org.freedesktop.ScreenSaver"
        const val SCREENSAVER_PATH = "/org/freedesktop/ScreenSaver"
        const val SCREENSAVER_INTERFACE = "org.freedesktop.ScreenSaver"

        private fun loadLibDBus(): LibDBus = try {
            Native.load("libdbus-1.so.3", LibDBus::class.java)
        } catch (_: UnsatisfiedLinkError) {
            Native.load("dbus-1", LibDBus::class.java)
        }

        private fun defaultHasSessionBus(): Boolean {
            if (!System.getenv("DBUS_SESSION_BUS_ADDRESS").isNullOrBlank()) return true
            val runtimeDir = System.getenv("XDG_RUNTIME_DIR")?.takeIf { it.isNotBlank() } ?: return false
            return File(runtimeDir, "bus").exists()
        }
    }
}
