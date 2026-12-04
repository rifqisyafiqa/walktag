package walktag.core

import java.io.File

/**
 * Lirik untuk Walkman: aplikasi Music player Sony membaca file .lrc
 * dengan nama yang sama dengan lagunya, di folder yang sama.
 */
object Lrc {
    private val TIME = Regex("""^\s*\[\d{1,3}:\d{2}([.:]\d{1,3})?]""")

    fun sidecarFor(audio: File): File = File(audio.parentFile, audio.nameWithoutExtension + ".lrc")

    fun sidecarPath(audioPath: String): String =
        audioPath.substringBeforeLast('.') + ".lrc"

    /** True bila teks berformat LRC bertimestamp ([mm:ss.xx]). */
    fun isSynced(text: String): Boolean = text.lineSequence().count { TIME.containsMatchIn(it) } >= 2

    private val TAGS = Regex("""\[(?:\d{1,3}:\d{2}(?:[.:]\d{1,3})?|[a-z]{2,6}:[^\]]*)]""", RegexOption.IGNORE_CASE)

    /** Buang timestamp & header LRC → teks biasa (untuk disematkan di tag). */
    fun toPlain(text: String): String =
        text.lineSequence().map { TAGS.replace(it, "").trim() }
            .dropWhile { it.isEmpty() }.joinToString("\n").trim()

    /** Normalisasi: CRLF untuk kompatibilitas pemutar lama, tanpa spasi di akhir. */
    fun normalize(text: String): String =
        text.replace("\r\n", "\n").trim().lines().joinToString("\r\n") { it.trimEnd() } + "\r\n"

    /** Header LRC opsional ([ti:], [ar:], [al:]) ditambahkan bila belum ada. */
    fun withHeader(text: String, title: String, artist: String, album: String): String {
        if (!isSynced(text) || text.contains("[ti:")) return text
        val head = buildString {
            if (title.isNotBlank()) append("[ti:$title]\n")
            if (artist.isNotBlank()) append("[ar:$artist]\n")
            if (album.isNotBlank()) append("[al:$album]\n")
        }
        return head + text
    }
}
