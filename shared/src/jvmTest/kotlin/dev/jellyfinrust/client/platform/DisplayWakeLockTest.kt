package dev.jellyfinrust.client.platform

import com.sun.jna.Memory
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

class DisplayWakeLockTest {
    @Test
    fun detectsDesktopOsFamilies() {
        assertEquals(DesktopOs.MacOs, detectDesktopOs("Mac OS X"))
        assertEquals(DesktopOs.MacOs, detectDesktopOs("Darwin"))
        assertEquals(DesktopOs.Windows, detectDesktopOs("Windows 11"))
        assertEquals(DesktopOs.Windows, detectDesktopOs("windows 10"))
        assertEquals(DesktopOs.Linux, detectDesktopOs("Linux"))
        assertEquals(DesktopOs.Linux, detectDesktopOs("FreeBSD"))
    }

    @Test
    fun controllerTransitionsAreIdempotentAndGuarded() {
        val events = mutableListOf<String>()
        var acquireResult = true
        val backend = object : DisplayWakeLock {
            override fun acquire(): Boolean {
                events += "acquire"
                return acquireResult
            }

            override fun release() {
                events += "release"
            }
        }
        val controller = DisplayWakeLockController(backend)

        assertFalse(controller.isHeld())
        controller.setActive(false)
        assertEquals(emptyList(), events)

        controller.setActive(true)
        assertTrue(controller.isHeld())
        controller.setActive(true)
        assertEquals(listOf("acquire"), events)

        controller.setActive(false)
        assertFalse(controller.isHeld())
        controller.setActive(false)
        assertEquals(listOf("acquire", "release"), events)

        // Failed acquire does not mark held and allows a later retry.
        acquireResult = false
        controller.setActive(true)
        assertFalse(controller.isHeld())
        controller.setActive(false)
        assertEquals(listOf("acquire", "release", "acquire"), events)

        acquireResult = true
        controller.setActive(true)
        assertTrue(controller.isHeld())
        controller.setActive(false)
        assertEquals(listOf("acquire", "release", "acquire", "acquire", "release"), events)
    }

    @Test
    fun controllerSurvivesBackendExceptions() {
        var throwOnAcquire = true
        var throwOnRelease = false
        val events = mutableListOf<String>()
        val backend = object : DisplayWakeLock {
            override fun acquire(): Boolean {
                events += "acquire"
                if (throwOnAcquire) error("acquire boom")
                return true
            }

            override fun release() {
                events += "release"
                if (throwOnRelease) error("release boom")
            }
        }
        val controller = DisplayWakeLockController(backend)

        controller.setActive(true)
        assertFalse(controller.isHeld())

        throwOnAcquire = false
        throwOnRelease = true
        controller.setActive(true)
        assertTrue(controller.isHeld())

        controller.setActive(false)
        assertFalse(controller.isHeld())
        assertEquals(listOf("acquire", "acquire", "release"), events)
    }

    @Test
    fun serialWakeLockUsesSingleBackgroundThreadInOrderAndReleasesOnClose() {
        val callerThread = Thread.currentThread()
        val threads = CopyOnWriteArrayList<Thread>()
        val events = CopyOnWriteArrayList<String>()
        val firstAcquire = CountDownLatch(1)
        val backend = object : DisplayWakeLock {
            override fun acquire(): Boolean {
                threads += Thread.currentThread()
                events += "acquire"
                firstAcquire.countDown()
                return true
            }

            override fun release() {
                threads += Thread.currentThread()
                events += "release"
            }
        }
        val serial = SerialDisplayWakeLock(DisplayWakeLockController(backend))

        serial.setActive(true)
        assertTrue(firstAcquire.await(2, TimeUnit.SECONDS))
        serial.setActive(true)
        serial.setActive(false)
        serial.setActive(true)
        serial.close()
        // Calling close twice and setActive after close are safe no-ops.
        serial.close()
        serial.setActive(true)

        assertEquals(listOf("acquire", "release", "acquire", "release"), events.toList())
        assertEquals(1, threads.distinct().size)
        assertTrue(threads.first() !== callerThread)
    }

