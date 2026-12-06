package walktag.app

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import walktag.core.AlbumApply
import walktag.core.AlbumFields
import walktag.core.Cover
import walktag.core.CoverChange
import walktag.core.CoverCheck
import walktag.core.DuplicateGroup
import walktag.core.Duplicates
import walktag.core.Genres
import walktag.core.AudioExt
import walktag.core.Http
import walktag.core.ITunes
import walktag.core.Imports
import walktag.core.Library
import walktag.core.LibraryCache
import walktag.core.LocalAssets
import walktag.core.Lrc
import walktag.core.LrcLib
import walktag.core.LyricsResult
import walktag.core.Match
import walktag.core.Missing
import walktag.core.NameGuess
import walktag.core.OnlineMeta
import walktag.core.Organizer
import walktag.core.TagEdit
import walktag.core.TagIO
import walktag.core.Track
import java.io.File

enum class Screen { HOME, EDITOR, DUPLICATES, GENRES, BROKEN, ORGANIZE, IMPORT }

/** A folder that holds corrupt files (files that can't be opened as audio). */
class BrokenFolder(val folder: String, val broken: List<Track>, val audioCount: Int) {
    val brokenBytes: Long get() = broken.sumOf { it.size }
    val goodCount: Int get() = audioCount - broken.size
    /** Most songs are broken → deleting the whole folder makes sense. */
    val suggestFolder: Boolean get() = broken.size * 2 >= audioCount
}

/** The file can't be read as audio (corrupt / wrong format); the original is left untouched. */
class InvalidAudio(msg: String?) : java.io.IOException(msg)
enum class Filter(val label: String) { INCOMPLETE("Incomplete"), NEW("New"), ALL("All") }

/** The music player whose library is kept up to date after every change. */
enum class Player(val label: String, val pkg: String?, val note: String) {
    SONY("Sony Music player", Storage.SONY_PLAYER, "Reads Android's media library, which is updated right after each change."),
    POWERAMP("Poweramp", Storage.POWERAMP, "Poweramp is asked to rescan changed files right after each change."),
    OTHER("Other player", null, "Android's media library is updated after each change; most players read it."),
}

/** How often the music folder is scanned automatically when the app is opened. */
val SCAN_CHOICES = listOf(0 to "Every time the app opens", 1 to "Once a day", 7 to "Once a week", 30 to "Once a month", -1 to "Only when I tap ⟳")

class Settings(private val ctx: Context) {
    private val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    var country: String
        get() = p.getString("country", "ID")!!
        set(v) = p.edit().putString("country", v).apply()
    var writeLrc: Boolean
        get() = p.getBoolean("writeLrc", true)
        set(v) = p.edit().putBoolean("writeLrc", v).apply()
    var embedLyrics: Boolean
        get() = p.getBoolean("embedLyrics", true)
        set(v) = p.edit().putBoolean("embedLyrics", v).apply()
    /** Songs without lyrics count as "incomplete" (off: many songs are instrumental / have no lyrics online). */
    var requireLyrics: Boolean
        get() = p.getBoolean("requireLyrics", true)
        set(v) = p.edit().putBoolean("requireLyrics", v).apply()
    /** Days between automatic scans; 0 = every open, -1 = manual only. */
    var scanEveryDays: Int
        get() = p.getInt("scanEveryDays", 7)
        set(v) = p.edit().putInt("scanEveryDays", v).apply()
    var lastScan: Long
        get() = p.getLong("lastScan", 0)
        set(v) = p.edit().putLong("lastScan", v).apply()
    /** Folders checked for downloaded (DRM-free) music to import, one per line; null = the defaults. */
    var importDirs: String?
        get() = p.getString("importDirs", null)
        set(v) = p.edit().putString("importDirs", v).apply()
    /** Delete the downloaded copy once it's safely in the music folder. */
    var importDelete: Boolean
        get() = p.getBoolean("importDelete", true)
        set(v) = p.edit().putBoolean("importDelete", v).apply()
    /** After each scan, delete folders in the music folder that hold no files at all. */
    var cleanEmptyFolders: Boolean
        get() = p.getBoolean("cleanEmptyFolders", true)
        set(v) = p.edit().putBoolean("cleanEmptyFolders", v).apply()
    /** After each scan, rewrite album covers that some players can't show (see [CoverCheck]). */
    var fixCovers: Boolean
        get() = p.getBoolean("fixCovers", true)
        set(v) = p.edit().putBoolean("fixCovers", v).apply()
    var player: Player
        get() = p.getString("player", null)?.let { runCatching { Player.valueOf(it) }.getOrNull() }
            ?: if (Storage(ctx).isInstalled(Storage.SONY_PLAYER)) Player.SONY else Player.OTHER
        set(v) = p.edit().putString("player", v.name).apply()
}

/** Editor form for one song. */
class EditorState(val track: Track) {
    var title by mutableStateOf(track.title)
    var artist by mutableStateOf(track.artist)
    var album by mutableStateOf(track.album)
    var albumArtist by mutableStateOf(track.albumArtist)
    var year by mutableStateOf(track.year)
    var trackNo by mutableStateOf(track.trackNo)
    var genre by mutableStateOf(track.genre)
    var lyrics by mutableStateOf("")
    var coverBitmap by mutableStateOf<Bitmap?>(null)
    var coverChange by mutableStateOf<CoverChange>(CoverChange.Keep)
    var busy by mutableStateOf<String?>(null)
    var metaResults by mutableStateOf<List<OnlineMeta>?>(null)
    var lyricResults by mutableStateOf<List<LyricsResult>?>(null)
    var dirty by mutableStateOf(false)
    /** The online result picked last (used to fetch the album's track list). */
    var pickedMeta by mutableStateOf<OnlineMeta?>(null)
    /** On save, also apply album / album artist / year / genre / cover to the other songs in this folder. */
    var applyToFolder by mutableStateOf(false)
    /** Shown when cover/lyrics were filled from files in the song's folder. */
    var localNote by mutableStateOf<String?>(null)
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val storage = Storage(app)
    val settings = Settings(app)
    private val cacheFile = File(app.filesDir, "library.json")
    /** Edited copies + target journal (app-private storage, not cleared like cache). */
    private val pendingDir = File(app.filesDir, "pending").apply { mkdirs() }
    private val processStart = System.currentTimeMillis() - 1000

    var screen by mutableStateOf(Screen.HOME)
    var rootPath by mutableStateOf(storage.rootPath)
    var tracks by mutableStateOf<List<Track>>(emptyList())
    var fresh by mutableStateOf<Set<String>>(emptySet())
    var scanning by mutableStateOf(false)
    var progress by mutableStateOf(0 to 0)
    var filter by mutableStateOf(Filter.INCOMPLETE)
    var query by mutableStateOf("")
    var message by mutableStateOf<String?>(null)
    var editor by mutableStateOf<EditorState?>(null)
    var duplicates by mutableStateOf<List<DuplicateGroup>>(emptyList())
    var dupSelected by mutableStateOf<Set<String>>(emptySet())
    var batch by mutableStateOf<String?>(null)
    /** Mirrors the setting so the list updates as soon as it changes. */
    var requireLyrics by mutableStateOf(settings.requireLyrics)
    var lastScan by mutableStateOf(settings.lastScan)
    /** Bumped whenever the "already searched" history changes, so the UI recounts. */
    var checkedVersion by mutableStateOf(0)
    private var batchJob: Job? = null
    private var cache = LibraryCache()
    /** Done once library.json is read: a scan must start from it, or every song looks already seen. */
    private val cacheLoaded = kotlinx.coroutines.CompletableDeferred<Unit>()

    init {
        TagIO.configure(android = true)
        Http.userAgent = "WalkTag/0.4 (Android)"
        viewModelScope.launch(Dispatchers.IO) {
            try {
                cache = Library.loadCache(cacheFile)
                if (cache.root == rootPath) withContext(Dispatchers.Main) { tracks = cache.tracks; fresh = cache.fresh }
            } finally { cacheLoaded.complete(Unit) }
        }
    }

    fun isIncomplete(t: Track): Boolean =
        t.missing().any { it != Missing.LYRICS || requireLyrics }

    fun visibleTracks(): List<Track> {
        val q = query.trim().lowercase()
        return tracks.filter {
            when (filter) {
                Filter.INCOMPLETE -> isIncomplete(it)
                Filter.NEW -> it.path in fresh
                Filter.ALL -> true
            }
        }.filter { q.isEmpty() || "${it.title} ${it.artist} ${it.album} ${it.fileName}".lowercase().contains(q) }
    }

