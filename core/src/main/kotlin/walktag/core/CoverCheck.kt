package walktag.core

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * Checks whether an embedded cover can be shown by every music player.
 *
 * Found on the Walkman: Poweramp shows no art for a 3000×3000 PNG of 10–15 MB, nor for a picture
 * marked "Other" instead of "Front cover"; the Sony player can't show progressive JPEGs. A baseline
 * JPEG of at most 600 px, marked as front cover, shows everywhere.
 */
object CoverCheck {
    /** Bump when the rules change, so cached results are checked again. */
    const val VERSION = 1
    const val MAX_SIDE = 1500
    const val MAX_BYTES = 1_000_000

    /** Shown for songs of a CUE album whose folder has no cover image. */
    const val CUE_NO_FOLDER_COVER = "CUE album without cover.jpg in its folder (players read the cover from there)"

    /** One embedded picture: ID3/FLAC picture type (3 = front cover), MIME type and the image data. */
    class Pic(val type: Int, val mime: String, val bytes: ByteArray)

    class ImageInfo(val format: String, val width: Int, val height: Int, val progressive: Boolean = false)

    /**
     * Why the cover may not show in some players, or null when it's fine (or there is none).
     * [typed] = the tag format stores a picture type (not MP4/WMA, which have none).
     */
    fun issue(pics: List<Pic>, typed: Boolean = true): String? {
        val p = pics.firstOrNull() ?: return null
        val info = imageInfo(p.bytes) ?: return "Cover image can't be read"
        if (typed && p.type != FRONT) return "Cover is marked as \"${typeName(p.type)}\", not as front cover"
        if (info.format != "jpeg" && info.format != "png") return "Cover is ${info.format.uppercase()}, which many players can't show"
        val size = if (info.width > 0) "${info.width}×${info.height}, " else ""
        if (p.bytes.size > MAX_BYTES || maxOf(info.width, info.height) > MAX_SIDE)
            return "Cover is too large (${size}${"%.1f".format(p.bytes.size / 1_000_000.0)} MB)"
        if (info.progressive) return "Cover is a progressive JPEG, which the Walkman player can't show"
        if (info.format == "png") return "Cover is PNG; some players only show JPEG"
        return null
    }

    const val FRONT = 3

    private val TYPE_NAMES = mapOf(
        0 to "Other", 1 to "File icon", 2 to "Other file icon", 3 to "Front cover", 4 to "Back cover", 5 to "Leaflet",
        6 to "Media", 7 to "Lead artist", 8 to "Artist", 9 to "Conductor", 10 to "Band", 11 to "Composer", 12 to "Lyricist",
        13 to "Recording location", 14 to "During recording", 15 to "During performance", 16 to "Screen capture",
        17 to "Fish", 18 to "Illustration", 19 to "Band logo", 20 to "Publisher logo",
    )

    fun typeName(t: Int) = TYPE_NAMES[t] ?: "Type $t"

    /** Format and size of an image read from its header; null when it isn't a known image. */
    fun imageInfo(b: ByteArray): ImageInfo? {
        if (b.size < 12) return null
        fun u8(i: Int) = b[i].toInt() and 0xff
        fun be16(i: Int) = (u8(i) shl 8) or u8(i + 1)
        fun be32(i: Int) = (be16(i) shl 16) or be16(i + 2)
        fun le16(i: Int) = u8(i) or (u8(i + 1) shl 8)
        fun le32(i: Int) = le16(i) or (le16(i + 2) shl 16)
        return when {
            u8(0) == 0xFF && u8(1) == 0xD8 -> jpeg(b)
            u8(0) == 0x89 && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte() ->
                if (b.size >= 24) ImageInfo("png", be32(16), be32(20)) else ImageInfo("png", 0, 0)
            b[0] == 'G'.code.toByte() && b[1] == 'I'.code.toByte() && b[2] == 'F'.code.toByte() -> ImageInfo("gif", le16(6), le16(8))
            b[0] == 'B'.code.toByte() && b[1] == 'M'.code.toByte() && b.size >= 26 -> ImageInfo("bmp", le32(18), Math.abs(le32(22)))
            String(b, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(b, 8, 4, Charsets.ISO_8859_1) == "WEBP" -> ImageInfo("webp", 0, 0)
            else -> null
        }
    }

    private fun jpeg(b: ByteArray): ImageInfo? {
        var i = 2
        while (i + 4 <= b.size) {
            if (b[i].toInt() and 0xff != 0xFF) return null
            val m = b[i + 1].toInt() and 0xff
            if (m == 0xFF) { i++; continue }                       // fill byte
            if (m == 0xD8 || m == 0x01 || m in 0xD0..0xD7) { i += 2; continue }
            if (m == 0xD9 || m == 0xDA) return null                // image data before any frame header
            val len = ((b[i + 2].toInt() and 0xff) shl 8) or (b[i + 3].toInt() and 0xff)
            if (m in 0xC0..0xCF && m != 0xC4 && m != 0xC8 && m != 0xCC) {
                if (i + 9 > b.size) return null
                val h = ((b[i + 5].toInt() and 0xff) shl 8) or (b[i + 6].toInt() and 0xff)
                val w = ((b[i + 7].toInt() and 0xff) shl 8) or (b[i + 8].toInt() and 0xff)
                return ImageInfo("jpeg", w, h, progressive = m == 0xC2 || m == 0xC6 || m == 0xCA || m == 0xCE)
            }
            i += 2 + len
        }
        return null
    }

    /** MD5 of a FLAC file's audio frames (everything after the metadata blocks); null for other files. */
    fun flacAudioHash(f: File): String? = runCatching {
        RandomAccessFile(f, "r").use { r ->
            val magic = ByteArray(4); r.readFully(magic)
            if (String(magic, Charsets.ISO_8859_1) != "fLaC") return null
            var off = 4L; var last = false
            while (!last) {
                r.seek(off)
                val h = r.read(); if (h < 0) return null
                last = h and 0x80 != 0
                val len = (r.read() shl 16) or (r.read() shl 8) or r.read()
                off += 4 + len
            }
            val md = MessageDigest.getInstance("MD5")
            r.seek(off)
            val buf = ByteArray(1 shl 16)
            while (true) { val n = r.read(buf); if (n <= 0) break; md.update(buf, 0, n) }
            md.digest().joinToString("") { "%02x".format(it) }
        }
    }.getOrNull()
}