    @Test
    fun macOsBackendCreatesAndReleasesAssertionAndFreesCfStrings() {
        val typePtr = Pointer.createConstant(0x1111L)
        val namePtr = Pointer.createConstant(0x2222L)
        val cfStrings = mutableListOf<Triple<String, Int, Pointer>>()
        val cfReleased = mutableListOf<Pointer>()
        val created = mutableListOf<Triple<Pointer, Int, Pointer>>()
        val releasedIds = mutableListOf<Int>()
        var createResult = MacOsDisplayWakeLock.IO_RETURN_SUCCESS

        val ioKit = object : MacIoKit {
            override fun IOPMAssertionCreateWithName(
                assertionType: Pointer,
                assertionLevel: Int,
                assertionName: Pointer,
                assertionId: IntByReference,
            ): Int {
                created += Triple(assertionType, assertionLevel, assertionName)
                if (createResult == MacOsDisplayWakeLock.IO_RETURN_SUCCESS) assertionId.value = 42
                return createResult
            }

            override fun IOPMAssertionRelease(assertionId: Int): Int {
                releasedIds += assertionId
                return MacOsDisplayWakeLock.IO_RETURN_SUCCESS
            }
        }
        val cf = object : MacCoreFoundation {
            override fun CFStringCreateWithCString(alloc: Pointer?, cStr: String, encoding: Int): Pointer {
                val ptr = if (cStr == MacOsDisplayWakeLock.ASSERTION_TYPE_DISPLAY_SLEEP) typePtr else namePtr
                cfStrings += Triple(cStr, encoding, ptr)
                return ptr
            }

            override fun CFRelease(cf: Pointer) {
                cfReleased += cf
            }
        }

        val wakeLock = MacOsDisplayWakeLock(ioKitProvider = { ioKit }, cfProvider = { cf })
        assertTrue(wakeLock.acquire())
        assertEquals(
            listOf(
                Triple(MacOsDisplayWakeLock.ASSERTION_TYPE_DISPLAY_SLEEP, MacOsDisplayWakeLock.CF_STRING_ENCODING_UTF8, typePtr),
                Triple("Video playback", MacOsDisplayWakeLock.CF_STRING_ENCODING_UTF8, namePtr),
            ),
            cfStrings,
        )
        assertEquals(listOf(Triple(typePtr, MacOsDisplayWakeLock.IOPM_ASSERTION_LEVEL_ON, namePtr)), created)
        assertEquals(listOf(namePtr, typePtr), cfReleased)

        wakeLock.release()
        wakeLock.release()
        assertEquals(listOf(42), releasedIds)

        // Failure still frees both CFStrings and records no assertion ID.
        cfReleased.clear()
        createResult = -1
        assertFalse(wakeLock.acquire())
        assertEquals(listOf(namePtr, typePtr), cfReleased)
        wakeLock.release()
        assertEquals(listOf(42), releasedIds)
    }

    @Test
    fun macOsBackendHandlesMissingNativeLibrary() {
        val wakeLock = MacOsDisplayWakeLock(ioKitProvider = { throw UnsatisfiedLinkError("missing") })
        assertFalse(wakeLock.acquire())
        wakeLock.release()
    }

    @Test
    fun windowsBackendSetsAndClearsExecutionStateFlags() {
        val calls = mutableListOf<Int>()
        var returnValue = WindowsDisplayWakeLock.ES_CONTINUOUS
        val kernel32 = object : WinKernel32 {
            override fun SetThreadExecutionState(esFlags: Int): Int {
                calls += esFlags
                return returnValue
            }
        }
        val wakeLock = WindowsDisplayWakeLock(kernel32Provider = { kernel32 })
        assertTrue(wakeLock.acquire())
        assertEquals(
            listOf(
                WindowsDisplayWakeLock.ES_CONTINUOUS or
                    WindowsDisplayWakeLock.ES_SYSTEM_REQUIRED or
                    WindowsDisplayWakeLock.ES_DISPLAY_REQUIRED,
            ),
            calls,
        )

        wakeLock.release()
        assertEquals(WindowsDisplayWakeLock.ES_CONTINUOUS, calls.last())

        returnValue = 0
        assertFalse(wakeLock.acquire())
    }