    fun onFolderPicked(uri: Uri) {
        storage.takeGrant(uri)
        rootPath = storage.rootPath
        tracks = emptyList(); fresh = emptySet()
        rescan()
    }

    /** A rescan postponed because something is writing files. */
    private var rescanPending = false
    private var scanJob: Job? = null

    /** Work that writes/deletes files: wait for a running scan first. */
    private fun launchBatch(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit): Job {
        val scan = scanJob
        return viewModelScope.launch {
            if (scan?.isActive == true) { batch = "Waiting for the scan to finish…"; scan.join() }
            block()
        }
    }

    /** Called when the app is opened: scan only when the last scan is older than the chosen interval. */
    fun rescanIfDue() {
        if (rootPath == null) return
        val days = settings.scanEveryDays
        val last = settings.lastScan
        val due = last == 0L || days == 0 || days > 0 && System.currentTimeMillis() - last >= days * 86_400_000L
        if (due) rescan()
        else if (batchJob?.isActive != true) viewModelScope.launch(Dispatchers.IO) {
            val n = runCatching { recoverPending() }.getOrDefault(0)
            if (n > 0) withContext(Dispatchers.Main) { message = "$n file(s) restored from an interrupted save" }
        }
    }

    fun rescan() {
        val root = rootPath ?: return
        if (scanning) return
        // Don't scan while files are being overwritten: a half-written file could look corrupt.
        if (batchJob?.isActive == true) {
            if (!rescanPending) {
                rescanPending = true
                val job = batchJob
                viewModelScope.launch { job?.join(); rescanPending = false; rescan() }
            }
            return
        }
        scanning = true
        scanJob = viewModelScope.launch {
            try {
                cacheLoaded.await()
                var emptied = 0
                val res = withContext(Dispatchers.IO) {
                    val recovered = recoverPending()
                    if (recovered > 0) withContext(Dispatchers.Main) { message = "$recovered file(s) restored from an interrupted save" }
                    val r = Library.scan(File(root), cache) { d, t -> if (d % 10 == 0 || d == t) progress = d to t }
                    if (settings.cleanEmptyFolders) emptied = cleanEmptyFolders(root)
                    r
                }
                // Songs checked while the scan was running must stay in the history.
                cache = res.cache.copy(checked = cache.checked + res.cache.checked)
                saveCacheNow()
                tracks = res.tracks
                fresh = res.fresh
                lastScan = System.currentTimeMillis(); settings.lastScan = lastScan
                if (res.newPaths.isNotEmpty()) message = "${res.newPaths.size} new song(s) found"
                val broken = res.tracks.count { it.readError != null || it.playIssue != null }
                if (broken > 0 && res.newPaths.isEmpty()) message = "$broken file(s) are corrupt or may not play. Tap the red bar to review."
                if (emptied > 0) message = listOfNotNull(message.takeIf { res.newPaths.isNotEmpty() || broken > 0 }, "$emptied empty folder(s) removed").joinToString(". ")
                if (res.tracks.isEmpty()) message = "No music files in this folder"
                val covers = coverTodo()
                if (covers.isNotEmpty()) {
                    if (settings.fixCovers) fixCovers(covers, auto = true)
                    else if (message == null) message = "${covers.size} song(s) have a cover some players can't show. Turn on cover fixing in Settings."
                }
            } catch (e: Throwable) {
                message = "Scan failed: ${e.message}"
            } finally {
                scanning = false
            }
        }
    }

    // ---------------- Covers every player can show ----------------

    /**
     * Songs whose album cover some player won't show: the embedded picture itself ([CoverCheck]),
     * a CUE album folder without cover.jpg, or a song without cover in an album whose other songs have one.
     */
    fun coverTodo(): List<Track> = tracks.filter {
        it.readError == null && (it.coverProblem != null || !it.hasCover && Library.coverDonor(it, tracks) != null)
    }

    /** From the menu: fix now, also songs that failed before. */
    fun fixCoversNow() {
        val todo = coverTodo()
        if (todo.isEmpty()) message = "Every album cover can already be shown by all players" else fixCovers(todo)
    }

    /** Songs that couldn't be fixed this session (unreadable picture, file that can't be written): not retried. */
    private val coverFailed = HashSet<String>()

