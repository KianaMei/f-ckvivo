package io.github.nuke.oss.app.tiktok.sdk.media

import io.github.nuke.oss.app.shared.media.DownloadCancelled
import io.github.nuke.oss.app.shared.media.MediaNaming
import java.io.File
import java.util.Base64
import java.util.Locale
import java.util.UUID

// What a downloaded file turned out to be, from its first bytes.
internal data class MediaFileType(val mime: String, val extension: String) {
    companion object {
        private val STATIC_TRANSCODE_MIMES = setOf("image/avif", "image/heic", "image/heif", "image/webp")
        private val KNOWN_MEDIA_EXTENSIONS = setOf(
            "jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "avif", "vvic",
            "mp4", "m4a", "mp3", "aac", "ogg", "wav", "flac",
        )

        // Throws IllegalStateException for a format that is not recognized, so an unknown file is never saved as one.
        fun detect(header: ByteArray, audio: Boolean = false): MediaFileType {
            fun text(offset: Int, length: Int) = if (header.size >= offset + length) String(header, offset, length, Charsets.US_ASCII) else ""
            fun starts(vararg bytes: Int) = header.size >= bytes.size && bytes.indices.all { header[it].toInt() and 255 == bytes[it] }
            return when {
                starts(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) -> MediaFileType("image/png", "png")
                starts(0xff, 0xd8, 0xff) -> MediaFileType("image/jpeg", "jpg")
                text(0, 6) in listOf("GIF87a", "GIF89a") -> MediaFileType("image/gif", "gif")
                text(0, 4) == "RIFF" && text(8, 4) == "WEBP" -> MediaFileType("image/webp", "webp")
                text(0, 4) == "RIFF" && text(8, 4) == "WAVE" -> MediaFileType("audio/wav", "wav")
                text(0, 4) == "fLaC" -> MediaFileType("audio/flac", "flac")
                text(0, 4) == "OggS" -> MediaFileType("audio/ogg", "ogg")
                text(0, 5) == "#!AMR" -> MediaFileType("audio/amr", "amr")
                text(0, 3) == "ID3" || starts(0xff, 0xfb) || starts(0xff, 0xf3) || starts(0xff, 0xf2) -> MediaFileType("audio/mpeg", "mp3")
                header.size > 1 && header[0].toInt() and 255 == 255 && header[1].toInt() and 0xf6 == 0xf0 -> MediaFileType("audio/aac", "aac")
                text(4, 4) == "ftyp" -> when (text(8, 4)) {
                    "vvic" -> MediaFileType("image/vvic", "vvic")
                    "heic", "heix", "hevc", "hevx" -> MediaFileType("image/heic", "heic")
                    "mif1" -> MediaFileType("image/heif", "heif")
                    // msf1 is a HEIF image sequence: an animated sticker, coded as HEVC frames. It is named apart so
                    // the saver can turn it into a GIF instead of storing a still the gallery shows one frame of.
                    "msf1" -> MediaFileType("image/heif-sequence", "heif")
                    "avif" -> MediaFileType("image/avif", "avif")
                    "avis" -> MediaFileType("image/avif-sequence", "avif")
                    "M4A ", "M4B ", "mp4a" -> MediaFileType("audio/mp4", "m4a")
                    else -> if (audio) MediaFileType("audio/mp4", "m4a") else MediaFileType("video/mp4", "mp4")
                }
                else -> error("Unsupported media format")
            }
        }

        // Extended WebP (VP8X) sets bit 0x02 at byte 20 for animation, or carries an ANIM chunk.
        fun isAnimatedWebp(header: ByteArray): Boolean {
            if (header.size < 16) return false
            if (String(header, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                String(header, 8, 4, Charsets.US_ASCII) != "WEBP"
            ) return false
            if (header.size >= 21 && String(header, 12, 4, Charsets.US_ASCII) == "VP8X") {
                if ((header[20].toInt() and 0x02) != 0) return true
            }
            for (offset in 12..header.size - 4) {
                if (header[offset] == 'A'.code.toByte() &&
                    header[offset + 1] == 'N'.code.toByte() &&
                    header[offset + 2] == 'I'.code.toByte() &&
                    header[offset + 3] == 'M'.code.toByte()
                ) {
                    return true
                }
            }
            return false
        }

        // Preserves native GIFs, animated WebPs and animated sequences untouched (never flattens them to static JPEG).
        fun shouldTranscodeToJpeg(type: MediaFileType, header: ByteArray): Boolean {
            if (type.mime == "image/gif") return false
            if (type.mime == "image/webp" && isAnimatedWebp(header)) return false
            return type.mime in STATIC_TRANSCODE_MIMES
        }

        // Ensures the saved filename always matches the detected extension without doubling mismatched extensions
        // (e.g. a template carrying ".png" saved as an actual ".gif" becomes "<stem>.gif", not "<stem>.png.gif").
        fun resolveFileName(name: String?, prefix: String, extension: String): String {
            val trimmed = name?.trim()?.takeIf { it.isNotEmpty() }?.take(MediaNaming.MAX_BYTES)
                ?: return "${prefix}_${UUID.randomUUID()}.$extension"
            val dot = trimmed.lastIndexOf('.')
            if (dot > 0 && dot < trimmed.length - 1) {
                val tail = trimmed.substring(dot + 1).lowercase(Locale.ROOT)
                if (tail == extension.lowercase(Locale.ROOT) || tail in KNOWN_MEDIA_EXTENSIONS) {
                    return "${trimmed.substring(0, dot)}.$extension"
                }
            }
            return "$trimmed.$extension"
        }
    }
}

// Storage budget checks for downloads: replaces a fixed 128 MiB video ceiling with free-space verification
// plus safe hard bounds so long HD videos download reliably without ever exhausting device storage.
internal object DownloadStoragePolicy {
    const val MAX_VIDEO_BYTES = 2L * 1024 * 1024 * 1024 // 2 GiB
    const val MAX_AUDIO_BYTES = 256L * 1024 * 1024      // 256 MiB
    const val MAX_IMAGE_BYTES = 128L * 1024 * 1024      // 128 MiB
    const val MIN_FREE_RESERVE_BYTES = 64L * 1024 * 1024 // 64 MiB headroom

