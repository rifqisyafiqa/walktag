package walktag.core

import java.io.File

/**
 * Plans moving songs into  <music folder>/Artist/Album/song.
 * Only reads the disk; the app shows the plan as a preview and moves files after the user confirms.
 */
object Organizer {
    /** Songs from one current folder that go to one new folder. */
    class Group(
        val source: String,
        val target: String,
        val tracks: List<Track>,
        /** Other files that go along: lyrics (.lrc/.txt), and covers/booklets when the whole folder moves. */
        val extras: List<String>,
        /** The folder holds exactly this one album: move (and rename) the folder itself. */
        val wholeFolder: Boolean,
    ) {
        val key: String get() = "$source→$target"
        val bytes: Long get() = tracks.sumOf { it.size }
    }

    class Skip(val track: Track, val reason: String)

    class Plan(val root: String, val groups: List<Group>, val inPlace: Int, val skipped: List<Skip>) {
        val moveCount: Int get() = groups.sumOf { it.tracks.size }
    }

    const val VARIOUS = "Various Artists"
    private val FEAT = Regex("""\s*[(\[]?\s*\b(feat\.?|ft\.?|featuring)\s.*$""", RegexOption.IGNORE_CASE)
    private val DISC = Regex("""^(cd|disc|disk)\s*[-_.]?\s*\d+\b.*$""", RegexOption.IGNORE_CASE)
    private val BAD = Regex("""[\\/:*?"<>|\u0000-\u001f]""")
    private val SIDECAR = setOf("lrc", "txt")

    /** Safe folder name for exFAT/FAT32 memory cards. */
    fun clean(name: String): String =
        name.replace(BAD, "_").replace(Regex("\\s+"), " ").trim().trimEnd('.', ' ').take(120).trim()

    /** "Drake feat. Rihanna" → "Drake". */
    fun primaryArtist(a: String): String = a.replace(FEAT, "").trim()

    private fun key(s: String) = s.lowercase()

    private class Want(val t: Track, val artist: String, val album: String, val disc: String?)

    fun plan(root: File, tracks: List<Track>): Plan {
        val rootPath = root.absolutePath.trimEnd('/', '\\').replace('\\', '/')
        val inRoot = tracks.filter { it.path.startsWith("$rootPath/") }
        val skipped = mutableListOf<Skip>()

        // 1) Artist and album for each song.
        val sameAlbum = inRoot.filter { it.readError == null }
            .groupBy { Library.folderOf(it.path) to key(it.album.trim()) }
        val wants = mutableListOf<Want>()
        for (t in inRoot) {
            if (t.readError != null) { skipped += Skip(t, "Corrupt file"); continue }
            val album = clean(t.album)
            if (album.isEmpty()) { skipped += Skip(t, "No album tag"); continue }
            var artist = clean(primaryArtist(t.albumArtist))
            if (artist.isEmpty()) {
                // No album artist: use the artist most songs of this album share, or "Various Artists".
                val same = sameAlbum[Library.folderOf(t.path) to key(t.album.trim())].orEmpty()
                val names = same.map { clean(primaryArtist(it.artist)) }.filter { it.isNotEmpty() }
                val top = names.groupingBy { key(it) }.eachCount().maxByOrNull { it.value }
                artist = when {
                    top == null -> ""
                    top.value * 2 >= same.size -> names.first { key(it) == top.key }
                    else -> VARIOUS
                }
            }
            if (artist.isEmpty()) { skipped += Skip(t, "No artist tag"); continue }
            val here = Library.folderOf(t.path).substringAfterLast('/')
            wants += Want(t, artist, album, here.takeIf { DISC.matches(it) })
        }

        // 2) One spelling per artist and per album; folders that already exist win.
        fun existingDirs(dir: File): Map<String, String> =
            dir.listFiles()?.filter { it.isDirectory }?.associate { key(it.name) to it.name }.orEmpty()
        val rootDirs = existingDirs(root)
        val artistName = wants.groupBy { key(it.artist) }.mapValues { (k, ws) ->
            rootDirs[k] ?: ws.groupingBy { it.artist }.eachCount().maxBy { it.value }.key
        }
        val albumDirsCache = HashMap<String, Map<String, String>>()
        val albumName = wants.groupBy { key(it.artist) to key(it.album) }.mapValues { (k, ws) ->
            val a = artistName.getValue(k.first)
            val existing = albumDirsCache.getOrPut(a) { existingDirs(File(root, a)) }
            existing[k.second] ?: ws.groupingBy { it.album }.eachCount().maxBy { it.value }.key
        }
        fun targetOf(w: Want): String {
            val a = artistName.getValue(key(w.artist))
            val al = albumName.getValue(key(w.artist) to key(w.album))
            return "$rootPath/$a/$al" + (w.disc?.let { "/$it" } ?: "")
        }

        // 3) Group by current folder.
        var inPlace = 0
        val groups = mutableListOf<Group>()
        val taken = HashSet<String>()
        val audioByFolder = inRoot.groupBy { Library.folderOf(it.path) }
        for ((source, ws) in wants.groupBy { Library.folderOf(it.t.path) }.toSortedMap()) {
            val moving = ws.filter { !targetOf(it).equals(source, ignoreCase = true) }
            inPlace += ws.size - moving.size
            if (moving.isEmpty()) continue
            val targets = moving.map { targetOf(it) }.distinct()
            val allAudioMoves = moving.size == audioByFolder[source].orEmpty().size
            val hasAudioBelow = inRoot.any { it.path.startsWith("$source/") && Library.folderOf(it.path) != source }
            val files = File(source).listFiles().orEmpty()
            val single = targets.singleOrNull()
            if (single != null && allAudioMoves && !hasAudioBelow && source != rootPath &&
                !File(single).exists() && !single.startsWith("$source/") && key(single) !in taken
            ) {
                // Whole album folder: move the folder (lyrics, covers, scans and all).
                val extras = File(source).walkTopDown().filter { it.isFile && !AudioExt.isAudio(it.name) }.map { it.path.replace('\\', '/') }.toList()
                groups += Group(source, single, moving.map { it.t }, extras, wholeFolder = true)
                taken += key(single)
                continue
            }
            for ((target, tw) in moving.groupBy { targetOf(it) }) {
                val ok = mutableListOf<Track>()
                val extras = mutableListOf<String>()
                for (w in tw) {
                    val dest = "$target/${w.t.fileName}"
                    if (File(dest).exists() || !taken.add(key(dest))) {
                        skipped += Skip(w.t, "A file with this name is already in ${target.removePrefix("$rootPath/")}")
                        continue
                    }
                    ok += w.t
                    val base = key(w.t.baseName)
                    files.filter { it.isFile && key(it.nameWithoutExtension) == base && it.extension.lowercase() in SIDECAR }
                        .forEach { if (!File(target, it.name).exists() && taken.add(key("$target/${it.name}"))) extras += it.path.replace('\\', '/') }
                }
                if (ok.isEmpty()) continue
                // Everything in this folder goes to one album: covers, .cue and the like go too.
                if (single != null && allAudioMoves && !hasAudioBelow) {
                    files.filter { it.isFile && !AudioExt.isAudio(it.name) && it.extension.lowercase() !in SIDECAR }
                        .forEach { if (!File(target, it.name).exists() && taken.add(key("$target/${it.name}"))) extras += it.path.replace('\\', '/') }
                }
                groups += Group(source, target, ok, extras, wholeFolder = false)
            }
        }
        return Plan(rootPath, groups.sortedBy { key(it.target) }, inPlace, skipped)
    }
}
