package dev.jellyfinrust.client.storage

import kotlinx.io.files.Path

/** Whose downloads: each server and user keeps its own, so two users never share files or rows. */
data class Owner(val serverId: String, val userId: String)

/**
 * The app's private data folder and where everything lives inside it. Server-supplied ids and
 * containers pass through [safeId] and [safeContainer], so no path can leave the folder.
 */
class AppDirs(val root: Path) {
    val database: Path get() = Path(root, "db", "app.db")
    val downloadsRoot: Path get() = Path(root, "downloads")
    val imageCache: Path get() = Path(root, "cache", "images")

    fun downloadDir(owner: Owner, itemId: String): Path =
        Path(downloadsRoot, safeId(owner.serverId), safeId(owner.userId), safeId(itemId))

    fun mediaFile(owner: Owner, itemId: String, container: String?): Path =
        Path(downloadDir(owner, itemId), "media.${safeContainer(container)}")

    fun partFile(owner: Owner, itemId: String, container: String?): Path =
        Path(downloadDir(owner, itemId), "media.${safeContainer(container)}.part")

    fun subtitleFile(owner: Owner, itemId: String, index: Int, ext: String): Path =
        Path(downloadDir(owner, itemId), "subs", "$index.${safeContainer(ext)}")

    fun imageFile(owner: Owner, itemId: String): Path =
        Path(root, "images", safeId(owner.serverId), safeId(owner.userId), safeId(itemId), "primary.jpg")

    companion object {
        private val idChars = Regex("^[A-Za-z0-9-]+$")

        /** Returns [id] if it is safe as a single folder name, else throws. */
        fun safeId(id: String): String {
            require(idChars.matches(id)) { "Unsafe item id: '$id'" }
            return id
        }

        /** A file extension from a server container name such as `mov,mp4,m4a`; `bin` if none. */
        fun safeContainer(container: String?): String {
            val first = container?.substringBefore(',')?.lowercase()?.filter { it in 'a'..'z' || it in '0'..'9' }
            return if (first.isNullOrEmpty()) "bin" else first
        }
    }
}
