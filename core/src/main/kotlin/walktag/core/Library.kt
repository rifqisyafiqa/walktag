package walktag.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class LibraryCache(
    val root: String = "",
    val tracks: List<Track> = emptyList(),
    /** Path yang sudah pernah dilihat (untuk menandai file baru). */
    val seen: Set<String> = emptySet(),
    /** File baru yang belum dibuka/disimpan pengguna (badge "BARU"). */
    val fresh: Set<String> = emptySet(),
)

data class ScanResult(val tracks: List<Track>, val newPaths: Set<String>, val cache: LibraryCache) {
    val fresh: Set<String> get() = cache.fresh
}

/** Pindai folder musik; file yang tidak berubah diambil dari cache supaya cepat. */
object Library {
    private val json = Json { ignoreUnknownKeys = true }

    fun loadCache(f: File): LibraryCache =
        runCatching { json.decodeFromString<LibraryCache>(f.readText()) }.getOrDefault(LibraryCache())

    fun saveCache(f: File, c: LibraryCache) {
        val tmp = File(f.path + ".tmp")
        tmp.writeText(json.encodeToString(LibraryCache.serializer(), c))
        tmp.renameTo(f)
    }

    fun listAudio(root: File): List<File> =
        root.walkTopDown()
            .onEnter { !it.name.startsWith(".") }
            .filter { it.isFile && AudioExt.isAudio(it.name) && !it.name.startsWith("._") }
            .toList()

    fun scan(root: File, old: LibraryCache, progress: (done: Int, total: Int) -> Unit = { _, _ -> }): ScanResult {
        val sameRoot = old.root == root.absolutePath
        val cached = if (sameRoot) old.tracks.associateBy { it.path } else emptyMap()
        val files = listAudio(root)
        val out = ArrayList<Track>(files.size)
        files.forEachIndexed { i, f ->
            val c = cached[f.absolutePath]
            val t = if (c != null && c.size == f.length() && c.lastModified == f.lastModified()) {
                // .lrc bisa ditambah/dihapus tanpa mengubah file lagu.
                c.copy(hasLrc = Lrc.sidecarFor(f).exists())
            } else TagIO.read(f)
            out += t
            progress(i + 1, files.size)
        }
        val paths = out.map { it.path }.toSet()
        // Scan pertama di folder ini tidak menandai semuanya sebagai "baru".
        val newPaths = if (sameRoot && old.seen.isNotEmpty()) paths - old.seen else emptySet()
        val seen = if (sameRoot) old.seen + paths else paths
        val sorted = out.sortedWith(compareBy({ it.artist.lowercase() }, { it.album.lowercase() }, { it.trackNo.toIntOrNull() ?: 0 }, { it.fileName.lowercase() }))
        val fresh = (if (sameRoot) old.fresh.intersect(paths) else emptySet()) + newPaths
        return ScanResult(sorted, newPaths, LibraryCache(root.absolutePath, sorted, seen, fresh))
    }
}