    @Test
    fun windowsBackendHandlesMissingNativeLibrary() {
        val wakeLock = WindowsDisplayWakeLock(kernel32Provider = { throw UnsatisfiedLinkError("missing") })
        assertFalse(wakeLock.acquire())
        wakeLock.release()
    }

    @Test
    fun linuxBackendSkipsWhenNoSessionBusOrLibrary() {
        var loaded = false
        val noBus = LinuxDisplayWakeLock(
            dbusProvider = {
                loaded = true
                error("should not load")
            },
            hasSessionBus = { false },
        )
        assertFalse(noBus.acquire())
        assertFalse(loaded)

        val missingLib = LinuxDisplayWakeLock(
            dbusProvider = { throw UnsatisfiedLinkError("libdbus missing") },
            hasSessionBus = { true },
        )
        assertFalse(missingLib.acquire())
        missingLib.release()
    }

    @Test
    fun linuxBackendUsesPortalAndReleasesCleanly() {
        val fake = FakeLibDBus(portalPath = "/org/freedesktop/portal/desktop/request/1_1/jfr_1", screenSaverCookie = 99)
        val wakeLock = LinuxDisplayWakeLock(dbusProvider = { fake }, hasSessionBus = { true })

        assertTrue(wakeLock.acquire())
        assertEquals(listOf(0), fake.exitOnDisconnectValues)
        assertEquals(listOf("org.freedesktop.portal.Inhibit.Inhibit"), fake.methodCalls)
        assertEquals(0, fake.closedConnections)

        wakeLock.release()
        assertEquals(
            listOf("org.freedesktop.portal.Inhibit.Inhibit", "org.freedesktop.portal.Request.Close"),
            fake.methodCalls,
        )
        assertEquals(1, fake.closedConnections)
        assertEquals(1, fake.unrefConnections)
        assertEquals(fake.createdMessages, fake.unrefMessages)
    }

    @Test
    fun linuxBackendFallsBackToScreenSaverWhenPortalUnavailable() {
        val fake = FakeLibDBus(portalPath = null, screenSaverCookie = 77)
        val wakeLock = LinuxDisplayWakeLock(dbusProvider = { fake }, hasSessionBus = { true })

        assertTrue(wakeLock.acquire())
        assertEquals(
            listOf("org.freedesktop.portal.Inhibit.Inhibit", "org.freedesktop.ScreenSaver.Inhibit"),
            fake.methodCalls,
        )

        wakeLock.release()
        assertEquals(
            listOf(
                "org.freedesktop.portal.Inhibit.Inhibit",
                "org.freedesktop.ScreenSaver.Inhibit",
                "org.freedesktop.ScreenSaver.UnInhibit",
            ),
            fake.methodCalls,
        )
        assertEquals(1, fake.closedConnections)
        assertEquals(1, fake.unrefConnections)
        assertEquals(fake.createdMessages, fake.unrefMessages)
    }

    @Test
    fun linuxBackendReturnsFalseAndClosesConnectionWhenBothUnavailable() {
        val fake = FakeLibDBus(portalPath = null, screenSaverCookie = null)
        val wakeLock = LinuxDisplayWakeLock(dbusProvider = { fake }, hasSessionBus = { true })

        assertFalse(wakeLock.acquire())
        assertEquals(
            listOf("org.freedesktop.portal.Inhibit.Inhibit", "org.freedesktop.ScreenSaver.Inhibit"),
            fake.methodCalls,
        )
        assertEquals(1, fake.closedConnections)
        assertEquals(1, fake.unrefConnections)
        assertEquals(fake.createdMessages, fake.unrefMessages)
    }

    @Test
    fun liveMacOsWakeLockAcquiresAndReleases() {
        assumeTrue("only on macOS", detectDesktopOs(System.getProperty("os.name")) == DesktopOs.MacOs)
        val wakeLock = MacOsDisplayWakeLock()
        assertTrue(wakeLock.acquire())
        wakeLock.release()
    }

