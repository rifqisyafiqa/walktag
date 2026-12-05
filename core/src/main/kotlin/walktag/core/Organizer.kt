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

    private fun rootPathOf(root: File) = root.absolutePath.trimEnd('/', '\\').replace('\\', '/')

    /** Steps shared by [plan] and [planImport]: artist & album per song, one spelling each, target folder. */
    private fun resolve(root: File, candidates: List<Track>, skipped: MutableList<Skip>, skipUnplayable: Boolean): Pair<List<Want>, (Want) -> String> {
        val rootPath = rootPathOf(root)
        // 1) Artist and album for each song.
        val sameAlbum = candidates.filter { it.readError == null }
            .groupBy { Library.folderOf(it.path) to key(it.album.trim()) }
        val wants = mutableListOf<Want>()
        for (t in candidates) {
            if (t.readError != null) { skipped += Skip(t, "Corrupt file"); continue }
            if (skipUnplayable && t.playIssue != null) { skipped += Skip(t, "May not play (${t.playIssue})"); continue }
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
        return wants to ::targetOf
    }

    fun plan(root: File, tracks: List<Track>): Plan {
        val rootPath = rootPathOf(root)
        val inRoot = tracks.filter { it.path.startsWith("$rootPath/") }
        val skipped = mutableListOf<Skip>()
        val (wants, targetOf) = resolve(root, inRoot, skipped, skipUnplayable = false)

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

    private val IMAGES = setOf("jpg", "jpeg", "png")

    /**
     * Plan copying songs from outside the music folder (e.g. Download) into Artist/Album folders.
     * Files are copied one by one; a song whose name is already taken at the destination is skipped,
     * so nothing in the library is ever overwritten. Unplayable files are not imported.
     */
    fun planImport(root: File, incoming: List<Track>): Plan {
        val rootPath = rootPathOf(root)
        val outside = incoming.filter { !it.path.startsWith("$rootPath/") }
        val skipped = mutableListOf<Skip>()
        val (wants, targetOf) = resolve(root, outside, skipped, skipUnplayable = true)
        val groups = mutableListOf<Group>()
        val taken = HashSet<String>()
        for ((source, ws) in wants.groupBy { Library.folderOf(it.t.path) }.toSortedMap()) {
            val files = File(source).listFiles().orEmpty()
            for ((target, tw) in ws.groupBy { targetOf(it) }) {
                val ok = mutableListOf<Track>()
                val extras = mutableListOf<String>()
                for (w in tw) {
                    val dest = "$target/${w.t.fileName}"
                    if (File(dest).exists()) { skipped += Skip(w.t, "Already in your library"); continue }
                    if (!taken.add(key(dest))) { skipped += Skip(w.t, "Same file name twice in this import"); continue }
                    ok += w.t
                    val base = key(w.t.baseName)
                    files.filter { it.isFile && key(it.nameWithoutExtension) == base && it.extension.lowercase() in SIDECAR }
                        .forEach { if (!File(target, it.name).exists() && taken.add(key("$target/${it.name}"))) extras += it.path.replace('\\', '/') }
                }
                if (ok.isEmpty()) continue
                // Album art that sits next to the songs (cover.jpg, folder.jpg…).
                files.filter { it.isFile && it.extension.lowercase() in IMAGES }
                    .forEach { if (!File(target, it.name).exists() && taken.add(key("$target/${it.name}"))) extras += it.path.replace('\\', '/') }
                groups += Group(source, target, ok, extras, wholeFolder = false)
            }
        }
        return Plan(rootPath, groups.sortedBy { key(it.target) }, 0, skipped)
    }
}
