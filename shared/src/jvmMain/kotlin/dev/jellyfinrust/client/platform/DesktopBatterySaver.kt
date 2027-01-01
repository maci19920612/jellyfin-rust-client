package dev.jellyfinrust.client.platform

import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.Pointer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * The computer's own battery saver, asked for now and then by [read]: a notification would need a native callback on each
 * system, and the question costs next to nothing. False where it can't be told.
 */
internal fun batterySaverState(
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    read: () -> Boolean = { readBatterySaver() },
): StateFlow<Boolean> {
    val state = MutableStateFlow(false)
    scope.launch(dispatcher) {
        while (true) {
            state.value = try {
                read()
            } catch (_: Exception) {
                false
            } catch (_: LinkageError) { // an older system without the function asked for
                false
            }
            delay(BATTERY_SAVER_CHECK_MS)
        }
    }
    return state
}

internal const val BATTERY_SAVER_CHECK_MS = 30_000L

internal fun readBatterySaver(osName: String = System.getProperty("os.name")): Boolean = when (detectDesktopOs(osName)) {
    DesktopOs.MacOs -> macLowPowerMode()
    DesktopOs.Windows -> windowsBatterySaver()
    DesktopOs.Linux -> linuxLowPowerProfile(File("/sys/firmware/acpi/platform_profile"))
}

/** `NSProcessInfo.processInfo.isLowPowerModeEnabled`, which is there from macOS 12 on. */
private fun macLowPowerMode(): Boolean {
    fun objc(name: String) = Function.getFunction("objc", name)
    val send = objc("objc_msgSend")
    fun selector(name: String) = objc("sel_registerName").invokePointer(arrayOf(name))
    val type: Pointer = objc("objc_getClass").invokePointer(arrayOf("NSProcessInfo")) ?: return false
    val info: Pointer = send.invokePointer(arrayOf(type, selector("processInfo"))) ?: return false
    val lowPower = selector("isLowPowerModeEnabled")
    // A BOOL is the answer's lowest byte; the rest of the register is undefined.
    fun yes(vararg args: Any?) = send.invokeInt(args) and 0xFF != 0
    return yes(info, selector("respondsToSelector:"), lowPower) && yes(info, lowPower)
}

private fun windowsBatterySaver(): Boolean {
    val status = Memory(SYSTEM_POWER_STATUS_BYTES)
    val got = Function.getFunction("kernel32", "GetSystemPowerStatus", Function.ALT_CONVENTION).invokeInt(arrayOf(status))
    return got != 0 && windowsSavesBattery(status.getByteArray(0, SYSTEM_POWER_STATUS_BYTES.toInt()))
}

private const val SYSTEM_POWER_STATUS_BYTES = 12L

/** [status] is Windows' `SYSTEM_POWER_STATUS`, whose fourth byte (`SystemStatusFlag`) says whether the battery saver is on. */
internal fun windowsSavesBattery(status: ByteArray): Boolean = status[3].toInt() == 1

/** What the kernel tells of the power profile that desktops set; many computers have none. */
internal fun linuxLowPowerProfile(profile: File): Boolean = profile.isFile && profile.readText().trim() == "low-power"
