package walktag.core

import kotlinx.serialization.Serializable
import java.io.File
import java.io.RandomAccessFile

/** Ringkasan satu file lagu hasil pemindaian. */
@Serializable
data class Track(
    val path: String,
    val size: Long,
    val lastModified: Long,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val albumArtist: String = "",
    val year: String = "",
    val trackNo: String = "",
    val genre: String = "",
    val hasCover: Boolean = false,
    val hasEmbeddedLyrics: Boolean = false,
    val hasLrc: Boolean = false,
    val durationSec: Double = 0.0,
    val bitrateKbps: Long = 0,
    val sampleRate: Int = 0,
    val bitDepth: Int = 0,
    val lossless: Boolean = false,
    val format: String = "",
    val readError: String? = null,
    /** Tags read fine, but the audio itself looks damaged (cut short, empty data, no length). */
    val playIssue: String? = null,
    /** Version of the checks [playIssue] came from ([Playability.VERSION]); older results are redone. */
    val probe: Int = 0,
    /** Why the embedded cover may not show in some players ([CoverCheck.issue]); null = fine or none. */
    val coverIssue: String? = null,
    /** Version of the cover checks [coverIssue] came from ([CoverCheck.VERSION]). */
    val coverProbe: Int = 0,
    /** Song of a CUE album whose folder has no cover image; worked out again on every scan. */
    val cueNoFolderCover: Boolean = false,
) {
    val fileName: String get() = path.substringAfterLast('/')
    val baseName: String get() = fileName.substringBeforeLast('.')
    val ext: String get() = fileName.substringAfterLast('.', "").lowercase()
    val hasLyrics: Boolean get() = hasEmbeddedLyrics || hasLrc
    val displayTitle: String get() = title.ifBlank { baseName }
    /** Why the album cover may not show in every player, or null. */
    val coverProblem: String? get() = coverIssue ?: if (cueNoFolderCover && hasCover) CoverCheck.CUE_NO_FOLDER_COVER else null

    fun missing(): List<Missing> = buildList {
        if (title.isBlank()) add(Missing.TITLE)
        if (artist.isBlank()) add(Missing.ARTIST)
        if (album.isBlank()) add(Missing.ALBUM)
        if (!hasCover) add(Missing.COVER)
        if (!hasLyrics) add(Missing.LYRICS)
    }

    /** Ringkasan kualitas, contoh "FLAC 24/96" atau "MP3 320k". */
    val qualityLabel: String
        get() {
            val fmt = if (ext == "m4a" && lossless) "ALAC" else ext.uppercase()
            return when {
                ext == "dsf" || ext == "dff" -> "DSD" + if (sampleRate > 0) " ${"%.1f".format(sampleRate / 1_000_000.0)}MHz" else ""
                lossless && bitDepth > 0 && sampleRate > 0 ->
                    "$fmt ${bitDepth}/${trimKhz(sampleRate)}"
                bitrateKbps > 0 -> "$fmt ${bitrateKbps}k"
                else -> fmt
            }
        }

    private fun trimKhz(sr: Int): String {
        val k = sr / 1000.0
        return if (k == k.toLong().toDouble()) k.toLong().toString() else "%.1f".format(k)
    }
}

enum class Missing(val label: String) {
    TITLE("Title"), ARTIST("Artist"), ALBUM("Album"), COVER("Cover"), LYRICS("Lyrics")
}

/**
 * Reads the COMM chunk of AIFF/AIFC files. jaudiotagger can't work out the length of some of them
 * (e.g. IMA4-compressed AIFC from Enhanced CDs), which would otherwise show as 0:00.
 */
object Aiff {
    /** Uncompressed AIFC types (plain PCM / float). */
    val PCM = setOf("NONE", "sowt", "twos", "raw ", "fl32", "FL32", "fl64", "FL64", "in24", "in32", "")

    class Info(val channels: Int, val frames: Long, val bits: Int, val rate: Double, val compression: String) {
        val durationSec: Double get() = if (rate <= 0) 0.0 else frames * (if (compression == "ima4") 64 else 1) / rate
    }