    private class FakeLibDBus(
        private val portalPath: String?,
        private val screenSaverCookie: Int?,
    ) : LibDBus {
        private val connPtr = Pointer.createConstant(0x5000L)
        private val messageMeta = mutableMapOf<Long, String>()
        private val replyValues = mutableMapOf<Long, Any>()
        private val keepStrings = mutableListOf<Memory>()
        private var nextHandle = 0x6000L

        val exitOnDisconnectValues = mutableListOf<Int>()
        val methodCalls = mutableListOf<String>()
        var closedConnections = 0
        var unrefConnections = 0
        var createdMessages = 0
        var unrefMessages = 0

        override fun dbus_error_init(error: Pointer) = Unit
        override fun dbus_error_is_set(error: Pointer): Int = 0
        override fun dbus_error_free(error: Pointer) = Unit

        override fun dbus_bus_get_private(type: Int, error: Pointer): Pointer = connPtr

        override fun dbus_connection_set_exit_on_disconnect(connection: Pointer, exitOnDisconnect: Int) {
            exitOnDisconnectValues += exitOnDisconnect
        }

        override fun dbus_connection_close(connection: Pointer) {
            closedConnections++
        }

        override fun dbus_connection_unref(connection: Pointer) {
            unrefConnections++
        }

        override fun dbus_message_new_method_call(destination: String, path: String, iface: String, method: String): Pointer {
            val handle = nextHandle++
            messageMeta[handle] = "$iface.$method"
            createdMessages++
            return Pointer.createConstant(handle)
        }

        override fun dbus_message_unref(message: Pointer) {
            unrefMessages++
        }

        override fun dbus_message_iter_init_append(message: Pointer, iter: Pointer) = Unit
        override fun dbus_message_iter_append_basic(iter: Pointer, type: Int, value: Pointer): Int = 1
        override fun dbus_message_iter_open_container(iter: Pointer, type: Int, containedSignature: String?, sub: Pointer): Int = 1
        override fun dbus_message_iter_close_container(iter: Pointer, sub: Pointer): Int = 1

        override fun dbus_message_iter_init(message: Pointer, iter: Pointer): Int {
            val value = replyValues[Pointer.nativeValue(message)] ?: return 0
            iter.setLong(0, Pointer.nativeValue(message))
            return if (value is String || value is Int) 1 else 0
        }

        override fun dbus_message_iter_get_arg_type(iter: Pointer): Int =
            when (replyValues[iter.getLong(0)]) {
                is String -> LinuxDisplayWakeLock.DBUS_TYPE_OBJECT_PATH
                is Int -> LinuxDisplayWakeLock.DBUS_TYPE_UINT32
                else -> 0
            }

        override fun dbus_message_iter_get_basic(iter: Pointer, value: Pointer) {
            when (val reply = replyValues[iter.getLong(0)]) {
                is String -> {
                    val bytes = reply.toByteArray(Charsets.UTF_8)
                    val mem = Memory((bytes.size + 1).toLong())
                    mem.write(0, bytes, 0, bytes.size)
                    mem.setByte(bytes.size.toLong(), 0)
                    keepStrings += mem
                    PointerByReference().also {
                        it.value = mem
                        value.setPointer(0, mem)
                    }
                }
                is Int -> value.setInt(0, reply)
            }
        }

        override fun dbus_connection_send_with_reply_and_block(
            connection: Pointer,
            message: Pointer,
            timeoutMs: Int,
            error: Pointer,
        ): Pointer? {
            val call = messageMeta[Pointer.nativeValue(message)] ?: return null
            methodCalls += call
            val replyValue: Any = when (call) {
                "org.freedesktop.portal.Inhibit.Inhibit" -> portalPath ?: return null
                "org.freedesktop.ScreenSaver.Inhibit" -> screenSaverCookie ?: return null
                "org.freedesktop.portal.Request.Close", "org.freedesktop.ScreenSaver.UnInhibit" -> Unit
                else -> return null
            }
            val replyHandle = nextHandle++
            replyValues[replyHandle] = replyValue
            createdMessages++
            return Pointer.createConstant(replyHandle)
        }
    }
}
