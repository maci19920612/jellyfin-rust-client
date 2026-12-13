package dev.jellyfinrust.client.player.mpv

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.io.File

/** libmpv isn't where the app expects it; the player shows [message]. */
class MpvUnavailableException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Finds and loads the libmpv bundled with the app. Nothing installed on the system is ever used. */
object MpvLibraryLoader {
    @Volatile
    private var loaded: MpvApi? = null

    fun libraryFileName(osName: String): String = when {
        osName.startsWith("Mac", ignoreCase = true) || osName.startsWith("Darwin", ignoreCase = true) -> "libmpv.dylib"
        osName.startsWith("Windows", ignoreCase = true) -> "libmpv-2.dll"
        else -> "libmpv.so" // unversioned: the bundle may hold libmpv.so.1 or .so.2, both the same client API for us
    }

    /** The packaged app's resources folder, then the development folder staged by `prepareMpv`. */
    fun searchDirs(): List<String> =
        listOfNotNull(System.getProperty("compose.application.resources.dir"), System.getProperty("jfr.mpv.dir"))

    /** libc's `LC_NUMERIC`, which mpv needs set to "C"; null where mpv doesn't check it. */
    fun lcNumeric(osName: String): Int? = when (libraryFileName(osName)) {
        "libmpv.dylib" -> 4
        "libmpv.so" -> 1
        else -> null
    }

    /** Loads libmpv by absolute path from the first of [dirs] that has it. */
    fun load(dirs: List<String> = searchDirs(), osName: String = System.getProperty("os.name")): MpvApi {
        val fileName = libraryFileName(osName)
        val file = dirs.map { File(it, fileName) }.firstOrNull { it.isFile }
            ?: throw MpvUnavailableException(
                "The video player library ($fileName) is missing from this installation. Searched: " +
                    dirs.ifEmpty { listOf("no folders") }.joinToString(),
            )
        loaded?.let { return it }
        synchronized(this) {
            loaded?.let { return it }
            useCNumericLocale(osName)
            val api = try {
                Native.load(file.absolutePath, MpvApi::class.java, mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"))
            } catch (e: UnsatisfiedLinkError) {
                throw MpvUnavailableException("The video player library couldn't be loaded: ${e.message}", e)
            }
            loaded = api
            return api
        }
    }

    /**
     * mpv refuses to start unless numbers are formatted the C way. Call it before every
     * `mpv_create`: other code in the process (GTK, input methods) may switch the locale back.
     */
    fun useCNumericLocale(osName: String = System.getProperty("os.name")) {
        val category = lcNumeric(osName) ?: return
        try {
            libc.setlocale(category, "C")
        } catch (e: UnsatisfiedLinkError) {
            throw MpvUnavailableException("Couldn't set the number format mpv needs: ${e.message}", e)
        }
    }

    private val libc: LibC by lazy { Native.load("c", LibC::class.java) }

    private interface LibC : Library {
        fun setlocale(category: Int, locale: String?): Pointer?
    }
}
