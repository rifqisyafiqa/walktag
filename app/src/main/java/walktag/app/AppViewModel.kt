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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import walktag.core.Cover
import walktag.core.CoverChange
import walktag.core.DuplicateGroup
import walktag.core.Duplicates
import walktag.core.Http
import walktag.core.ITunes
import walktag.core.Library
import walktag.core.LibraryCache
import walktag.core.Lrc
import walktag.core.LrcLib
import walktag.core.Match
import walktag.core.Missing
import walktag.core.NameGuess
import walktag.core.OnlineMeta
import walktag.core.LyricsResult
import walktag.core.TagEdit
import walktag.core.TagIO
import walktag.core.Track
import java.io.File

enum class Screen { HOME, EDITOR, DUPLICATES }
enum class Filter(val label: String) { INCOMPLETE("Belum lengkap"), NEW("Baru"), ALL("Semua") }

class Settings(ctx: Context) {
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
    /** Lagu tanpa lirik tidak dianggap "belum lengkap" (banyak lagu instrumental / lirik tak tersedia). */
    var requireLyrics: Boolean
        get() = p.getBoolean("requireLyrics", true)
        set(v) = p.edit().putBoolean("requireLyrics", v).apply()
}

/** Isi form editor untuk satu lagu. */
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
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val storage = Storage(app)
    val settings = Settings(app)
    private val cacheFile = File(app.filesDir, "library.json")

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
    /** Salinan state dari pengaturan supaya daftar langsung berubah saat diganti. */
    var requireLyrics by mutableStateOf(settings.requireLyrics)
    private var batchJob: Job? = null
    private var cache = LibraryCache()

    init {
        TagIO.configure(android = true)
        Http.userAgent = "WalkTag/0.1 (Android)"
        viewModelScope.launch(Dispatchers.IO) {
            cache = Library.loadCache(cacheFile)
            if (cache.root == rootPath) withContext(Dispatchers.Main) { tracks = cache.tracks; fresh = cache.fresh }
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

    fun rescan() {
        val root = rootPath ?: return
        if (scanning) return
        scanning = true
        viewModelScope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    Library.scan(File(root), cache) { d, t -> if (d % 10 == 0 || d == t) progress = d to t }
                        .also { Library.saveCache(cacheFile, it.cache) }
                }
                cache = res.cache
                tracks = res.tracks
                fresh = res.fresh
                if (res.newPaths.isNotEmpty()) message = "${res.newPaths.size} lagu baru terdeteksi"
                if (res.tracks.isEmpty()) message = "Tidak ada file musik di folder ini"
            } catch (e: Throwable) {
                message = "Gagal memindai: ${e.message}"
            } finally {
                scanning = false
            }
        }
    }

    private fun updateTracks(changed: List<Track>, removed: Set<String> = emptySet(), handled: Set<String> = emptySet()) {
        val byPath = changed.associateBy { it.path }
        tracks = tracks.filter { it.path !in removed }.map { byPath[it.path] ?: it }
        fresh = fresh - removed - handled
        cache = cache.copy(tracks = tracks, fresh = fresh, seen = cache.seen - removed)
        val snapshot = cache
        viewModelScope.launch(Dispatchers.IO) { Library.saveCache(cacheFile, snapshot) }
    }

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
            }
            // Isi kosong dengan tebakan nama file (belum disimpan sampai pengguna menekan Simpan).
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

    fun setCoverFromBytes(bytes: ByteArray) {
        val st = editor ?: return
        viewModelScope.launch {
            val cover = withContext(Dispatchers.Default) { Images.toWalkmanCover(bytes) }
            if (cover == null) { message = "Gambar tidak bisa dibaca"; return@launch }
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
            if (bytes == null) message = "Gagal membuka gambar" else setCoverFromBytes(bytes)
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
        st.busy = "Mencari metadata…"
        viewModelScope.launch {
            try {
                st.metaResults = withContext(Dispatchers.IO) {
                    ITunes.search(term, settings.country).ifEmpty { if (settings.country != "US") ITunes.search(term, "US") else emptyList() }
                }
                if (st.metaResults.isNullOrEmpty()) message = "Tidak ditemukan untuk \"$term\""
            } catch (e: Throwable) {
                message = "Gagal mencari (cek WiFi): ${e.message}"
            } finally { st.busy = null }
        }
    }

    fun applyMeta(m: OnlineMeta, withCover: Boolean) {
        val st = editor ?: return
        st.metaResults = null
        st.title = m.title; st.artist = m.artist; st.album = m.album; st.albumArtist = m.albumArtist
        if (m.year.isNotBlank()) st.year = m.year
        if (m.trackNo.isNotBlank()) st.trackNo = m.trackNo
        if (m.genre.isNotBlank()) st.genre = m.genre
        st.dirty = true
        if (withCover && m.coverUrl.isNotBlank()) {
            st.busy = "Mengunduh cover…"
            viewModelScope.launch {
                val bytes = withContext(Dispatchers.IO) { runCatching { Http.get(m.coverUrl).takeIf { it.first == 200 }?.second }.getOrNull() }
                st.busy = null
                if (bytes == null) message = "Gagal mengunduh cover" else setCoverFromBytes(bytes)
            }
        }
    }

    fun searchLyrics() {
        val st = editor ?: return
        st.busy = "Mencari lirik…"
        viewModelScope.launch {
            try {
                val list = withContext(Dispatchers.IO) {
                    val exact = runCatching { LrcLib.find(st.artist, st.title, st.album, st.track.durationSec) }.getOrNull()
                    val others = runCatching { LrcLib.search(st.artist, st.title) }.getOrDefault(emptyList())
                    (listOfNotNull(exact) + others).filter { it.best.isNotBlank() }.distinctBy { it.id }.take(15)
                }
                if (list.isEmpty()) message = "Lirik tidak ditemukan" else st.lyricResults = list
            } catch (e: Throwable) {
                message = "Gagal mencari lirik: ${e.message}"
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
        st.busy = "Menyimpan…"
        viewModelScope.launch {
            try {
                val updated = withContext(Dispatchers.IO) {
                    saveTrack(st.track, edit, if (settings.writeLrc) Lrc.withHeader(st.lyrics, st.title, st.artist, st.album) else null)
                }
                updateTracks(listOf(updated), handled = setOf(updated.path))
                message = "Tersimpan: ${updated.displayTitle}"
                closeEditor()
            } catch (e: Throwable) {
                message = "Gagal menyimpan: ${e.message}"
            } finally { st.busy = null }
        }
    }

    /**
     * Tulis tag ke salinan sementara, lalu timpa file asli (aman untuk microSD lewat SAF).
     * [lrcText] null = .lrc tidak disentuh; kosong = hapus .lrc.
     */
    private fun saveTrack(t: Track, edit: TagEdit, lrcText: String?): Track {
        val src = File(t.path)
        val tmp = File(getApplication<Application>().cacheDir, "edit-${System.nanoTime()}.${t.ext}")
        try {
            src.copyTo(tmp, overwrite = true)
            TagIO.write(tmp, edit)
            storage.replaceWith(t.path, tmp)
        } finally {
            tmp.delete()
        }
        val lrcPath = Lrc.sidecarPath(t.path)
        if (lrcText != null) {
            if (lrcText.isBlank()) storage.delete(lrcPath) else storage.writeText(lrcPath, Lrc.normalize(lrcText))
        }
        storage.mediaScan(listOf(t.path, lrcPath))
        return TagIO.read(src)
    }

    // ---------------- Lengkapi otomatis ----------------

    /** Cari tag/cover/lirik yang kosong untuk semua lagu yang tampil. Hanya mengisi yang kosong. */
    fun autoComplete(targets: List<Track>, fillTags: Boolean, fillCover: Boolean, fillLyrics: Boolean) {
        if (batchJob?.isActive == true) return
        batchJob = viewModelScope.launch {
            var ok = 0; var skipped = 0; var failed = 0
            targets.forEachIndexed { i, t ->
                batch = "Melengkapi ${i + 1}/${targets.size}: ${t.displayTitle}"
                try {
                    val r = withContext(Dispatchers.IO) { autoOne(t, fillTags, fillCover, fillLyrics) }
                    if (r != null) { updateTracks(listOf(r), handled = setOf(r.path)); ok++ } else skipped++
                } catch (e: Throwable) { failed++ }
            }
            batch = null
            message = "Selesai: $ok dilengkapi, $skipped tidak ditemukan" + if (failed > 0) ", $failed gagal" else ""
        }
    }

    fun cancelBatch() { batchJob?.cancel(); batch = null }

    private fun autoOne(t: Track, fillTags: Boolean, fillCover: Boolean, fillLyrics: Boolean): Track? {
        val g = NameGuess.fromFileName(t.fileName)
        var artist = t.artist.ifBlank { g.artist }
        var title = t.title.ifBlank { g.title }
        var album = t.album
        var edit = TagEdit()
        val needTags = fillTags && (t.title.isBlank() || t.artist.isBlank() || t.album.isBlank())
        if (needTags || (fillCover && !t.hasCover)) {
            val res = runCatching { ITunes.search("$artist $title".trim(), settings.country) }.getOrDefault(emptyList())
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
                        genre = t.genre.ifBlank { m.genre },
                    )
                    artist = edit.artist!!; title = edit.title!!; album = edit.album!!
                }
                if (fillCover && !t.hasCover && m.coverUrl.isNotBlank()) {
                    val bytes = runCatching { Http.get(m.coverUrl).takeIf { it.first == 200 }?.second }.getOrNull()
                    val cover: Cover? = bytes?.let { Images.toWalkmanCover(it) }
                    if (cover != null) edit = edit.copy(cover = CoverChange.Set(cover))
                }
            } else if (needTags && t.title.isBlank() && g.title.isNotBlank()) {
                // Tidak ada di iTunes: pakai tebakan nama file supaya minimal judul/artis terisi.
                edit = edit.copy(title = g.title, artist = t.artist.ifBlank { g.artist }.takeIf { it.isNotBlank() }, trackNo = g.trackNo.takeIf { it.isNotBlank() })
            }
        }
        var lrc: String? = null
        if (fillLyrics && !t.hasLyrics && artist.isNotBlank() && title.isNotBlank()) {
            val ly = runCatching { LrcLib.find(artist, title, album, t.durationSec) }.getOrNull()
            if (ly != null && ly.best.isNotBlank()) {
                if (settings.embedLyrics) edit = edit.copy(lyrics = Lrc.toPlain(ly.best))
                if (settings.writeLrc) lrc = Lrc.withHeader(ly.best, title, artist, album)
            }
        }
        if (edit == TagEdit() && lrc == null) return null
        return saveTrack(t, edit, lrc)
    }

    // ---------------- Duplikat ----------------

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
        batch = "Menghapus ${targets.size} file…"
        viewModelScope.launch {
            val removed = mutableSetOf<String>()
            val errors = mutableListOf<String>()
            withContext(Dispatchers.IO) {
                for (g in duplicates) for (t in g.remove) {
                    if (t.path !in dupSelected) continue
                    try {
                        // Pindahkan .lrc ke lagu yang disimpan bila lagu itu belum punya lirik.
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
            val keeps = duplicates.map { it.keep.path }
            withContext(Dispatchers.IO) { storage.mediaScan(keeps.map { Lrc.sidecarPath(it) }) }
            duplicates = Duplicates.find(tracks)
            dupSelected = duplicates.flatMap { g -> g.remove.map { it.path } }.toSet()
            batch = null
            message = "${removed.size} file dihapus" + if (errors.isNotEmpty()) "; gagal: ${errors.first()}" else ""
        }
    }
}
