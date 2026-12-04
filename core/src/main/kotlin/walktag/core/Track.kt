package walktag.core

import kotlinx.serialization.Serializable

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
    TITLE("Judul"), ARTIST("Artis"), ALBUM("Album"), COVER("Cover"), LYRICS("Lirik")
}

object AudioExt {
    val ALL = setOf("mp3", "flac", "m4a", "mp4", "aac", "ogg", "opus", "wav", "aif", "aiff", "dsf", "dff", "wma", "ape")
    val LOSSLESS = setOf("flac", "wav", "aif", "aiff", "dsf", "dff", "ape")
    fun isAudio(name: String) = name.substringAfterLast('.', "").lowercase() in ALL
}