    /**
     * Rewrite covers so every player shows them: a ≤600 px baseline JPEG marked as front cover,
     * cover.jpg next to CUE sheets, and the album's cover for songs of the album that have none.
     * FLAC audio data is checked to be unchanged before a file is replaced.
     */
    fun fixCovers(todo: List<Track> = coverTodo(), auto: Boolean = false) {
        if (batchJob?.isActive == true) return
        val list = todo.filter { auto.not() || "${it.path}|${it.lastModified}" !in coverFailed }
        if (list.isEmpty()) return
        batchJob = launchBatch {
            var fixed = 0; var failed = 0
            fun fail(t: Track) { failed++; coverFailed += "${t.path}|${t.lastModified}" }
            // 1. cover.jpg for CUE albums, taken from the cover inside the file.
            val cueFolders = list.filter { it.cueNoFolderCover && it.hasCover }.groupBy { Library.folderOf(it.path) }
            for ((folder, ts) in cueFolders) {
                batch = "Adding cover.jpg: ${folder.substringAfterLast('/')}"
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = TagIO.readFrontCover(File(ts.first().path)) ?: error("no picture")
                        val c = Images.toWalkmanCover(bytes) ?: error("unreadable picture")
                        val tmp = File(getApplication<Application>().cacheDir, "cover-${System.nanoTime()}.jpg")
                        try { tmp.writeBytes(c.bytes); storage.copyIn(tmp, "$folder/cover.jpg") } finally { tmp.delete() }
                        storage.mediaScan(listOf("$folder/cover.jpg"))
                    }.isSuccess
                }
                if (ok) { fixed++; updateTracks(tracks.filter { Library.folderOf(it.path) == folder }.map { it.copy(cueNoFolderCover = false) }, artChanged = true) }
                else ts.forEach { fail(it) }
            }
            // 2. Embedded covers that are too big, PNG, progressive or not marked as front cover.
            val bad = list.filter { it.coverIssue != null }
            bad.forEachIndexed { i, t ->
                batch = "Fixing covers ${i + 1}/${bad.size}: ${t.displayTitle}"
                try {
                    val r = withContext(Dispatchers.IO) {
                        val bytes = TagIO.readFrontCover(File(t.path)) ?: throw InvalidAudio("no picture")
                        val c = Images.toWalkmanCover(bytes) ?: throw InvalidAudio("unreadable picture")
                        saveTrack(t, TagEdit(cover = CoverChange.Set(c)), null, verifyAudio = true)
                    }
                    updateTracks(listOf(r), artChanged = true); fixed++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) { fail(t) }
            }
            // 3. Songs without cover in an album whose other songs have one.
            val bare = list.filter { !it.hasCover }
            bare.forEachIndexed { i, t ->
                batch = "Sharing album covers ${i + 1}/${bare.size}: ${t.displayTitle}"
                try {
                    val r = withContext(Dispatchers.IO) { localOne(t, fillCover = true, fillLyrics = false) }
                    if (r != null) { updateTracks(listOf(r), artChanged = true); fixed++ } else fail(t)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) { fail(t) }
            }
            batch = null
            if (fixed > 0 || !auto) message = buildString {
                append("Covers fixed for $fixed song(s)/folder(s) so every player can show them")
                if (failed > 0) append(", $failed couldn't be fixed")
            }
        }
    }

    /** Delete every folder in the music folder that holds no files. Returns how many were removed. */
    private fun cleanEmptyFolders(root: String): Int =
        Library.emptyFolders(File(root), olderThan = System.currentTimeMillis() - 10 * 60_000L).count { d -> runCatching { storage.deleteTree(d.path) }.isSuccess && !d.exists() }

    private fun updateTracks(changed: List<Track>, removed: Set<String> = emptySet(), handled: Set<String> = emptySet(), artChanged: Boolean = false) {
        val byPath = changed.associateBy { it.path }
        tracks = tracks.filter { it.path !in removed }.map { byPath[it.path] ?: it }
        fresh = fresh - removed - handled
        cache = cache.copy(tracks = tracks, fresh = fresh, seen = cache.seen - removed)
        saveCacheNow()
        refreshPlayer(artChanged)
    }

    // ---------------- Music player ----------------

    var player by mutableStateOf(settings.player)
    private var playerJob: Job? = null
    /** A cover was rewritten: Poweramp only shows the new one after a full rescan. */
    private var playerFullRescan = false

    /**
     * Android's media library is updated per file right after each save ([Storage.mediaScan]).
     * Poweramp keeps its own library: ask it to rescan once changes settle (one request per batch).
     */
    private fun refreshPlayer(artChanged: Boolean = false) {
        if (player != Player.POWERAMP) return
        if (artChanged) playerFullRescan = true
        playerJob?.cancel()
        playerJob = viewModelScope.launch {
            delay(if (batchJob?.isActive == true) 15_000 else 2_000)
            val full = playerFullRescan
            playerFullRescan = false
            withContext(Dispatchers.IO) { storage.powerampRescan(full) }
        }
    }

    fun choosePlayer(p: Player) { player = p; settings.player = p }

    /** Players from [Player] that are installed (plus "Other"). */
    fun availablePlayers(): List<Player> = Player.entries.filter { it.pkg == null || storage.isInstalled(it.pkg) }

    // ---------------- Editor ----------------

    fun openEditor(t: Track) {
        val st = EditorState(t)
        editor = st
        screen = Screen.EDITOR
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val f = File(t.path)
                val lrc = Lrc.sidecarFor(f)
                val lyr = if (lrc.exists()) runCatching { lrc.readText().removePrefix("﻿") }.getOrDefault("") else TagIO.readEmbeddedLyrics(f)
                val cover = TagIO.readCover(f)?.let { Images.decodeThumb(it) }
                withContext(Dispatchers.Main) { st.lyrics = lyr.replace("\r\n", "\n"); st.coverBitmap = cover }
                // No lyrics/cover yet? Use what's already in the song's folder (saved only on SAVE).
                val notes = mutableListOf<String>()
                if (lyr.isBlank()) {
                    val txt = LocalAssets.lrcAnyCase(f)?.let { runCatching { it.readText().removePrefix("﻿") }.getOrNull() }
                        ?: LocalAssets.lyricsFor(f)
                    if (!txt.isNullOrBlank()) {
                        withContext(Dispatchers.Main) { st.lyrics = txt.replace("\r\n", "\n"); st.dirty = true }
                        notes += "lyrics"
                    }
                }
                if (cover == null && t.readError == null) {
                    val img = f.parentFile?.let { LocalAssets.coverFor(it) }
                    val c = img?.let { runCatching { Images.toWalkmanCover(it.readBytes()) }.getOrNull() }
                    if (c != null) {
                        val thumb = Images.decodeThumb(c.bytes)
                        withContext(Dispatchers.Main) { st.coverChange = CoverChange.Set(c); st.coverBitmap = thumb; st.dirty = true }
                        notes += "cover (${img.name})"
                    }
                }
                if (notes.isNotEmpty()) withContext(Dispatchers.Main) {
                    st.localNote = "Found in the song's folder: ${notes.joinToString(" & ")}. Tap SAVE to add it."
                }
            }
            // Fill blanks with a guess from the file name (not saved until the user taps Save).
            if (t.title.isBlank()) {
                val g = NameGuess.fromFileName(t.fileName)
                st.title = g.title
                if (st.artist.isBlank()) st.artist = g.artist
                if (st.trackNo.isBlank()) st.trackNo = g.trackNo
                st.dirty = true
            }
        }
    }

    fun closeEditor() { editor = null; screen = Screen.HOME }

    /** Other songs in the same folder (one album). */
    fun folderSiblings(t: Track): List<Track> {
        val folder = Library.folderOf(t.path)
        return tracks.filter { it.path != t.path && Library.folderOf(it.path) == folder }
    }

    fun setCoverFromBytes(bytes: ByteArray) {
        val st = editor ?: return
        viewModelScope.launch {
            val cover = withContext(Dispatchers.Default) { Images.toWalkmanCover(bytes) }
            if (cover == null) { message = "Couldn't read the image"; return@launch }
            st.coverChange = CoverChange.Set(cover)
            st.coverBitmap = Images.decodeThumb(cover.bytes)
            st.dirty = true
        }
    }

    fun setCoverFromUri(uri: Uri) {
        viewModelScope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching { getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            }
            if (bytes == null) message = "Couldn't open the image" else setCoverFromBytes(bytes)
        }
    }

    fun removeCover() {
        val st = editor ?: return
        st.coverChange = CoverChange.Remove; st.coverBitmap = null; st.dirty = true
    }

    fun searchMeta() {
        val st = editor ?: return
        val term = listOf(st.artist, st.title).filter { it.isNotBlank() }.joinToString(" ")
            .ifBlank { NameGuess.fromFileName(st.track.fileName).let { "${it.artist} ${it.title}" } }
        st.busy = "Searching tags…"
        viewModelScope.launch {
            try {
                st.metaResults = withContext(Dispatchers.IO) {
                    ITunes.search(term, settings.country).ifEmpty { if (settings.country != "US") ITunes.search(term, "US") else emptyList() }
                }
                if (st.metaResults.isNullOrEmpty()) message = "Nothing found for \"$term\""
            } catch (e: Throwable) {
                message = "Search failed (check Wi-Fi): ${e.message}"
            } finally { st.busy = null }
        }
    }

    fun applyMeta(m: OnlineMeta, withCover: Boolean) {
        val st = editor ?: return
        st.metaResults = null
        st.pickedMeta = m
        // An online result is one album: tick "whole folder" when the folder looks like a single album
        // (other songs' album empty / the same). Mixed folders are not ticked automatically.
        val sib = folderSiblings(st.track)
        val albums = (sib + st.track).map { it.album.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        if (sib.isNotEmpty() && sib.size <= 60 && (albums - m.album.trim().lowercase()).size <= 1) st.applyToFolder = true
        st.title = m.title; st.artist = m.artist; st.album = m.album; st.albumArtist = m.albumArtist
        if (m.year.isNotBlank()) st.year = m.year
        if (m.trackNo.isNotBlank()) st.trackNo = m.trackNo
        if (m.genre.isNotBlank()) st.genre = Genres.tidy(m.genre)
        st.dirty = true
        if (withCover && m.coverUrl.isNotBlank()) {
            st.busy = "Downloading cover…"
            viewModelScope.launch {
                val bytes = withContext(Dispatchers.IO) { runCatching { Http.get(m.coverUrl).takeIf { it.first == 200 }?.second }.getOrNull() }
                st.busy = null
                if (bytes == null) message = "Couldn't download the cover" else setCoverFromBytes(bytes)
            }
        }
    }

    fun searchLyrics() {
        val st = editor ?: return
        st.busy = "Searching lyrics…"
        viewModelScope.launch {
            try {
                val list = withContext(Dispatchers.IO) {
                    val exact = runCatching { LrcLib.find(st.artist, st.title, st.album, st.track.durationSec) }.getOrNull()
                    val others = runCatching { LrcLib.search(st.artist, st.title) }.getOrDefault(emptyList())
                    (listOfNotNull(exact) + others).filter { it.best.isNotBlank() }.distinctBy { it.id }.take(15)
                }
                if (list.isEmpty()) message = "No lyrics found" else st.lyricResults = list
            } catch (e: Throwable) {
                message = "Lyrics search failed: ${e.message}"
            } finally { st.busy = null }
        }
    }

    fun applyLyrics(r: LyricsResult) {
        val st = editor ?: return
        st.lyricResults = null
        st.lyrics = r.best
        st.dirty = true
    }

    fun saveEditor() {
        val st = editor ?: return
        val edit = TagEdit(
            title = st.title, artist = st.artist, album = st.album, albumArtist = st.albumArtist,
            year = st.year, trackNo = st.trackNo, genre = st.genre,
            lyrics = if (settings.embedLyrics) Lrc.toPlain(st.lyrics) else null,
            cover = st.coverChange,
        )
        st.busy = "Saving…"
        viewModelScope.launch {
            try {
                val updated = withContext(Dispatchers.IO) {
                    saveTrack(st.track, edit, if (settings.writeLrc) Lrc.withHeader(st.lyrics, st.title, st.artist, st.album) else null)
                }
                updateTracks(listOf(updated), handled = setOf(updated.path))
                message = "Saved: ${updated.displayTitle}"
                val siblings = if (st.applyToFolder) folderSiblings(st.track) else emptyList()
                closeEditor()
                if (siblings.isNotEmpty()) {
                    val fields = AlbumFields(st.album, st.albumArtist, st.artist, st.year, st.genre)
                    applyAlbum(siblings, fields, st.pickedMeta?.collectionId ?: 0, st.coverChange as? CoverChange.Set)
                }
            } catch (e: Throwable) {
                message = "Couldn't save: " + explainError(st.track, e)
            } finally { st.busy = null }
        }
    }

    /** A readable message for files that can't be read/written. */
    private fun explainError(t: Track, e: Throwable): String =
        if (t.readError != null || e is InvalidAudio)
            "${t.fileName} is corrupt / not a valid ${t.ext.uppercase()} file. Copy it again from the original source."
        else e.message ?: e.javaClass.simpleName

    /**
     * Apply the album fields to the other songs in the folder. When the album was picked from iTunes,
     * its track list fills empty titles/track numbers per file.
     */
    private fun applyAlbum(targets: List<Track>, fields: AlbumFields, collectionId: Long, cover: CoverChange.Set?) {
        if (batchJob?.isActive == true) { message = "Wait for the current task to finish"; return }
        batchJob = launchBatch {
            var ok = 0; val broken = mutableListOf<String>(); val failed = mutableListOf<String>()
            batch = "Fetching the album's track list…"
            val online = if (collectionId > 0) withContext(Dispatchers.IO) {
                runCatching { ITunes.albumTracks(collectionId, settings.country) }.getOrDefault(emptyList())
            } else emptyList()
            val matched = AlbumApply.match(targets.filter { it.readError == null }, online)
            targets.forEachIndexed { i, t ->
                batch = "Applying album ${i + 1}/${targets.size}: ${t.fileName}"
                if (t.readError != null) { broken += t.fileName; return@forEachIndexed }
                try {
                    val edit = AlbumApply.editFor(t, fields, matched[t.path], cover ?: CoverChange.Keep)
                    val r = withContext(Dispatchers.IO) { saveTrack(t, edit, null) }
                    updateTracks(listOf(r), handled = setOf(r.path)); ok++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: InvalidAudio) {
                    broken += t.fileName
                } catch (e: Throwable) {
                    failed += "${t.fileName}: ${e.message}"
                }
            }
            batch = null
            message = buildString {
                append("Album applied to ${ok + 1} songs")
                if (broken.isNotEmpty()) append("; ${broken.size} corrupt file(s) skipped (copy again from source): ${broken.take(3).joinToString()}")
                if (failed.isNotEmpty()) append("; failed: ${failed.first()}")
            }
        }
    }

    /** Finish overwrites that were interrupted (app killed/updated mid-save). */
    private fun recoverPending(): Int {
        var n = 0
        // Only leftovers from an earlier process; saves running now are not touched.
        pendingDir.listFiles { f -> f.name.endsWith(".target") && f.lastModified() < processStart }?.forEach { j ->
            val tmp = File(j.path.removeSuffix(".target"))
            val target = runCatching { j.readText().trim() }.getOrNull()
            runCatching {
                if (target != null && tmp.exists() && File(target).exists() && TagIO.read(tmp).readError == null) {
                    storage.replaceWith(target, tmp)
                    storage.mediaScan(listOf(target))
                    n++
                }
            }
            tmp.delete(); j.delete()
        }
        // Copies without a journal (failed before overwriting started) are discarded.
        pendingDir.listFiles()?.filter { it.lastModified() < processStart && !it.name.endsWith(".target") && !File(it.path + ".target").exists() }?.forEach { it.delete() }
        return n
    }

    /**
     * Write tags to a temporary copy, then overwrite the original (safe for microSD through SAF).
     * [lrcText] null = .lrc untouched; blank = delete the .lrc.
     */
    private fun saveTrack(t: Track, edit: TagEdit, lrcText: String?, verifyAudio: Boolean = false): Track {
        val src = File(t.path)
        // Poweramp keeps showing the old art until a full rescan.
        if (edit.cover != CoverChange.Keep) playerFullRescan = true
        val tmp = File(pendingDir, "edit-${System.nanoTime()}.${t.ext}")
        val journal = File(tmp.path + ".target")
        var keepForRecovery = false
        try {
            src.copyTo(tmp, overwrite = true)
            TagIO.write(tmp, edit)
            // Make sure the result is still valid audio before replacing the original.
            val check = TagIO.read(tmp)
            if (check.readError != null) throw InvalidAudio(check.readError)
            if (t.durationSec > 0 && kotlin.math.abs(check.durationSec - t.durationSec) > 5) throw InvalidAudio("length changed")
            if (verifyAudio && t.ext == "flac" && CoverCheck.flacAudioHash(tmp) != CoverCheck.flacAudioHash(src)) throw InvalidAudio("audio data changed")
            // Journal: if the app dies while overwriting, the overwrite is finished from this copy on next start.
            journal.writeText(t.path)
            keepForRecovery = true
            storage.replaceWith(t.path, tmp)
            keepForRecovery = false
        } catch (e: org.jaudiotagger.audio.exceptions.CannotReadException) {
            throw InvalidAudio(e.message)
        } finally {
            if (!keepForRecovery) { tmp.delete(); journal.delete() }
        }
        val lrcPath = Lrc.sidecarPath(t.path)
        if (lrcText != null) {
            if (lrcText.isBlank()) storage.delete(lrcPath) else storage.writeText(lrcPath, Lrc.normalize(lrcText))
        }
        // Update the music player's library right away.
        storage.mediaScan(listOf(t.path, lrcPath))
        return TagIO.read(src)
    }

    // ---------------- Auto-complete ----------------

    /** Already searched online (and the file hasn't changed since). */
    fun isChecked(t: Track): Boolean = Library.isChecked(cache, t)

    fun planAuto(targets: List<Track>, recheck: Boolean = false) = Library.planAuto(cache, targets, recheck)

    /** Forget the history so "Auto-complete" searches every song again. */
    fun forgetChecked() {
        cache = Library.forgetChecked(cache)
        checkedVersion++
        saveCacheNow()
        message = "History cleared; every song will be searched again"
    }

    /** One write queue: snapshots are saved in order and never overwrite each other. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val saveQueue = Dispatchers.IO.limitedParallelism(1)

    private fun saveCacheNow() {
        val snapshot = cache
        viewModelScope.launch(saveQueue) { Library.saveCache(cacheFile, snapshot) }
    }

    /** Offer to search online after the "from folder" step. */
    class OnlineOffer(val targets: List<Track>, val fillTags: Boolean, val fillCover: Boolean, val fillLyrics: Boolean, val recheck: Boolean, val localDone: Int)
    var onlineOffer by mutableStateOf<OnlineOffer?>(null)

    /**
     * Step 1: use covers & lyrics already in the song's folder (no internet).
     * Step 2: offer to search the internet for what's still missing ([onlineOffer]).
     */
    fun autoComplete(targets: List<Track>, fillTags: Boolean, fillCover: Boolean, fillLyrics: Boolean, recheck: Boolean = false) {
        if (batchJob?.isActive == true) return
        batchJob = launchBatch {
            var localOk = 0; var broken = 0
            if (fillCover || fillLyrics) {
                val need = targets.filter { it.readError == null && ((fillCover && !it.hasCover) || (fillLyrics && !it.hasLyrics)) }
                need.forEachIndexed { i, t ->
                    batch = "Checking folders ${i + 1}/${need.size}: ${t.displayTitle}"
                    try {
                        val r = withContext(Dispatchers.IO) { localOne(t, fillCover, fillLyrics) }
                        if (r != null) { updateTracks(listOf(r), handled = setOf(r.path)); localOk++ }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: InvalidAudio) { broken++ } catch (e: Throwable) { }
                }
            }
            // A song can get its cover from another song of the album that only got one just now.
            if (fillCover) localOk += shareAlbumCovers(targets)
            batch = null
            // Latest version of each song, then see what's still missing.
            val byPath = tracks.associateBy { it.path }
            val remaining = targets.mapNotNull { byPath[it.path] }.filter {
                it.readError == null && (
                    (fillTags && (it.title.isBlank() || it.artist.isBlank() || it.album.isBlank() || it.genre.isBlank())) ||
                        (fillCover && !it.hasCover) || (fillLyrics && !it.hasLyrics))
            }
            val pending = planAuto(remaining, recheck).pending
            val local = "From folders: $localOk song(s) completed" + if (broken > 0) ", $broken corrupt" else ""
            if (pending.isEmpty()) {
                message = local + if (remaining.isEmpty()) ". Everything is complete." else ". The rest was already searched online."
            } else {
                onlineOffer = OnlineOffer(pending, fillTags, fillCover, fillLyrics, recheck, localOk)
            }
        }
    }

    /** Use cover/lyrics from the song's folder. Null when there's nothing to use. */
    private fun localOne(t: Track, fillCover: Boolean, fillLyrics: Boolean): Track? {
        val f = File(t.path)
        var edit = TagEdit()
        var lrc: String? = null
        if (fillCover && !t.hasCover) {
            val img = f.parentFile?.let { LocalAssets.coverFor(it) }
            val cover = img?.let { runCatching { Images.toWalkmanCover(it.readBytes()) }.getOrNull() }
                ?: albumCover(t)
            if (cover != null) edit = edit.copy(cover = CoverChange.Set(cover))
        }
        if (fillLyrics && !t.hasLyrics) {
            val text = LocalAssets.lrcAnyCase(f)?.let { runCatching { it.readText().removePrefix("﻿") }.getOrNull() }
                ?: LocalAssets.lyricsFor(f)
            if (!text.isNullOrBlank()) {
                if (settings.embedLyrics) edit = edit.copy(lyrics = Lrc.toPlain(text))
                if (settings.writeLrc) lrc = Lrc.withHeader(text, t.title, t.artist, t.album)
            }
        }
        if (edit == TagEdit() && lrc == null) return null
        return saveTrack(t, edit, lrc)
    }

    /** The cover of another song of the same album (Poweramp shows an album without art when some songs have none). */
    private fun albumCover(t: Track): Cover? {
        val donor = Library.coverDonor(t, tracks) ?: return null
        val bytes = runCatching { TagIO.readCover(File(donor.path)) }.getOrNull() ?: return null
        return runCatching { Images.toWalkmanCover(bytes) }.getOrNull()
    }

    /** Give songs still without a cover the cover of their album (taken from another song). Returns how many. */
    private suspend fun shareAlbumCovers(targets: List<Track>): Int {
        val byPath = tracks.associateBy { it.path }
        val need = targets.mapNotNull { byPath[it.path] }.filter { !it.hasCover && it.readError == null }
        var n = 0
        need.forEachIndexed { i, t ->
            batch = "Sharing album covers ${i + 1}/${need.size}: ${t.displayTitle}"
            try {
                val r = withContext(Dispatchers.IO) { localOne(t, fillCover = true, fillLyrics = false) }
                if (r != null) { updateTracks(listOf(r), handled = setOf(r.path)); n++ }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) { }
        }
        return n
    }

    fun startOnline(o: OnlineOffer) {
        onlineOffer = null
        runOnline(o.targets, o.fillTags, o.fillCover, o.fillLyrics, o.localDone)
    }

    /** Search the internet for empty tags/cover/lyrics. Only fills what's empty. */
    private fun runOnline(todo: List<Track>, fillTags: Boolean, fillCover: Boolean, fillLyrics: Boolean, localDone: Int) {
        if (batchJob?.isActive == true || todo.isEmpty()) return
        val folders = todo.map { Library.folderOf(it.path) }.distinct()
        batchJob = launchBatch {
            var ok = 0; var notFound = 0; var failed = 0; var offline = 0; var broken = 0
            var folderIdx = 0; var lastFolder: String? = null
            var unsaved = 0
            try {
                todo.forEachIndexed { i, t ->
                    val folder = Library.folderOf(t.path)
                    if (folder != lastFolder) { folderIdx++; lastFolder = folder }
                    batch = "Completing ${i + 1}/${todo.size} · folder $folderIdx/${folders.size}: ${t.displayTitle}"
                    try {
                        val r = withContext(Dispatchers.IO) { autoOne(t, fillTags, fillCover, fillLyrics) }
                        r.track?.let { updateTracks(listOf(it), handled = setOf(it.path)) }
                        if (r.track != null) ok++ else if (!r.netError) notFound++
                        if (r.netError) offline++
                        else {
                            // Network trouble doesn't count as "searched" so it's tried again next time.
                            cache = Library.markChecked(cache, listOf(r.track ?: t))
                            checkedVersion++
                            if (++unsaved >= 20) { saveCacheNow(); unsaved = 0 }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: InvalidAudio) {
                        // Corrupt file: searching again won't help, so record it as searched.
                        broken++
                        cache = Library.markChecked(cache, listOf(t)); checkedVersion++; unsaved++
                    } catch (e: Throwable) { failed++ }
                }
            } finally {
                // Also when cancelled: songs already searched stay recorded.
                if (unsaved > 0) saveCacheNow()
            }
            // Songs the search couldn't match get the cover another song of their album just received.
            val shared = if (fillCover) shareAlbumCovers(todo) else 0
            batch = null
            message = buildString {
                if (localDone > 0) append("From folders: $localDone. ")
                append("Internet: $ok completed, $notFound not found")
                if (shared > 0) append(", $shared cover(s) copied from the same album")
                if (failed > 0) append(", $failed failed")
                if (broken > 0) append(", $broken corrupt")
                if (offline > 0) append(", $offline connection errors (retried next time)")
            }
        }
    }

    fun cancelBatch() { batchJob?.cancel(); batch = null }

    private class AutoResult(val track: Track?, val netError: Boolean)

    private fun autoOne(t: Track, fillTags: Boolean, fillCover: Boolean, fillLyrics: Boolean): AutoResult {
        var netError = false
        fun <T> net(block: () -> T): T? = runCatching(block).onFailure { netError = true }.getOrNull()
        val g = NameGuess.fromFileName(t.fileName)
        var artist = t.artist.ifBlank { g.artist }
        var title = t.title.ifBlank { g.title }
        var album = t.album
        var edit = TagEdit()
        val needTags = fillTags && (t.title.isBlank() || t.artist.isBlank() || t.album.isBlank())
        // Genre is filled even when title/artist/album are already there.
        val needGenre = fillTags && t.genre.isBlank()
        if (needTags || needGenre || (fillCover && !t.hasCover)) {
            val res = net { ITunes.search("$artist $title".trim(), settings.country) }.orEmpty()
            val m = Match.bestMeta(t, artist, title, res)
            if (m != null) {
                if (needTags) {
                    edit = edit.copy(
                        title = t.title.ifBlank { m.title },
                        artist = t.artist.ifBlank { m.artist },
                        album = t.album.ifBlank { m.album },
                        albumArtist = t.albumArtist.ifBlank { m.albumArtist },
                        year = t.year.ifBlank { m.year },
                        trackNo = t.trackNo.ifBlank { m.trackNo },
                        genre = t.genre.ifBlank { Genres.tidy(m.genre) },
                    )
                    artist = edit.artist!!; title = edit.title!!; album = edit.album!!
                } else if (fillTags) {
                    // Main tags already there: only fill an empty genre (and year).
                    if (t.genre.isBlank() && m.genre.isNotBlank()) edit = edit.copy(genre = Genres.tidy(m.genre))
                    if (t.year.isBlank() && m.year.isNotBlank()) edit = edit.copy(year = m.year)
                }
                if (fillCover && !t.hasCover && m.coverUrl.isNotBlank()) {
                    val bytes = net { Http.get(m.coverUrl).takeIf { it.first == 200 }?.second }
                    val cover: Cover? = bytes?.let { Images.toWalkmanCover(it) }
                    if (cover != null) edit = edit.copy(cover = CoverChange.Set(cover))
                }
            } else if (needTags && t.title.isBlank() && g.title.isNotBlank()) {
                // Not on iTunes: use the file-name guess so at least title/artist are filled.
                edit = edit.copy(title = g.title, artist = t.artist.ifBlank { g.artist }.takeIf { it.isNotBlank() }, trackNo = g.trackNo.takeIf { it.isNotBlank() })
            }
        }
        var lrc: String? = null
        if (fillLyrics && !t.hasLyrics && artist.isNotBlank() && title.isNotBlank()) {
            val ly = net { LrcLib.find(artist, title, album, t.durationSec) }
            if (ly != null && ly.best.isNotBlank()) {
                if (settings.embedLyrics) edit = edit.copy(lyrics = Lrc.toPlain(ly.best))
                if (settings.writeLrc) lrc = Lrc.withHeader(ly.best, title, artist, album)
            }
        }
        if (edit == TagEdit() && lrc == null) return AutoResult(null, netError)
        return AutoResult(saveTrack(t, edit, lrc), netError)
    }

    // ---------------- Genres ----------------

    /** Suggested genre clean-up for the whole library. */
    fun genrePlan(groupSubgenres: Boolean): List<Genres.Change> =
        Genres.plan(tracks.filter { it.readError == null }.map { it.genre }, groupSubgenres)

    /** Write the new genre to every song whose genre is in [changes] (from → to). */
    fun applyGenres(changes: Map<String, String>) {
        if (batchJob?.isActive == true) { message = "Wait for the current task to finish"; return }
        val targets = tracks.filter { it.readError == null && it.genre.trim() in changes }
        if (targets.isEmpty()) return
        screen = Screen.HOME
        batchJob = launchBatch {
            var ok = 0; val failed = mutableListOf<String>()
            targets.forEachIndexed { i, t ->
                batch = "Tidying genres ${i + 1}/${targets.size}: ${t.genre} → ${changes[t.genre.trim()]}"
                try {
                    val r = withContext(Dispatchers.IO) { saveTrack(t, TagEdit(genre = changes.getValue(t.genre.trim())), null) }
                    updateTracks(listOf(r)); ok++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) { failed += t.fileName }
            }
            batch = null
            message = "Genre tidied in $ok songs" + if (failed.isNotEmpty()) "; ${failed.size} failed (e.g. ${failed.first()})" else ""
        }
    }

    // ---------------- Corrupt files ----------------

    fun brokenFolders(): List<BrokenFolder> {
        val byFolder = tracks.groupBy { Library.folderOf(it.path) }
        return byFolder.mapNotNull { (folder, ts) ->
            val bad = ts.filter { it.readError != null }
            if (bad.isEmpty()) null else BrokenFolder(folder, bad, ts.size)
        }.sortedByDescending { it.brokenBytes }
    }

    /** Songs whose tags read fine but whose audio looks damaged. */
    fun suspectTracks(): List<Track> = tracks.filter { it.readError == null && it.playIssue != null }

    /** Folders holding songs that may not play (cut short, empty data…), most damaged first. */
    fun suspectFolders(): List<BrokenFolder> {
        val byFolder = tracks.groupBy { Library.folderOf(it.path) }
        return byFolder.mapNotNull { (folder, ts) ->
            val bad = ts.filter { it.readError == null && it.playIssue != null }
            if (bad.isEmpty()) null else BrokenFolder(folder, bad, ts.size)
        }.sortedWith(compareByDescending<BrokenFolder> { it.suggestFolder }.thenBy { it.folder.lowercase() })
    }

    /**
     * Permanently delete corrupt / unplayable files (with their .lrc/.txt).
     * Each file is checked again first; files that turn out fine are kept.
     */
    fun deleteBadFiles(files: List<Track>) {
        if (batchJob?.isActive == true) { message = "Wait for the current task to finish"; return }
        batchJob = launchBatch {
            val removed = mutableSetOf<String>(); val errors = mutableListOf<String>(); val fine = mutableListOf<Track>()
            files.forEachIndexed { i, t ->
                batch = "Deleting ${i + 1}/${files.size}: ${t.fileName}"
                try {
                    val now = withContext(Dispatchers.IO) { TagIO.read(File(t.path)) }
                    if (now.readError == null && now.playIssue == null) { fine += now; return@forEachIndexed }
                    withContext(Dispatchers.IO) {
                        storage.delete(t.path)
                        val base = t.path.substringBeforeLast('.')
                        for (ext in listOf("lrc", "txt")) runCatching { storage.delete("$base.$ext") }
                    }
                    removed += t.path
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) { errors += "${t.fileName}: ${e.message}" }
            }
            updateTracks(fine, removed = removed)
            val emptied = withContext(Dispatchers.IO) { removeEmptyFolders(removed.map { Library.folderOf(it) }.toSet()) }
            batch = null
            message = "${removed.size} file(s) deleted (${mb(files.filter { it.path in removed }.sumOf { it.size })})" +
                (if (fine.isNotEmpty()) ", ${fine.size} turned out fine and were kept" else "") +
                (if (emptied > 0) ", $emptied empty folder(s) removed" else "") +
                if (errors.isNotEmpty()) "; failed: ${errors.first()}" else ""
        }
    }

    /** Permanently delete whole folders that hold corrupt or unplayable files, with everything in them. */
    fun deleteFolders(folders: List<String>) {
        if (batchJob?.isActive == true) { message = "Wait for the current task to finish"; return }
        val root = rootPath ?: return
        val targets = folders.filter { it != root && it.startsWith("$root/") }
        if (targets.isEmpty()) { message = "The main music folder can't be deleted"; return }
        batchJob = launchBatch {
            var deleted = 0; var bytes = 0L; val kept = mutableListOf<String>(); val errors = mutableListOf<String>()
            val sources = mutableSetOf<String>()
            try {
                targets.forEachIndexed { i, folder ->
                    val name = folder.substringAfterLast('/')
                    batch = "Deleting folder ${i + 1}/${targets.size}: $name"
                    try {
                        // Make sure the files counted as damaged are still damaged before deleting the folder.
                        val stillBroken = withContext(Dispatchers.IO) {
                            tracks.filter { (it.readError != null || it.playIssue != null) && Library.folderOf(it.path) == folder }
                                .count { TagIO.read(File(it.path)).let { r -> r.readError != null || r.playIssue != null } }
                        }
                        if (stillBroken == 0) { kept += name; return@forEachIndexed }
                        val size = withContext(Dispatchers.IO) { File(folder).walkTopDown().filter { it.isFile }.sumOf { it.length() } }
                        withContext(Dispatchers.IO) { storage.deleteTree(folder) }
                        updateTracks(emptyList(), removed = tracks.filter { it.path.startsWith("$folder/") }.map { it.path }.toSet())
                        deleted++; bytes += size; sources += File(folder).parent!!
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) { errors += "$name: ${e.message}" }
                }
            } finally {
                withContext(Dispatchers.IO) { removeEmptyFolders(sources) }
                batch = null
            }
            message = "$deleted folder(s) deleted (${mb(bytes)})" +
                (if (kept.isNotEmpty()) "; ${kept.size} kept because their files read fine now (tap ⟳)" else "") +
                if (errors.isNotEmpty()) "; failed: ${errors.first()}" else ""
        }
    }

    fun deleteFolder(folder: String) = deleteFolders(listOf(folder))

    /** Removes [folders] (and parents up to the music folder) that no longer hold any file. Returns how many. */
    private fun removeEmptyFolders(folders: Set<String>): Int {
        val root = rootPath ?: return 0
        var n = 0
        for (start in folders) {
            var dir: File? = File(start)
            while (dir != null && !dir.exists() && dir.path.startsWith("$root/")) dir = dir.parentFile
            while (dir != null && dir.path.startsWith("$root/") && dir.exists() && dir.walkTopDown().none { it.isFile }) {
                if (runCatching { storage.deleteTree(dir!!.path) }.isFailure) break
                n++; dir = dir.parentFile
            }
        }
        return n
    }

    private fun mb(bytes: Long) = "%.0f MB".format(bytes / 1_048_576.0)

    // ---------------- Organize folders ----------------

    var organizePlan by mutableStateOf<Organizer.Plan?>(null)

    /** Build the preview. Nothing on the card changes until [organize] is called. */
    fun openOrganize() {
        val root = rootPath ?: return
        screen = Screen.ORGANIZE
        organizePlan = null
        val snapshot = tracks
        viewModelScope.launch {
            organizePlan = withContext(Dispatchers.IO) { Organizer.plan(File(root), snapshot) }
        }
    }

    /** Move songs into Artist / Album folders, as shown in the preview. */
    fun organize(groups: List<Organizer.Group>) {
        if (batchJob?.isActive == true) { message = "Wait for the current task to finish"; return }
        val root = rootPath ?: return
        if (groups.isEmpty()) return
        screen = Screen.HOME
        organizePlan = null
        batchJob = launchBatch {
            var moved = 0; val failed = mutableListOf<String>(); val sources = mutableSetOf<String>()
            try {
                groups.forEachIndexed { gi, g ->
                    batch = "Organizing ${gi + 1}/${groups.size}: ${g.target.removePrefix("$root/")}"
                    val map = LinkedHashMap<String, String>()
                    try {
                        withContext(Dispatchers.IO) { moveGroup(g, map, failed) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) { failed += "${g.source.substringAfterLast('/')}: ${e.message}" }
                    if (map.isNotEmpty()) { remapPaths(map); moved += map.size; sources += g.source }
                }
            } finally {
                withContext(Dispatchers.IO) { removeEmptyFolders(sources) }
                batch = null
            }
            message = "$moved song(s) moved into Artist / Album folders" +
                if (failed.isNotEmpty()) "; ${failed.size} not moved (e.g. ${failed.first()})" else ""
            rescan()
        }
    }

    private fun moveGroup(g: Organizer.Group, map: MutableMap<String, String>, failed: MutableList<String>) {
        if (g.wholeFolder && !File(g.target).exists()) {
            storage.move(g.source, g.target)
            g.tracks.forEach { map[it.path] = g.target + it.path.removePrefix(g.source) }
            storage.removeTreeFromMediaStore(g.source)
            storage.mediaScan(File(g.target).walkTopDown().filter { it.isFile }.map { it.path }.toList())
            return
        }
        // File by file (the target folder exists already, or the folder holds more than this album).
        fun dest(p: String) = if (g.wholeFolder) g.target + p.removePrefix(g.source) else "${g.target}/${p.substringAfterLast('/')}"
        val movedExtras = mutableListOf<Pair<String, String>>()
        for (t in g.tracks) {
            try { storage.move(t.path, dest(t.path)); map[t.path] = dest(t.path) }
            catch (e: Throwable) { failed += "${t.fileName}: ${e.message}" }
        }
        for (p in g.extras) runCatching { storage.move(p, dest(p)); movedExtras += p to dest(p) }
        storage.forgetInMediaStore(map.keys.toList() + movedExtras.map { it.first })
        storage.mediaScan(map.values.toList() + movedExtras.map { it.second })
    }

    /** Point the library at the songs' new paths (the scan that follows picks up any other change). */
    private fun remapPaths(map: Map<String, String>) {
        tracks = tracks.map { t -> map[t.path]?.let { n -> t.copy(path = n, hasLrc = Lrc.sidecarFor(File(n)).exists()) } ?: t }
        fresh = fresh.map { map[it] ?: it }.toSet()
        cache = cache.copy(
            tracks = tracks, fresh = fresh,
            seen = cache.seen.map { map[it] ?: it }.toSet(),
            checked = cache.checked.mapKeys { (k, _) -> map[k] ?: k },
        )
        checkedVersion++
        saveCacheNow()
        refreshPlayer()
    }

    // ---------------- Import downloads ----------------

    /** Preview of an import: the plan, tags looked up online, and where zip contents were unpacked. */
    class ImportPrep(
        val plan: Organizer.Plan,
        /** Tags found online for songs that had none (written to the copy in the music folder). */
        val edits: Map<String, TagEdit>,
        /** Zip file → folder it was unpacked into. */
        val zips: Map<String, String>,
        val importDirs: List<String>,
        val downloading: Int,
        val notes: List<String>,
        /** Downloaded songs WalkTag may not delete afterwards (Download on the microSD). */
        val cantDelete: Int = 0,
    ) {
        /** Readable name for a source folder: the zip it came from, or its place in the download folder. */
        fun label(source: String): String {
            zips.entries.firstOrNull { source == it.value || source.startsWith(it.value + "/") }?.let { (zip, dir) ->
                return "📦 " + zip.substringAfterLast('/') + source.removePrefix(dir)
            }
            return prettyPath(source)
        }
    }

    var importPrep by mutableStateOf<ImportPrep?>(null)
    var importStatus by mutableStateOf<String?>(null)
    /** Downloads waiting in the import folder (songs + zip files), for the banner on the home screen. */
    var importWaiting by mutableStateOf(0)
    private val stagingDir = File(app.filesDir, "import")

    /** Count what's waiting in the download folder (cheap: lists files, reads no tags). */
    fun checkImports() {
        val root = rootPath ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val n = runCatching { findImports(root).count }.getOrDefault(0)
            withContext(Dispatchers.Main) { importWaiting = n }
        }
    }

    /** Default: Download on the phone's storage and, when the music is on the microSD, Download on the card too. */
    fun defaultImportDirs(): List<String> {
        val out = mutableListOf("/storage/emulated/0/Download")
        val root = rootPath
        if (root != null && root.startsWith("/storage/") && !root.startsWith("/storage/emulated/")) {
            out += root.split('/').take(3).joinToString("/") + "/Download"
        }
        return out
    }

    fun importDirs(): List<String> =
        settings.importDirs?.lines()?.map { it.trim().trimEnd('/') }?.filter { it.isNotEmpty() }?.distinct()?.takeIf { it.isNotEmpty() }
            ?: defaultImportDirs()

    /** Why [d] can't be watched, or null when it's fine. */
    fun importDirProblem(d: String): String? {
        val root = rootPath
        return when {
            !File(d).isDirectory -> "not found"
            root != null && (d == root || d.startsWith("$root/") || root.startsWith("$d/")) -> "can't be the music folder (or inside / around it)"
            else -> null
        }
    }

    private fun usableImportDirs() = importDirs().filter { importDirProblem(it) == null }

    private fun findImports(root: String): Imports.Found {
        val all = usableImportDirs().map { Imports.find(File(it), root) }
        return Imports.Found(all.flatMap { it.audio }.distinct(), all.flatMap { it.zips }.distinct(), all.flatMap { it.downloading }.distinct())
    }

    /** Build the import preview. Nothing is copied until [runImport]. */
    fun openImport() {
        val root = rootPath ?: run { message = "Pick your music folder first"; return }
        if (usableImportDirs().isEmpty()) { message = "None of the download folders exist: ${importDirs().joinToString { prettyPath(it) }} (change them in Settings)"; return }
        screen = Screen.IMPORT
        importPrep = null
        importStatus = "Looking in ${usableImportDirs().joinToString { prettyPath(it) }}…"
        viewModelScope.launch {
            try {
                importPrep = withContext(Dispatchers.IO) { prepareImport(root) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                message = "Couldn't prepare the import: ${e.message}"; screen = Screen.HOME
            } finally { importStatus = null }
        }
    }

    fun closeImport() {
        screen = Screen.HOME
        importPrep = null
        if (batchJob?.isActive != true) viewModelScope.launch(Dispatchers.IO) { stagingDir.deleteRecursively() }
    }

    private fun prepareImport(root: String): ImportPrep {
        val found = findImports(root)
        stagingDir.deleteRecursively(); stagingDir.mkdirs()
        val zips = LinkedHashMap<String, String>()
        val notes = mutableListOf<String>()
        found.zips.forEachIndexed { i, z ->
            importStatus = "Unpacking ${i + 1}/${found.zips.size}: ${z.name}"
            val need = Imports.extractedSize(z)
            if (need > stagingDir.usableSpace - 300_000_000L) { notes += "${z.name}: not enough internal space to unpack (${mb(need)})"; return@forEachIndexed }
            val name = Organizer.clean(z.nameWithoutExtension).ifEmpty { "zip" }
            val dest = File(stagingDir, if (File(stagingDir, name).exists()) "$name ($i)" else name)
            runCatching { Imports.extract(z, dest) }
                .onSuccess { zips[z.path] = dest.path }
                .onFailure { notes += "${z.name}: couldn't unpack (${it.message})" }
        }
        val files = found.audio + zips.values.flatMap { d -> File(d).walkTopDown().filter { it.isFile && AudioExt.isAudio(it.name) }.sortedBy { it.path }.toList() }
        val read = files.mapIndexed { i, f ->
            importStatus = "Reading tags ${i + 1}/${files.size}"
            TagIO.read(f)
        }
        // Songs without enough tags to place them: look them up online (written only when imported).
        val edits = HashMap<String, TagEdit>()
        val need = read.filter { it.readError == null && it.playIssue == null && (it.album.isBlank() || it.title.isBlank() || it.artist.isBlank() && it.albumArtist.isBlank()) }
        need.forEachIndexed { i, t ->
            importStatus = "Looking up tags ${i + 1}/${need.size}: ${t.fileName}"
            suggestTags(t)?.let { edits[t.path] = it }
        }
        val effective = read.map { t ->
            edits[t.path]?.let { e -> t.copy(title = e.title ?: t.title, artist = e.artist ?: t.artist, album = e.album ?: t.album, albumArtist = e.albumArtist ?: t.albumArtist) } ?: t
        }
        importStatus = "Planning…"
        return ImportPrep(Organizer.planImport(File(root), effective), edits, zips, usableImportDirs(), found.downloading.size, notes,
            cantDelete = found.audio.count { it.parentFile?.canWrite() != true } + found.zips.count { it.parentFile?.canWrite() != true })
    }

    /** Fill empty tags from iTunes (or the file name); null when nothing was found. */
    private fun suggestTags(t: Track): TagEdit? {
        val g = NameGuess.fromFileName(t.fileName)
        val artist = t.artist.ifBlank { g.artist }
        val title = t.title.ifBlank { g.title }
        val res = runCatching { ITunes.search("$artist $title".trim(), settings.country) }.getOrNull().orEmpty()
        val m = Match.bestMeta(t, artist, title, res)
            ?: return if (t.title.isBlank() && g.title.isNotBlank()) TagEdit(title = g.title, artist = t.artist.ifBlank { g.artist }.takeIf { it.isNotBlank() }) else null
        fun keep(v: String) = v.takeIf { it.isNotBlank() }
        return TagEdit(
            title = t.title.ifBlank { m.title }, artist = t.artist.ifBlank { m.artist },
            album = t.album.ifBlank { m.album }, albumArtist = keep(t.albumArtist.ifBlank { m.albumArtist }),
            year = keep(t.year.ifBlank { m.year }), trackNo = keep(t.trackNo.ifBlank { m.trackNo }),
            genre = keep(t.genre.ifBlank { Genres.tidy(m.genre) }),
        )
    }

    /** Copy the chosen songs into Artist/Album folders, then complete covers/lyrics and tell the music player. */
    fun runImport(prep: ImportPrep, groups: List<Organizer.Group>, deleteOriginals: Boolean) {
        if (batchJob?.isActive == true) { message = "Wait for the current task to finish"; return }
        val total = groups.sumOf { it.tracks.size }
        if (total == 0) return
        val bytes = groups.sumOf { g -> g.bytes + g.extras.sumOf { File(it).length() } }
        val free = storage.freeBytes()
        if (bytes > free - 50_000_000L) { message = "Not enough space on the card: needs ${mb(bytes)}, ${mb(free)} free"; return }
        settings.importDelete = deleteOriginals
        screen = Screen.HOME
        importPrep = null
        val staging = stagingDir.path
        batchJob = launchBatch {
            val imported = mutableListOf<Track>(); val importedFrom = mutableSetOf<String>(); val failed = mutableListOf<String>()
            var n = 0; var zipsRemoved = 0; var undeleted = 0
            try {
                for (g in groups) {
                    for (t in g.tracks) {
                        n++
                        batch = "Importing $n/$total: ${t.fileName}"
                        val dest = "${g.target}/${t.fileName}"
                        try {
                            val nt = withContext(Dispatchers.IO) {
                                storage.copyIn(File(t.path), dest)
                                var r = TagIO.read(File(dest))
                                prep.edits[t.path]?.let { e -> r = saveTrack(r, e, null) }
                                storage.mediaScan(listOf(dest))
                                if (deleteOriginals && !t.path.startsWith("$staging/") && !storage.deleteLocal(t.path)) undeleted++
                                r
                            }
                            imported += nt; importedFrom += t.path
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) { failed += "${t.fileName}: ${e.message}" }
                    }
                    withContext(Dispatchers.IO) {
                        for (x in g.extras) {
                            val dest = "${g.target}/${x.substringAfterLast('/')}"
                            if (runCatching { storage.copyIn(File(x), dest) }.isSuccess) storage.mediaScan(listOf(dest))
                        }
                    }
                }
            } finally {
                withContext(kotlinx.coroutines.NonCancellable) {
                    if (imported.isNotEmpty()) addTracks(imported)
                    zipsRemoved = withContext(Dispatchers.IO) { finishImport(prep, groups, importedFrom, deleteOriginals) }
                    batch = null
                }
            }
            message = "${imported.size} song(s) imported into Artist / Album folders" +
                (if (zipsRemoved > 0) ", $zipsRemoved zip file(s) removed from Download" else "") +
                (if (undeleted > 0) ". $undeleted downloaded copies couldn't be deleted (Android lets WalkTag change only the music folder on the microSD): delete them with a file manager" else "") +
                if (failed.isNotEmpty()) "; ${failed.size} failed (e.g. ${failed.first()})" else ""
            checkImports()
            if (imported.isNotEmpty()) {
                // Covers/lyrics next: from the album folder first, then the usual offer to search online.
                val me = coroutineContext[Job]
                viewModelScope.launch { me?.join(); autoComplete(imported, fillTags = true, fillCover = true, fillLyrics = true) }
            }
        }
    }

    /** Remove what was imported from the download folder (when asked) and the unpacked zips. Returns zips removed. */
    private fun finishImport(prep: ImportPrep, groups: List<Organizer.Group>, importedFrom: Set<String>, deleteOriginals: Boolean): Int {
        var zipsRemoved = 0
        if (deleteOriginals) {
            // A zip goes once every song in it was imported.
            for ((zip, dir) in prep.zips) {
                val songs = File(dir).walkTopDown().filter { it.isFile && AudioExt.isAudio(it.name) }.map { it.path }.toList()
                if (songs.isNotEmpty() && songs.all { it in importedFrom } && storage.deleteLocal(zip)) zipsRemoved++
            }
            // Lyrics/covers left in a download folder that no longer holds any song.
            val dirs = prep.importDirs.map { File(it).path + "/" }
            for (src in groups.map { it.source }.distinct().filter { !it.startsWith(stagingDir.path + "/") }) {
                val dir = File(src)
                if (dir.listFiles().orEmpty().none { it.isFile && AudioExt.isAudio(it.name) }) {
                    groups.filter { it.source == src }.flatMap { it.extras }.forEach { storage.deleteLocal(it) }
                }
                var d: File? = dir
                while (d != null && dirs.any { p -> d!!.path.startsWith(p) } && d.isDirectory && d.listFiles().isNullOrEmpty()) {
                    d.delete(); d = d.parentFile
                }
            }
        }
        stagingDir.deleteRecursively()
        return zipsRemoved
    }

    private fun addTracks(new: List<Track>) {
        val paths = new.map { it.path }.toSet()
        tracks = (tracks.filter { it.path !in paths } + new).sortedWith(Library.ORDER)
        fresh = fresh + paths
        cache = cache.copy(tracks = tracks, fresh = fresh, seen = cache.seen + paths)
        saveCacheNow()
        refreshPlayer()
    }

    // ---------------- Duplicates ----------------

    fun openDuplicates() {
        duplicates = Duplicates.find(tracks)
        dupSelected = duplicates.flatMap { g -> g.remove.map { it.path } }.toSet()
        screen = Screen.DUPLICATES
    }

    fun toggleDup(path: String) {
        dupSelected = if (path in dupSelected) dupSelected - path else dupSelected + path
    }

    fun deleteSelectedDuplicates() {
        val targets = dupSelected.toList()
        if (targets.isEmpty()) return
        batch = "Deleting ${targets.size} file(s)…"
        viewModelScope.launch {
            val removed = mutableSetOf<String>()
            val errors = mutableListOf<String>()
            withContext(Dispatchers.IO) {
                for (g in duplicates) for (t in g.remove) {
                    if (t.path !in dupSelected) continue
                    try {
                        // Move the .lrc to the kept song when that one has no lyrics.
                        val lrc = File(Lrc.sidecarPath(t.path))
                        val keepLrc = Lrc.sidecarPath(g.keep.path)
                        if (lrc.exists() && !File(keepLrc).exists() && lrc.path != keepLrc) {
                            storage.writeText(keepLrc, lrc.readText())
                        }
                        storage.delete(t.path)
                        if (lrc.exists() && lrc.path != keepLrc) storage.delete(lrc.path)
                        removed += t.path
                    } catch (e: Throwable) { errors += "${t.fileName}: ${e.message}" }
                }
            }
            updateTracks(emptyList(), removed = removed)
            val emptied = withContext(Dispatchers.IO) { removeEmptyFolders(removed.map { Library.folderOf(it) }.toSet()) }
            val keeps = duplicates.map { it.keep.path }
            withContext(Dispatchers.IO) { storage.mediaScan(keeps.map { Lrc.sidecarPath(it) }) }
            duplicates = Duplicates.find(tracks)
            dupSelected = duplicates.flatMap { g -> g.remove.map { it.path } }.toSet()
            batch = null
            message = "${removed.size} file(s) deleted" + (if (emptied > 0) ", $emptied empty folder(s) removed" else "") + if (errors.isNotEmpty()) "; failed: ${errors.first()}" else ""
        }
    }
}