    fun read(f: File): Info? = runCatching {
        RandomAccessFile(f, "r").use { r ->
            val head = ByteArray(12); r.readFully(head)
            if (String(head, 0, 4, Charsets.ISO_8859_1) != "FORM") return null
            val form = String(head, 8, 4, Charsets.ISO_8859_1)
            if (form != "AIFF" && form != "AIFC") return null
            val len = r.length()
            while (r.filePointer + 8 <= len) {
                val idb = ByteArray(4); r.readFully(idb)
                val id = String(idb, Charsets.ISO_8859_1)
                val size = r.readInt().toLong() and 0xffffffffL
                val start = r.filePointer
                if (id == "COMM") {
                    val ch = r.readUnsignedShort()
                    val frames = r.readInt().toLong() and 0xffffffffL
                    val bits = r.readUnsignedShort()
                    val ext = ByteArray(10); r.readFully(ext)
                    val comp = if (form == "AIFC" && size >= 22) ByteArray(4).also { r.readFully(it) }.toString(Charsets.ISO_8859_1) else "NONE"
                    return Info(ch, frames, bits, extended(ext), comp)
                }
                r.seek(start + size + (size and 1))
            }
            null
        }
    }.getOrNull()

    /** 80-bit IEEE extended float (big-endian), as used for the sample rate. */
    private fun extended(b: ByteArray): Double {
        val exp = ((b[0].toInt() and 0x7f) shl 8) or (b[1].toInt() and 0xff)
        var mant = 0L
        for (i in 2..9) mant = (mant shl 8) or (b[i].toLong() and 0xff)
        if (exp == 0 && mant == 0L) return 0.0
        val m = (mant ushr 1).toDouble() * 2.0 // keep it positive
        val v = m * Math.pow(2.0, (exp - 16383 - 63).toDouble())
        return if (b[0].toInt() and 0x80 != 0) -v else v
    }
}

/** Cheap checks for files whose tags read fine but whose audio probably won't play properly. */
object Playability {
    /** Bump when the checks change, so cached results are checked again. */
    const val VERSION = 2
    private const val WINDOW = 4096

    fun isAiff(t: Track) = t.ext == "aif" || t.ext == "aiff" || t.ext == "aifc"

    fun check(f: File, t: Track): String? {
        if (t.readError != null) return null
        if (isAiff(t)) {
            val a = Aiff.read(f)
            if (a != null && a.compression !in Aiff.PCM) return "Compressed AIFF (${a.compression.trim()}), which most players can't play"
        }
        if (t.durationSec < 1.0) return "No audio length (0:00)"
        val kbps = t.size * 8.0 / t.durationSec / 1000.0
        if (t.lossless && t.sampleRate > 0 && t.bitDepth > 0 && t.ext != "dsf" && t.ext != "dff") {
            val raw = t.sampleRate.toDouble() * t.bitDepth * 2 / 1000.0
            val min = if (t.ext == "wav" || t.ext == "aif" || t.ext == "aiff") 0.4 else 0.08
            if (kbps < raw * min) return "Too little audio data for its length (${kbps.toInt()} kbps): cut short or silent"
        } else if (!t.lossless && t.bitrateKbps >= 64 && kbps < t.bitrateKbps * 0.5) {
            return "File is shorter than its header says (cut short)"
        }
        if (t.size >= 1_000_000 && emptyData(f)) return "Audio data is empty (all zeros)"
        return null
    }

    /** True when the file holds only zero bytes at 25 %, 50 % and 75 % of its length. */
    private fun emptyData(f: File): Boolean = runCatching {
        RandomAccessFile(f, "r").use { r ->
            val len = r.length()
            val buf = ByteArray(WINDOW)
            listOf(0.25, 0.5, 0.75).all { p ->
                r.seek((len * p).toLong())
                val n = r.read(buf)
                n > 0 && (0 until n).all { buf[it] == 0.toByte() }
            }
        }
    }.getOrDefault(false)
}

object AudioExt {
    val ALL = setOf("mp3", "flac", "m4a", "mp4", "aac", "ogg", "opus", "wav", "aif", "aiff", "dsf", "dff", "wma", "ape")
    val LOSSLESS = setOf("flac", "wav", "aif", "aiff", "dsf", "dff", "ape")
    fun isAudio(name: String) = name.substringAfterLast('.', "").lowercase() in ALL
}
