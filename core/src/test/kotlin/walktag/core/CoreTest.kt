package walktag.core

import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CoreTest {
    companion object {
        lateinit var dir: File
        lateinit var jpeg: ByteArray
        val hasFfmpeg = runCatching { ProcessBuilder("ffmpeg", "-version").start().waitFor() == 0 }.getOrDefault(false)

        @JvmStatic @BeforeClass fun setup() {
            // Mode Android: pustaka tidak boleh memakai javax.imageio, sama seperti di HP.
            TagIO.configure(android = true)
            dir = Files.createTempDirectory("walktag").toFile()
            if (hasFfmpeg) {
                ff("-f", "lavfi", "-i", "color=c=red:s=600x600", "-frames:v", "1", File(dir, "cover.jpg").path)
                jpeg = File(dir, "cover.jpg").readBytes()
            }
        }

        fun ff(vararg args: String) {
            val p = ProcessBuilder(listOf("ffmpeg", "-y", "-loglevel", "error") + args).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            check(p.waitFor() == 0) { "ffmpeg gagal: $out" }
        }

        fun makeAudio(name: String, vararg codec: String, seconds: Int = 5): File {
            val f = File(dir, name).also { it.parentFile.mkdirs() }
            ff("-f", "lavfi", "-i", "sine=frequency=440:duration=$seconds", *codec, f.path)
            return f
        }
    }

    private fun roundTrip(name: String, vararg codec: String, embedLyrics: Boolean = true) {
        assumeTrue("ffmpeg tidak ada", hasFfmpeg)
        val f = makeAudio(name, *codec)
        val before = TagIO.read(f)
        assertEquals(null, before.readError, "baca $name")
        assertTrue(Missing.COVER in before.missing())

        val lyrics = "[00:01.00]Baris satu\n[00:03.50]Baris dua"
        TagIO.write(f, TagEdit(
            title = "Judul Uji", artist = "Artis Uji", album = "Album Uji", albumArtist = "Artis Uji",
            year = "2021", trackNo = "3", genre = "Pop", lyrics = lyrics,
            cover = CoverChange.Set(Cover(jpeg, "image/jpeg", 600, 600)),
        ))
        val after = TagIO.read(f)
        assertEquals(null, after.readError, "baca ulang $name")
        assertEquals("Judul Uji", after.title, name)
        assertEquals("Artis Uji", after.artist, name)
        assertEquals("Album Uji", after.album, name)
        assertEquals("2021", after.year.take(4), name)
        assertEquals("3", after.trackNo, name)
        assertTrue(after.hasCover, "cover $name")
        assertContentEquals(jpeg, TagIO.readCover(f), "byte cover $name")
        if (embedLyrics) assertEquals(lyrics.replace("\r", ""), TagIO.readEmbeddedLyrics(f).replace("\r", ""), "lirik $name")
        assertTrue(after.durationSec in 4.5..5.5, "durasi $name = ${after.durationSec}")

        // Hapus cover dan kosongkan album.
        TagIO.write(f, TagEdit(album = "", cover = CoverChange.Remove))
        val third = TagIO.read(f)
        assertFalse(third.hasCover, "hapus cover $name")
        assertEquals("", third.album, "hapus album $name")
        assertEquals("Judul Uji", third.title, "judul tetap $name")
        println("OK $name -> ${after.qualityLabel}, ${f.length()} byte")
    }

    @Test fun mp3() = roundTrip("a.mp3", "-c:a", "libmp3lame", "-b:a", "192k")
    @Test fun flac() = roundTrip("a.flac", "-c:a", "flac", "-sample_fmt", "s32", "-ar", "96000")
    @Test fun m4a() = roundTrip("a.m4a", "-c:a", "aac", "-b:a", "256k")
    @Test fun alac() = roundTrip("b.m4a", "-c:a", "alac")
    @Test fun ogg() = roundTrip("a.ogg", "-c:a", "libvorbis")
    @Test fun wav() = roundTrip("a.wav", "-c:a", "pcm_s16le")

    @Test fun losslessDetected() {
        assumeTrue(hasFfmpeg)
        val fl = TagIO.read(makeAudio("q.flac", "-c:a", "flac"))
        val mp = TagIO.read(makeAudio("q.mp3", "-c:a", "libmp3lame", "-b:a", "320k"))
        assertTrue(fl.lossless)
        assertFalse(mp.lossless)
        assertTrue(Quality.compare(fl, mp) > 0)
        val alac = TagIO.read(makeAudio("q.m4a", "-c:a", "alac"))
        assertTrue(alac.lossless, "ALAC lossless: ${alac.format}")
        assertTrue(alac.qualityLabel.startsWith("ALAC"), alac.qualityLabel)
    }

    private fun t(path: String, title: String = "", artist: String = "", dur: Double = 200.0, lossless: Boolean = false, kbps: Long = 0, sr: Int = 44100, bits: Int = 16, size: Long = 1000) =
        Track(path = path, size = size, lastModified = 0, title = title, artist = artist, durationSec = dur, lossless = lossless, bitrateKbps = kbps, sampleRate = sr, bitDepth = if (lossless) bits else 0)

    @Test fun duplicatesKeepBestQuality() {
        val tracks = listOf(
            t("/m/Yellow.mp3", "Yellow", "Coldplay", 269.0, kbps = 128),
            t("/m/Yellow (1).mp3", "Yellow", "Coldplay", 269.5, kbps = 320),
            t("/m/Yellow.flac", "Yellow", "Coldplay", 268.9, lossless = true, bits = 24, sr = 96000),
            t("/m/Yellow live.mp3", "Yellow", "Coldplay", 330.0, kbps = 320), // versi live: durasi beda
            t("/m/Fix You.mp3", "Fix You", "Coldplay", 295.0, kbps = 320),
            t("/m/Coldplay - Fix You (1).mp3", "", "", 295.2, kbps = 128), // tanpa tag: tebak dari nama file
        )
        val groups = Duplicates.find(tracks)
        assertEquals(2, groups.size, groups.toString())
        val yellow = groups.first { it.keep.title == "Yellow" }
        assertEquals("/m/Yellow.flac", yellow.keep.path)
        assertEquals(setOf("/m/Yellow.mp3", "/m/Yellow (1).mp3"), yellow.remove.map { it.path }.toSet())
        val fix = groups.first { it.keep.title == "Fix You" }
        assertEquals("/m/Fix You.mp3", fix.keep.path)
        assertEquals(listOf("/m/Coldplay - Fix You (1).mp3"), fix.remove.map { it.path })
    }

    @Test fun nameGuess() {
        assertEquals(NameGuess.Guess("Noah", "Separuh Aku", "1"), NameGuess.fromFileName("01 - Noah - Separuh Aku.mp3"))
        assertEquals(NameGuess.Guess("Sheila On 7", "Dan", ""), NameGuess.fromFileName("Sheila On 7 - Dan (1).flac"))
        assertEquals(NameGuess.Guess("", "1979", ""), NameGuess.fromFileName("1979.mp3"))
        assertEquals(NameGuess.Guess("", "Bohemian Rhapsody", "5"), NameGuess.fromFileName("05_Bohemian_Rhapsody.m4a"))
    }

    @Test fun lrc() {
        assertTrue(Lrc.isSynced("[00:01.00]a\n[00:02.00]b"))
        assertFalse(Lrc.isSynced("baris biasa\nlagi"))
        assertEquals("/m/a b.lrc", Lrc.sidecarPath("/m/a b.flac"))
        assertEquals("a\nb", Lrc.toPlain("[ti:J]\n[00:01.00]a\n[00:02.00][00:09.10]b"))
        assertTrue(Lrc.withHeader("[00:01.00]a\n[00:02.00]b", "J", "A", "").startsWith("[ti:J]\n[ar:A]\n"))
    }

    @Test fun libraryMarksNewFiles() {
        assumeTrue(hasFfmpeg)
        val root = File(dir, "lib").apply { mkdirs() }
        makeAudio("lib/x.mp3", "-c:a", "libmp3lame", seconds = 2)
        val first = Library.scan(root, LibraryCache())
        assertEquals(1, first.tracks.size)
        assertTrue(first.newPaths.isEmpty(), "scan pertama tidak menandai baru")
        makeAudio("lib/sub/y.flac", "-c:a", "flac", seconds = 2)
        File(root, "sub/y.lrc").writeText("[00:00.50]hai\n[00:01.00]lagi")
        val second = Library.scan(root, first.cache)
        assertEquals(2, second.tracks.size)
        assertEquals(setOf(File(root, "sub/y.flac").absolutePath), second.newPaths)
        assertTrue(second.tracks.first { it.ext == "flac" }.hasLrc)
        val third = Library.scan(root, second.cache)
        assertEquals(second.fresh, third.fresh, "badge BARU bertahan sampai ditangani")
        assertTrue(third.newPaths.isEmpty())
    }

    @Test fun parseItunes() {
        val body = """{"resultCount":1,"results":[{"trackName":"Yellow","artistName":"Coldplay","collectionName":"Parachutes","releaseDate":"2000-06-26T07:00:00Z","trackNumber":5,"primaryGenreName":"Alternative","trackTimeMillis":266773,"artworkUrl100":"https://x/100x100bb.jpg"}]}"""
        val m = ITunes.parse(body).single()
        assertEquals("2000", m.year)
        assertEquals("https://x/600x600bb.jpg", m.coverUrl)
        val local = t("/m/y.mp3", dur = 267.0)
        assertNotNull(Match.bestMeta(local, "Coldplay", "Yellow", listOf(m)))
        assertEquals(null, Match.bestMeta(local, "Coldplay", "Clocks", listOf(m)))
    }

    /** Uji ke internet sungguhan; dilewati bila offline. */
    @Test fun onlineLookup() {
        val res = runCatching { ITunes.search("Coldplay Yellow", "US") }.getOrNull()
        assumeTrue("offline", res != null)
        assertTrue(res!!.any { it.title.equals("Yellow", true) })
        val ly = LrcLib.find("Coldplay", "Yellow", "Parachutes", 267.0)
        assertNotNull(ly)
        assertTrue(Lrc.isSynced(ly.best), "lirik bertimestamp")
        println("Lirik: ${ly.best.lines().take(2)}")
    }
}