    fun maxAllowedBytes(audio: Boolean, isVideo: Boolean): Long = when {
        audio -> MAX_AUDIO_BYTES
        isVideo -> MAX_VIDEO_BYTES
        else -> MAX_IMAGE_BYTES
    }

    fun checkExpectedSize(expectedBytes: Long, usableBytes: Long?, audio: Boolean, isVideo: Boolean) {
        val limit = maxAllowedBytes(audio, isVideo)
        if (expectedBytes > 0L) {
            require(expectedBytes <= limit) {
                "Media size ($expectedBytes bytes) exceeds limit (${limit / (1024 * 1024)} MiB)"
            }
        }
        if (usableBytes != null) {
            val required = if (expectedBytes > 0L) expectedBytes + MIN_FREE_RESERVE_BYTES else MIN_FREE_RESERVE_BYTES
            check(usableBytes >= required) {
                "Insufficient storage space (available=${usableBytes / (1024 * 1024)} MiB, required=${required / (1024 * 1024)} MiB)"
            }
        }
    }

    fun checkDownloadedSize(downloadedBytes: Long, usableBytes: Long?, audio: Boolean, isVideo: Boolean) {
        val limit = maxAllowedBytes(audio, isVideo)
        require(downloadedBytes <= limit) {
            "Media exceeds ${limit / (1024 * 1024)} MiB"
        }
        if (usableBytes != null) {
            check(usableBytes >= MIN_FREE_RESERVE_BYTES) {
                "Insufficient storage space remaining (${usableBytes / (1024 * 1024)} MiB)"
            }
        }
    }
}

// Media addresses can be literal or base64-encoded; only http(s) ones are kept.
internal fun mediaUrls(values: List<String>): List<String> = values.mapNotNull { raw ->
    var value = raw.trim()
    if (!value.startsWith("http://") && !value.startsWith("https://") && !value.startsWith("//")) {
        value = try { String(Base64.getDecoder().decode(value), Charsets.UTF_8).trim() } catch (_: IllegalArgumentException) { return@mapNotNull null }
    }
    if (value.startsWith("//")) value = "https:$value"
    value.takeIf { it.startsWith("https://") || it.startsWith("http://") }
}.distinct()

// Host composers pass one path or nested lists of paths, depending on the scene.
internal fun mediaPaths(value: Any?, depth: Int = 0): List<String> = when {
    depth > 8 -> emptyList()
    value is String -> listOf(value).filter(String::isNotBlank)
    value is List<*> -> value.flatMap { mediaPaths(it, depth + 1) }.distinct()
    else -> emptyList()
}

// Where a saved file goes under the gallery folder of its kind (Pictures/douyin or Movies/douyin).
internal enum class ImageFolder(val directory: String) { COMMENT("comment"), AVATAR("avatar"), VIDEO("video"), IMAGE("image") }

// Files the media features write or convert. Everything here blocks, so callers run it off the main thread.
internal interface MediaFiles {
    // Asks for storage access when this Android version needs it and it is missing; true when it asked, so the caller
    // stops and the user taps again.
    fun requestStoragePermission(activity: Any): Boolean

    // Downloads the first address that answers (context is any host Context) and saves it to the gallery (Pictures/douyin/<folder>,
    // Movies/douyin/<folder> for a video) or the music folder (Music/douyin/audio). Video stickers become GIFs and VVIC
    // images become PNGs. name is the file name without its extension, from MediaNaming; the writer appends the extension of
    // what it saved, and a missing name falls back to a random one. Throws on failure.
    // progress reports the bytes fetched so far and the size the server announced (0 when it announced none), and
    // cancelled is asked between chunks so a queued task can be stopped; a cancelled save throws DownloadCancelled.
    // tree is a SAF folder the user picked: the file is written there instead of the gallery.
    fun save(
        context: Any,
        urls: List<String>,
        audio: Boolean,
        folder: ImageFolder = ImageFolder.COMMENT,
        name: String? = null,
        progress: (bytes: Long, total: Long) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
        tree: String? = null,
    )

    // Saves a live photo as one Motion Photo: the still with its short video appended, as Google's camera writes it. Both
    // addresses are downloaded; the file lands under the same naming and folder rules as save.
    fun saveMotionPhoto(
        context: Any,
        imageUrls: List<String>,
        videoUrls: List<String>,
        folder: ImageFolder = ImageFolder.COMMENT,
        name: String? = null,
        progress: (bytes: Long, total: Long) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
        tree: String? = null,
    )

    // Writes a file the module produced itself (an extracted MP3) to the gallery or the music folder, under the same
    // naming rules as save. The file is left in place; the caller owns it.
    fun saveFile(context: Any, file: File, audio: Boolean, folder: ImageFolder = ImageFolder.COMMENT, name: String? = null)

    // Writes the text to Downloads/Nuke (or the app's own documents folder before Android 10) and returns where it went.
    fun saveText(context: Any, name: String, text: String): String

    // Replaces a VVIC image file by a PNG with the host's own decoder; anything else is left alone.
    fun convertVvic(file: File)
}
