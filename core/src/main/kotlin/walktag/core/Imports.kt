package walktag.core

import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipFile

/** Finding DRM-free downloads (e.g. purchases from Bandcamp or Qobuz) waiting to be added to the library. */
object Imports {
    private val PARTIAL = setOf("part", "crdownload", "tmp", "download", "partial")
    /** In a download folder .mp4 is almost always a video (chat apps, browsers), so it isn't imported. */
    fun isSong(name: String) = AudioExt.isAudio(name) && !name.endsWith(".mp4", ignoreCase = true)
    private val KEEP = (AudioExt.ALL - "mp4") + setOf("lrc", "txt", "jpg", "jpeg", "png", "cue")
    private val BAD = Regex("""[\\:*?"<>|\u0000-\u001f]""")

    /** What's waiting in the download folder. Files changed in the last minute may still be downloading. */
    class Found(val audio: List<File>, val zips: List<File>, val downloading: List<File>) {
        val count: Int get() = audio.size + zips.size
    }

    fun find(dir: File, musicRoot: String?, now: Long = System.currentTimeMillis()): Found {
        val audio = mutableListOf<File>(); val zips = mutableListOf<File>(); val downloading = mutableListOf<File>()
        if (!dir.isDirectory) return Found(audio, zips, downloading)
        val root = musicRoot?.trimEnd('/')
        dir.walkTopDown()
            .onEnter { !it.name.startsWith(".") && (root == null || !it.absolutePath.replace('\\', '/').let { p -> p == root || p.startsWith("$root/") }) }
            .filter { it.isFile && !it.name.startsWith(".") }
            .forEach { f ->
                val ext = f.extension.lowercase()
                val isZip = ext == "zip"
                if (!isZip && !isSong(f.name) && ext !in PARTIAL) return@forEach
                when {
                    ext in PARTIAL -> downloading += f
                    now - f.lastModified() < 60_000 -> downloading += f
                    isZip -> if (zipHasAudio(f)) zips += f
                    else -> audio += f
                }
            }
        return Found(audio.sortedBy { it.path }, zips.sortedBy { it.path }, downloading)
    }

    private fun <T> open(zip: File, block: (ZipFile) -> T): T =
        try {
            ZipFile(zip, Charsets.UTF_8).use(block)
        } catch (e: IllegalArgumentException) {
            // Names not in UTF-8 (older Windows zips).
            ZipFile(zip, Charset.forName("IBM437")).use(block)
        }

    fun zipHasAudio(zip: File): Boolean =
        runCatching { open(zip) { z -> z.entries().asSequence().any { !it.isDirectory && isSong(it.name) } } }.getOrDefault(false)

    /** Size once extracted (only the files [extract] keeps). */
    fun extractedSize(zip: File): Long =
        runCatching { open(zip) { z -> z.entries().asSequence().filter { !it.isDirectory && keep(it.name) }.sumOf { maxOf(it.size, 0) } } }.getOrDefault(0)

    private fun keep(name: String) = name.substringAfterLast('.', "").lowercase() in KEEP && !name.substringAfterLast('/').startsWith(".")

    /**
     * Extract songs, lyrics, covers and .cue files from [zip] into [dest], keeping its folders (e.g. CD1/CD2).
     * Entry names can't escape [dest]. Returns the number of audio files extracted.
     */
    fun extract(zip: File, dest: File): Int {
        dest.mkdirs()
        val base = dest.canonicalFile
        var n = 0
        open(zip) { z ->
            for (e in z.entries().asSequence()) {
                if (e.isDirectory || !keep(e.name) || e.name.contains("__MACOSX")) continue
                val parts = e.name.replace('\\', '/').split('/')
                    .filter { it.isNotBlank() && it != "." && it != ".." }
                    .map { it.replace(BAD, "_").trim().trimEnd('.') }
                    .filter { it.isNotEmpty() }
                if (parts.isEmpty()) continue
                val out = File(base, parts.joinToString(File.separator))
                if (!out.canonicalPath.startsWith(base.path + File.separator)) continue
                out.parentFile.mkdirs()
                z.getInputStream(e).use { input -> out.outputStream().use { input.copyTo(it, 256 * 1024) } }
                if (isSong(out.name)) n++
            }
        }
        return n
    }
}
