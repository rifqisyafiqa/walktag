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
    /**
     * Lagu yang sudah pernah dicari online lewat "Lengkapi otomatis": path → lastModified saat itu.
     * Selama file tidak berubah, lagu (dan foldernya) tidak dicari ulang.
     */
    val checked: Map<String, Long> = emptyMap(),
    /** Hasil pindai folder lain yang pernah dipilih, supaya ganti folder bolak-balik tidak membaca ulang semua tag. */
    val others: List<Track> = emptyList(),
)

data class ScanResult(val tracks: List<Track>, val newPaths: Set<String>, val cache: LibraryCache) {
    val fresh: Set<String> get() = cache.fresh
}

/** Ringkasan "Lengkapi otomatis" per folder: lagu yang perlu dicari vs yang sudah pernah dicek. */
data class AutoPlan(val pending: List<Track>, val skipped: List<Track>) {
    val pendingFolders: Int get() = pending.map { Library.folderOf(it.path) }.distinct().size
    /** Folder yang semua lagunya sudah pernah dicek, jadi dilewati seluruhnya. */
    val doneFolders: Int get() = (skipped.map { Library.folderOf(it.path) }.toSet() - pending.map { Library.folderOf(it.path) }.toSet()).size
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

    fun folderOf(path: String): String = path.substringBeforeLast('/', "")

    private fun norm(s: String) = s.trim().lowercase()
    private fun albumArtistOf(t: Track) = norm(t.albumArtist.ifBlank { t.artist })

    /**
     * Lagu lain dari album yang sama yang sudah punya cover, untuk mengisi lagu yang belum.
     * Album sama = judul album sama, dan (folder sama atau artis album sama). Lagu di folder yang sama didahulukan.
     * Null bila album kosong atau tidak ada lagu lain bercover (pemutar seperti Poweramp mengambil cover album
     * dari salah satu lagu, jadi album yang sebagian lagunya tanpa cover bisa tampil tanpa cover).
     */
    fun coverDonor(t: Track, all: List<Track>): Track? {
        val album = norm(t.album)
        if (album.isEmpty()) return null
        val folder = folderOf(t.path)
        val same = all.filter { it.path != t.path && it.hasCover && it.readError == null && norm(it.album) == album }
        return same.firstOrNull { folderOf(it.path) == folder }
            ?: same.firstOrNull { albumArtistOf(it) == albumArtistOf(t) }
    }

    /** Folder standar Android di akar penyimpanan: tidak pernah dihapus walau kosong. */
    private val SYSTEM_DIRS = setOf(
        "android", "lost.dir", "dcim", "download", "music", "movies", "pictures", "podcasts",
        "ringtones", "alarms", "notifications", "audiobooks", "documents", "recordings",
    )

