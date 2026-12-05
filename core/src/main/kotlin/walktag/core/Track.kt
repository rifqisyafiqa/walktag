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
    /** [playIssue] has been checked for this version of the file. */
    val probed: Boolean = false,
) {
    val fileName: String get() = path.substringAfterLast('/')
    val baseName: String get() = fileName.substringBeforeLast('.')
    val ext: String get() = fileName.substringAfterLast('.', "").lowercase()
    val hasLyrics: Boolean get() = hasEmbeddedLyrics || hasLrc
    val displayTitle: String get() = title.ifBlank { baseName }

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

/** Cheap checks for files whose tags read fine but whose audio probably won't play properly. */
object Playability {
    private const val WINDOW = 4096

    fun check(f: File, t: Track): String? {
        if (t.readError != null) return null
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
