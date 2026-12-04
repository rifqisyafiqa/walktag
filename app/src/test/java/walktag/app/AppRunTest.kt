package walktag.app

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import walktag.core.Lrc
import walktag.core.TagIO
import java.io.File
import java.nio.file.Files

/**
 * Menjalankan aplikasi di Robolectric dengan ukuran layar NW-A105 (720x1280, ~360x640 dp)
 * dan file audio sungguhan, lalu menyimpan screenshot tiap layar.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class AppRunTest {
    private val shots = File(System.getProperty("shots.dir") ?: "build/shots").apply { mkdirs() }

    private fun ff(vararg a: String) {
        val p = ProcessBuilder(listOf("ffmpeg", "-y", "-loglevel", "error") + a).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        check(p.waitFor() == 0) { out }
    }

    private fun silent(f: File, sec: Int, vararg codec: String) {
        f.parentFile.mkdirs()
        ff("-f", "lavfi", "-i", "anullsrc=r=44100:cl=stereo", "-t", "$sec", *codec, f.path)
    }

    private fun waitUntil(timeoutMs: Long = 60_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.currentTimeMillis() < end) { "timeout" }
            Thread.sleep(50)
        }
        repeat(5) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(30) }
    }

    private fun shot(view: View, name: String) {
        shadowOf(Looper.getMainLooper()).idle()
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        File(shots, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SHOT $name ${view.width}x${view.height}")
    }

    @Test
    fun fullFlow() {
        // ---- Siapkan "folder MUSIC" ----
        val music = Files.createTempDirectory("MUSIC").toFile()
        silent(File(music, "Coldplay - Yellow.mp3"), 267, "-c:a", "libmp3lame", "-b:a", "32k")
        silent(File(music, "Coldplay/Parachutes/Yellow.flac"), 267, "-c:a", "flac")
        TagIO.configure(android = true)
        // Hasil rip CD: sudah bertag tapi tanpa cover & lirik.
        TagIO.write(File(music, "Coldplay/Parachutes/Yellow.flac"), walktag.core.TagEdit(title = "Yellow", artist = "Coldplay", album = "Parachutes", trackNo = "5"))
        silent(File(music, "Coldplay - Yellow (1).mp3"), 267, "-c:a", "libmp3lame", "-b:a", "128k")
        silent(File(music, "Sheila On 7 - Dan.mp3"), 276, "-c:a", "libmp3lame", "-b:a", "32k")
        silent(File(music, "05_Lagu Rekaman Sendiri.m4a"), 20, "-c:a", "aac", "-b:a", "64k")

        val app = org.robolectric.RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        val ctrl = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = ctrl.get()
        val root = act.window.decorView
        val vm = androidx.lifecycle.ViewModelProvider(act)[AppViewModel::class.java]

        shot(root, "0-pilih-folder")

        // ---- Pindai ----
        vm.rootPath = music.absolutePath
        vm.rescan()
        waitUntil { !vm.scanning && vm.tracks.size == 5 }
        shot(root, "1-belum-lengkap")
        assertEquals(5, vm.tracks.count { vm.isIncomplete(it) })

        // ---- File baru terdeteksi saat aplikasi dibuka lagi ----
        silent(File(music, "Coldplay - Fix You.mp3"), 295, "-c:a", "libmp3lame", "-b:a", "32k")
        vm.rescan()
        waitUntil { !vm.scanning && vm.tracks.size == 6 }
        assertEquals(setOf(File(music, "Coldplay - Fix You.mp3").absolutePath), vm.fresh)
        vm.filter = Filter.NEW
        shot(root, "2-lagu-baru")
        vm.filter = Filter.INCOMPLETE

        // ---- Editor + cari metadata online ----
        val yellow = vm.tracks.first { it.fileName == "Coldplay - Yellow.mp3" }
        vm.openEditor(yellow)
        waitUntil { vm.editor?.title == "Yellow" }
        vm.searchMeta()
        waitUntil { vm.editor?.busy == null && vm.editor?.metaResults != null }
        shot(root, "3-hasil-pencarian")
        val best = vm.editor!!.metaResults!!.first { it.title.equals("Yellow", true) && it.artist.contains("Coldplay") }
        vm.applyMeta(best, withCover = true)
        waitUntil { vm.editor?.busy == null && vm.editor?.coverBitmap != null }
        vm.searchLyrics()
        waitUntil { vm.editor?.busy == null && vm.editor?.lyricResults != null }
        vm.applyLyrics(vm.editor!!.lyricResults!!.first { !it.syncedLyrics.isNullOrBlank() })
        waitUntil { true }
        shot(root, "4-editor")
        vm.saveEditor()
        waitUntil { vm.screen == Screen.HOME && vm.editor == null }
        val saved = TagIO.read(File(yellow.path))
        println("Tersimpan: ${saved.title} / ${saved.artist} / ${saved.album} / ${saved.year} cover=${saved.hasCover} lrc=${saved.hasLrc}")
        assertEquals("Yellow", saved.title)
        assertEquals("Coldplay", saved.artist)
        assertTrue(saved.hasCover)
        assertTrue(saved.hasLrc)
        assertTrue(Lrc.isSynced(File(Lrc.sidecarPath(yellow.path)).readText()))

        // ---- Lengkapi otomatis sisanya ----
        vm.autoComplete(vm.visibleTracks(), fillTags = true, fillCover = true, fillLyrics = true)
        waitUntil(180_000) { vm.batch == null }
        println("Pesan: ${vm.message}")
        vm.tracks.forEach { println("  ${it.fileName}: '${it.title}' / '${it.artist}' / '${it.album}' cover=${it.hasCover} lirik=${it.hasLyrics}") }
        vm.filter = Filter.ALL
        shot(root, "5-setelah-otomatis")
        val dan = vm.tracks.first { it.fileName == "Sheila On 7 - Dan.mp3" }
        assertEquals("Sheila On 7", dan.artist)

        // ---- Duplikat ----
        vm.openDuplicates()
        waitUntil { true }
        shot(root, "6-duplikat")
        val g = vm.duplicates.single()
        assertTrue(g.keep.fileName == "Yellow.flac")
        assertEquals(2, g.remove.size)
        vm.deleteSelectedDuplicates()
        waitUntil { vm.batch == null }
        assertTrue(!File(music, "Coldplay - Yellow.mp3").exists())
        assertTrue(!File(music, "Coldplay - Yellow (1).mp3").exists())
        assertTrue(File(music, "Coldplay/Parachutes/Yellow.flac").exists())
        // .lrc lagu yang dihapus dipindah ke versi FLAC yang disimpan
        assertTrue(File(music, "Coldplay/Parachutes/Yellow.lrc").exists())
        println("Pesan: ${vm.message}")
        vm.screen = Screen.HOME
        waitUntil { true }
        shot(root, "7-akhir")
    }
}