    /**
     * Folder di dalam [root] yang tidak berisi file sama sekali (subfoldernya pun kosong).
     * Hanya folder teratas yang dikembalikan: menghapusnya ikut menghapus subfolder kosongnya.
     * [root] sendiri, folder tersembunyi (".…") dan folder standar Android di akar penyimpanan dilewati.
     */
    fun emptyFolders(root: File, olderThan: Long = Long.MAX_VALUE): List<File> {
        val out = ArrayList<File>()
        // Folder yang baru dibuat/diubah (mis. sedang disalin dari PC) dianggap berisi supaya tidak terhapus di tengah salin.
        fun hasFile(dir: File): Boolean {
            if (dir.lastModified() > olderThan) return true
            val kids = dir.listFiles() ?: return true // tidak bisa dibaca: anggap berisi
            return kids.any { it.isFile || (it.isDirectory && hasFile(it)) }
        }
        val volumeRoot = root.absolutePath.trimEnd('/').let { p ->
            p.matches(Regex("/storage/emulated/\\d+")) || p.matches(Regex("/storage/[^/]+")) && !p.endsWith("/emulated")
        }
        fun visit(dir: File, depth: Int) {
            for (d in dir.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }) {
                if (d.name.startsWith(".")) continue
                if (depth == 0 && volumeRoot && d.name.lowercase() in SYSTEM_DIRS) continue
                if (!hasFile(d)) out += d else visit(d, depth + 1)
            }
        }
        visit(root, 0)
        return out
    }

    /**
     * Players show the songs of a CUE album with the cover image of its folder, not the one inside the file.
     * Marks (in place) the songs of folders that hold a .cue sheet but no cover image.
     */
    fun markCueFolders(tracks: MutableList<Track>) {
        val byFolder = tracks.indices.groupBy { folderOf(tracks[it].path) }
        for ((folder, idx) in byFolder) {
            val dir = File(folder)
            val cue = idx.any { tracks[it].hasCover } &&
                dir.listFiles()?.any { it.isFile && it.extension.equals("cue", true) } == true &&
                LocalAssets.coverFor(dir) == null
            idx.forEach { i -> if (tracks[i].cueNoFolderCover != cue) tracks[i] = tracks[i].copy(cueNoFolderCover = cue) }
        }
    }

    /** Library order: artist, album, track number, file name. */
    val ORDER: Comparator<Track> = compareBy({ it.artist.lowercase() }, { it.album.lowercase() }, { it.trackNo.toIntOrNull() ?: 0 }, { it.fileName.lowercase() })

    /** Sudah pernah dicari online dan file-nya belum berubah sejak itu. */
    fun isChecked(c: LibraryCache, t: Track): Boolean = c.checked[t.path] == t.lastModified

    fun markChecked(c: LibraryCache, tracks: Collection<Track>): LibraryCache =
        c.copy(checked = c.checked + tracks.associate { it.path to it.lastModified })

    /** Lupakan riwayat cek: semua lagu, atau hanya lagu di [folder] (beserta subfoldernya). */
    fun forgetChecked(c: LibraryCache, folder: String? = null): LibraryCache =
        c.copy(checked = if (folder == null) emptyMap() else c.checked.filterKeys { it != folder && !it.startsWith("$folder/") })

    /** Pisahkan lagu yang perlu dicari dari yang sudah dicek; urut per folder supaya satu folder selesai sekaligus. */
    fun planAuto(c: LibraryCache, targets: List<Track>, recheck: Boolean = false): AutoPlan {
        val (skipped, pending) = if (recheck) emptyList<Track>() to targets else targets.partition { isChecked(c, it) }
        return AutoPlan(pending.sortedBy { folderOf(it.path) }, skipped)
    }

    fun scan(root: File, old: LibraryCache, progress: (done: Int, total: Int) -> Unit = { _, _ -> }): ScanResult {
        val sameRoot = old.root == root.absolutePath
        // Path absolut, jadi cache dari folder yang dipilih sebelumnya tetap bisa dipakai.
        val cached = (old.others + old.tracks).associateBy { it.path }
        val files = listAudio(root)
        val out = ArrayList<Track>(files.size)
        files.forEachIndexed { i, f ->
            val c = cached[f.absolutePath]
            val t = if (c != null && c.size == f.length() && c.lastModified == f.lastModified()) {
                // .lrc can be added/removed without touching the song file.
                val u = c.copy(hasLrc = Lrc.sidecarFor(f).exists())
                // Checked by older playability checks (or none): check again. AIFF is re-read for its length.
                when {
                    u.readError != null -> u
                    u.probe < Playability.VERSION && Playability.isAiff(u) -> TagIO.read(f)
                    else -> u.let { if (it.probe >= Playability.VERSION) it else it.copy(playIssue = Playability.check(f, it), probe = Playability.VERSION) }
                        .let { if (it.coverProbe >= CoverCheck.VERSION) it else it.copy(coverIssue = if (it.hasCover) TagIO.coverIssue(f) else null, coverProbe = CoverCheck.VERSION) }
                }
            } else TagIO.read(f)
            out += t
            progress(i + 1, files.size)
        }
        markCueFolders(out)
        val paths = out.map { it.path }.toSet()
        val rootPrefix = root.absolutePath.trimEnd('/') + "/"
        // Scan pertama di folder ini tidak menandai semuanya sebagai "baru".
        val seenHere = old.seen.any { it.startsWith(rootPrefix) }
        val newPaths = if (seenHere) paths - old.seen else emptySet()
        // Lagu yang dulu ada di folder ini tapi sudah hilang dilupakan; folder lain dibiarkan.
        val seen = old.seen.filterTo(HashSet()) { !it.startsWith(rootPrefix) } + paths
        val sorted = out.sortedWith(ORDER)
        val fresh = (if (sameRoot) old.fresh.intersect(paths) else emptySet()) + newPaths
        val checked = old.checked.filterKeys { !it.startsWith(rootPrefix) || it in paths }
        val others = (old.others + if (sameRoot) emptyList() else old.tracks)
            .filter { !it.path.startsWith(rootPrefix) }
            .distinctBy { it.path }
        return ScanResult(sorted, newPaths, LibraryCache(root.absolutePath, sorted, seen, fresh, checked, others))
    }
}
