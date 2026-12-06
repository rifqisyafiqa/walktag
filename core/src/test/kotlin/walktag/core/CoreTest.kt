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

    @Test fun autoSkipsCheckedFolders() {
        fun tr(path: String, mod: Long = 1) = Track(path = path, size = 10, lastModified = mod)
        val a1 = tr("/m/A/1.mp3"); val a2 = tr("/m/A/2.mp3"); val b1 = tr("/m/B/1.mp3")
        var c = LibraryCache(root = "/m", tracks = listOf(a1, a2, b1))
        // Belum ada yang dicek: semua dicari, urut per folder.
        assertEquals(listOf(a1, a2, b1), Library.planAuto(c, listOf(b1, a1, a2)).pending)
        // Folder A selesai dicek: seluruh folder dilewati.
        c = Library.markChecked(c, listOf(a1, a2))
        val p = Library.planAuto(c, listOf(a1, a2, b1))
        assertEquals(listOf(b1), p.pending)
        assertEquals(1, p.doneFolders)
        assertEquals(1, p.pendingFolders)
        // Lagu baru di folder A, atau lagu yang berubah, tetap dicari; sisanya tidak.
        val a3 = tr("/m/A/3.mp3"); val a2b = a2.copy(lastModified = 2)
        assertEquals(listOf(a2b, a3), Library.planAuto(c, listOf(a1, a2b, a3)).pending)
        // Cek ulang paksa dan lupakan riwayat per folder.
        assertEquals(3, Library.planAuto(c, listOf(a1, a2, b1), recheck = true).pending.size)
        c = Library.markChecked(c, listOf(b1))
        val forgotA = Library.forgetChecked(c, "/m/A")
        assertEquals(listOf(a1, a2), Library.planAuto(forgotA, listOf(a1, a2, b1)).pending)
        assertTrue(Library.forgetChecked(c).checked.isEmpty())
    }

    @Test fun cacheJsonKeepsChecked() {
        val f = File(dir, "lib.json")
        val c = LibraryCache(root = "/m", checked = mapOf("/m/A/1.mp3" to 5L))
        Library.saveCache(f, c)
        assertEquals(c.checked, Library.loadCache(f).checked)
        // Cache versi lama (tanpa field baru) tetap terbaca.
        f.writeText("""{"root":"/m","tracks":[],"seen":["/m/x.mp3"],"fresh":[]}""")
        assertEquals(setOf("/m/x.mp3"), Library.loadCache(f).seen)
    }

    @Test fun albumApplyMatchesFolder() {
        fun tr(name: String, dur: Double, title: String = "", no: String = "") =
            Track(path = "/m/Slint/1991 – Spiderland/$name", size = 1, lastModified = 1, title = title, trackNo = no, durationSec = dur)
        fun om(no: Int, title: String, dur: Double) =
            OnlineMeta(title = title, artist = "Slint", album = "Spiderland", trackNo = "$no", durationSec = dur, collectionId = 7)
        val online = listOf(
            om(1, "Breadcrumb Trail", 355.0), om(2, "Nosferatu Man", 335.0), om(3, "Don, Aman", 386.0),
            om(4, "Washer", 530.0), om(5, "For Dinner...", 306.0), om(6, "Good Morning, Captain", 459.0),
        )
        val local = listOf(
            tr("01 - Breadcrumb Trail.flac", 360.0),
            tr("03 - Don, Aman.flac", 390.0),
            tr("04 - Washer.flac", 545.0, title = "Washer - vinyl", no = "4"),
            tr("05 - For Dinner....flac", 310.0),
            tr("06 - track six.flac", 470.0), // judul tak mirip → nomor trek
        )
        val m = AlbumApply.match(local, online)
        assertEquals("Breadcrumb Trail", m[local[0].path]?.title)
        assertEquals("Don, Aman", m[local[1].path]?.title)
        assertEquals("Washer", m[local[2].path]?.title)
        assertEquals("For Dinner...", m[local[3].path]?.title)
        assertEquals("Good Morning, Captain", m[local[4].path]?.title)

        val fields = AlbumFields("Spiderland", "Slint", "Slint", "1991", "Rock")
        val e1 = AlbumApply.editFor(local[4], fields, m[local[4].path], CoverChange.Keep)
        assertEquals("Good Morning, Captain", e1.title, "judul dari nama file diganti judul album")
        assertEquals("6", e1.trackNo)
        assertEquals("Spiderland", e1.album); assertEquals("Slint", e1.artist)
        val e2 = AlbumApply.editFor(local[2], fields, m[local[2].path], CoverChange.Keep)
        assertEquals(null, e2.title, "judul yang sudah diisi pengguna tidak ditimpa")
        assertEquals(null, e2.trackNo)
        assertEquals("1991", e2.year)
        // Genre di editor kosong → pakai genre dari daftar lagu album online.
        val noGenre = fields.copy(genre = "")
        val e3 = AlbumApply.editFor(local[0], noGenre, m[local[0].path]!!.copy(genre = "Post-Rock"), CoverChange.Keep)
        assertEquals("Post-Rock", e3.genre)
    }

    @Test fun parseItunesAlbumLookup() {
        val body = """{"resultCount":2,"results":[
            {"wrapperType":"collection","collectionId":7,"collectionName":"Spiderland","artistName":"Slint"},
            {"wrapperType":"track","trackName":"Washer","artistName":"Slint","collectionName":"Spiderland","collectionId":7,"trackNumber":4,"discNumber":1}]}"""
        val r = ITunes.parse(body).single()
        assertEquals(7L, r.collectionId)
        assertEquals("4", r.trackNo)
        assertEquals("1", r.discNo)
    }

    @Test fun genresFromWalkman() {
        // Daftar genre asli di NW-A105 pengguna (MediaStore).
        val real = listOf(
            "Alternativ und Indie", "Hip-Hop/Rap", "Hip Hop", "Rap", "Experimental | Dub", "Soul", "Jazz, Reggae", "Pop",
            "Pop, Soul, R&B", "Hip-Hop", "Alternative & Indie", "Rap/Hip Hop", "Electronic", "Électronique", "Glitch Hop",
            "Indie-Pop, Electro-Pop, Dream-Pop", "R&B", "Alternatif et Indé", "Hip-Hop | Ambient", "Hip-Hop | Rap",
            "Experimental Hip Hop", "Soul/Funk/R&B", "Rap/Hip-Hop", "Latin Alternative", "Reggae", "Trip Hop", "Rock", "Metal",
            "Pop/Rock", "Dub", "Dance", "Miscellaneous", "K-Pop", "Indie Pop", "Folk/Americana", "Folk / Indie",
            "Folk-rock, Indie folk", "Folk-Rock, Indie Folk", "Indie Folk", "Drone / Dark Ambient", "Post-rock", "Post-Rock",
            "Score", "Alternative", "Indiefolk, Psychedelicpop, Dreampop", "Electronic, Pop",
            "Psychedelic Rock, Neo-Psychedelia, Psychedelic Pop", "Indie Rock", "RnB, Pop, Alternative-RnB",
            "Experimental Folk Accoustic", "Other", "Grunge", "Art Pop", "Math Rock", "R&B/Soul", "Horrorcore",
            "Industrial Hip Hop", "Grime", "Indie", "Post-Punk, Shoegaze", "Death Metal", "Nas", "Trap",
            "Alternative; Rap/Hip Hop", "Hip hop", "Drain", "Hip Hop/Rap", "ヒップホップ", "Hard Rock", "Alternativo & Indie", "Folk", "Eletrônica",
        )
        // Hanya beda tulisan/bahasa → selalu disatukan.
        for (g in listOf("Hip Hop", "Rap", "Hip-Hop", "Rap/Hip Hop", "Hip-Hop | Rap", "Rap/Hip-Hop", "Hip hop", "Hip Hop/Rap", "ヒップホップ"))
            assertEquals("Hip-Hop/Rap", Genres.same(g), g)
        for (g in listOf("Alternativ und Indie", "Alternative & Indie", "Alternatif et Indé", "Alternativo & Indie"))
            assertEquals("Alternative", Genres.same(g), g)
        assertEquals("Electronic", Genres.same("Électronique")); assertEquals("Electronic", Genres.same("Eletrônica"))
        assertEquals("R&B/Soul", Genres.same("Soul/Funk/R&B")); assertEquals("Soundtrack", Genres.same("Score"))
        assertEquals("Other", Genres.same("Miscellaneous"))
        // Subgenre → induk.
        assertEquals("Rock", Genres.family("Post-Rock")); assertEquals("Rock", Genres.family("Math Rock"))
        assertEquals("Folk", Genres.family("Folk-rock, Indie folk")); assertEquals("Hip-Hop/Rap", Genres.family("Horrorcore"))
        assertEquals("Electronic", Genres.family("Trip Hop")); assertEquals("Reggae", Genres.family("Dub"))
        assertEquals("Alternative", Genres.family("Indie Pop")); assertEquals("Metal", Genres.family("Death Metal"))

        val grouped = Genres.plan(real).associate { it.from to it.to }
        val after = real.map { grouped[it] ?: it }.toSet()
        println("Genre setelah dirapikan (${real.size} → ${after.size}): ${after.sorted()}")
        assertTrue(after.size <= 16, "genre harus jauh lebih sedikit: $after")
        // Tanpa pengelompokan subgenre: hanya ejaan yang disatukan, Post-rock + Post-Rock jadi satu.
        val exactOnly = Genres.plan(real, groupSubgenres = false).associate { it.from to it.to }
        assertEquals(exactOnly["Post-rock"] ?: "Post-rock", exactOnly["Post-Rock"] ?: "Post-Rock")
        assertEquals(null, exactOnly["Indie Rock"])
    }

    @Test fun localAssets() {
        val d = File(dir, "assets/Album").apply { mkdirs() }
        File(d, "back.jpg").writeBytes(ByteArray(2048)); File(d, "booklet 01.jpg").writeBytes(ByteArray(2048))
        assertEquals(null, LocalAssets.coverFor(d), "back/booklet bukan cover")
        File(d, "Cover.JPG").writeBytes(ByteArray(2048))
        assertEquals("Cover.JPG", LocalAssets.coverFor(d)?.name)
        val disc = File(d, "CD1").apply { mkdirs() }
        assertEquals("Cover.JPG", LocalAssets.coverFor(disc)?.name, "folder CD1 memakai cover induk")
        val song = File(d, "01 - Lagu.flac").apply { writeBytes(ByteArray(10)) }
        assertEquals(null, LocalAssets.lyricsFor(song))
        File(d, "foo_dr.txt").writeText("bukan\nlirik")
        assertEquals(null, LocalAssets.lyricsFor(song), "txt lain tidak dipakai")
        File(d, "01 - Lagu.txt").writeText("﻿baris satu\nbaris dua\n")
        assertEquals("baris satu\nbaris dua", LocalAssets.lyricsFor(song))
    }

    @Test fun organizerPlan() {
        val root = File(dir, "org/Music").apply { mkdirs() }
        val r = root.absolutePath.replace('\\', '/')
        fun song(rel: String, title: String, artist: String, album: String, albumArtist: String = ""): Track {
            val f = File(root, rel).apply { parentFile.mkdirs(); writeBytes(ByteArray(10)) }
            return Track(f.absolutePath.replace('\\', '/'), 10, 0, title = title, artist = artist, album = album, albumArtist = albumArtist)
        }
        // A downloaded album folder with a cover and lyrics: whole folder moves and is renamed.
        val ok1 = song("Downloads/Radiohead - OK Computer (1997) [FLAC]/01 Airbag.flac", "Airbag", "Radiohead", "OK Computer")
        val ok2 = song("Downloads/Radiohead - OK Computer (1997) [FLAC]/02 Paranoid Android.flac", "Paranoid Android", "Radiohead", "OK Computer")
        File(root, "Downloads/Radiohead - OK Computer (1997) [FLAC]/cover.jpg").writeBytes(ByteArray(5))
        File(root, "Downloads/Radiohead - OK Computer (1997) [FLAC]/01 Airbag.lrc").writeText("[00:01.00]x")
        // Loose songs in the root, with feat. and a mixed-case artist that already has a folder.
        File(root, "radiohead").mkdirs()
        val feat = song("Drake - Take Care.mp3", "Take Care", "Drake feat. Rihanna", "Take Care")
        val loose = song("Creep.mp3", "Creep", "Radiohead", "Pablo Honey")
        // Compilation without album artist.
        val c1 = song("Mix/a.mp3", "A", "Artist One", "Summer Hits")
        val c2 = song("Mix/b.mp3", "B", "Artist Two", "Summer Hits")
        val c3 = song("Mix/c.mp3", "C", "Artist Three", "Summer Hits")
        // Disc folders stay as subfolders.
        val d1 = song("Pink Floyd - The Wall/CD1/01.flac", "In the Flesh?", "Pink Floyd", "The Wall")
        // Already in place, and missing tags.
        val done = song("Slint/Spiderland/01 Breadcrumb Trail.flac", "Breadcrumb Trail", "Slint", "Spiderland")
        val untagged = song("unknown.mp3", "", "", "")
        // Illegal characters.
        val acdc = song("x/Back In Black.mp3", "Back In Black", "AC/DC", "Back In Black: Remastered?")

        val plan = Organizer.plan(root, listOf(ok1, ok2, feat, loose, c1, c2, c3, d1, done, untagged, acdc))
        val byTrack = plan.groups.flatMap { g -> g.tracks.map { it.path to g } }.toMap()

        val okc = byTrack.getValue(ok1.path)
        assertTrue(okc.wholeFolder)
        assertEquals("$r/radiohead/OK Computer", okc.target, "existing folder spelling is kept")
        assertTrue(okc.extras.any { it.endsWith("cover.jpg") } && okc.extras.any { it.endsWith(".lrc") })
        assertEquals("$r/Drake/Take Care", byTrack.getValue(feat.path).target)
        assertEquals("$r/radiohead/Pablo Honey", byTrack.getValue(loose.path).target)
        assertFalse(byTrack.getValue(loose.path).wholeFolder, "music root is never moved")
        assertEquals("$r/Various Artists/Summer Hits", byTrack.getValue(c1.path).target)
        assertEquals("$r/Pink Floyd/The Wall/CD1", byTrack.getValue(d1.path).target)
        assertEquals("$r/AC_DC/Back In Black_ Remastered_", byTrack.getValue(acdc.path).target)
        assertEquals(1, plan.inPlace)
        assertEquals(done.path !in byTrack, true)
        assertEquals("No album tag", plan.skipped.single { it.track == untagged }.reason)

        // A file with the same name already at the destination is skipped, not overwritten.
        File(root, "radiohead/Pablo Honey").mkdirs(); File(root, "radiohead/Pablo Honey/Creep.mp3").writeBytes(ByteArray(3))
        val again = Organizer.plan(root, listOf(loose))
        assertTrue(again.groups.isEmpty())
        assertTrue(again.skipped.single().reason.startsWith("A file with this name"))
    }

    @Test fun importPlanAndZip() {
        val base = File(dir, "imp").apply { deleteRecursively(); mkdirs() }
        val music = File(base, "Music").apply { mkdirs() }
        val dl = File(base, "Download").apply { mkdirs() }
        val m = music.absolutePath.replace('\\', '/')
        val old = System.currentTimeMillis() - 120_000
        fun file(parent: File, rel: String) = File(parent, rel).apply { parentFile.mkdirs(); writeBytes(ByteArray(10)); setLastModified(old) }

        // A Bandcamp-style zip with a "../" entry that must not escape, plus a cover.
        val zip = File(dl, "Artist - Album.zip")
        java.util.zip.ZipOutputStream(zip.outputStream()).use { z ->
            for (n in listOf("Artist - Album - 01 One.flac", "Artist - Album - 02 Two.flac", "cover.jpg", "../evil.flac", "readme.html")) {
                z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(ByteArray(10)); z.closeEntry()
            }
        }
        zip.setLastModified(old)
        file(dl, "Single.mp3")
        file(dl, "Chat Video/clip.mp4") // a video, not a song
        file(dl, "Album/01.flac"); file(dl, "Album/folder.jpg"); file(dl, "Album/01.lrc")
        file(dl, "still.flac").setLastModified(System.currentTimeMillis())
        file(dl, "half.mp3.crdownload")
        file(music, "Old/x.mp3")

        val found = Imports.find(dl, m)
        assertEquals(listOf("01.flac", "Single.mp3"), found.audio.map { it.name }.sorted())
        assertEquals(listOf("Artist - Album.zip"), found.zips.map { it.name })
        assertEquals(setOf("still.flac", "half.mp3.crdownload"), found.downloading.map { it.name }.toSet())
        assertEquals(3, found.count, "1 zip + 2 songs")

        val staging = File(base, "staging/Artist - Album")
        assertEquals(3, Imports.extract(zip, staging), "two songs + the ../evil.flac entry kept inside")
        assertTrue(File(staging, "evil.flac").exists() && !File(base, "staging/evil.flac").exists())
        assertTrue(File(staging, "cover.jpg").exists())
        assertFalse(File(staging, "readme.html").exists())

        fun t(f: File, title: String, artist: String, album: String, issue: String? = null) =
            Track(f.absolutePath.replace('\\', '/'), 10, old, title = title, artist = artist, album = album, playIssue = issue)
        val one = t(File(staging, "Artist - Album - 01 One.flac"), "One", "Artist", "Album")
        val two = t(File(staging, "Artist - Album - 02 Two.flac"), "Two", "Artist", "Album", issue = "cut short")
        val single = t(File(dl, "Single.mp3"), "Single", "Someone", "Single")
        val inLib = t(File(dl, "Album/01.flac"), "Dup", "Old", "Old")
        File(music, "Old/Old").mkdirs(); File(music, "Old/Old/01.flac").writeBytes(ByteArray(3))
        val untagged = t(File(dl, "noalbum.mp3"), "X", "Y", "")

        val plan = Organizer.planImport(music, listOf(one, two, single, inLib, untagged))
        val byPath = plan.groups.flatMap { g -> g.tracks.map { it.path to g } }.toMap()
        assertEquals("$m/Artist/Album", byPath.getValue(one.path).target)
        assertTrue(byPath.getValue(one.path).extras.any { it.endsWith("cover.jpg") })
        assertEquals("$m/Someone/Single", byPath.getValue(single.path).target)
        assertEquals(setOf(one.path, single.path), byPath.keys)
        val reasons = plan.skipped.associate { it.track.path to it.reason }
        assertTrue(reasons.getValue(two.path).startsWith("May not play"))
        assertEquals("Already in your library", reasons.getValue(inLib.path))
        assertEquals("No album tag", reasons.getValue(untagged.path))
    }

    @Test fun playability() {
        val f = File(dir, "play/zero.flac").apply { parentFile.mkdirs(); writeBytes(ByteArray(2_000_000)) }
        val base = Track(f.path, f.length(), 0, durationSec = 200.0, sampleRate = 44100, bitDepth = 16, lossless = true)
        assertNotNull(Playability.check(f, base), "tiny data for 200 s of CD audio")
        assertEquals("No audio length (0:00)", Playability.check(f, base.copy(durationSec = 0.0)))
        val big = base.copy(size = 2_000_000, durationSec = 20.0)
        assertEquals("Audio data is empty (all zeros)", Playability.check(f, big))
        val noisy = File(dir, "play/ok.flac").apply { writeBytes(ByteArray(2_000_000) { (it * 31 + 7).toByte() }) }
        assertEquals(null, Playability.check(noisy, big.copy(path = noisy.path)))
    }

    @Test fun aiffHeader() {
        fun aiff(name: String, aifc: Boolean, comp: String, frames: Int, rateExt: ByteArray, dataBytes: Int): File {
            val out = java.io.ByteArrayOutputStream(); val d = java.io.DataOutputStream(out)
            val comm = java.io.ByteArrayOutputStream().also { c ->
                val cd = java.io.DataOutputStream(c)
                cd.writeShort(1); cd.writeInt(frames); cd.writeShort(16); cd.write(rateExt)
                if (aifc) { cd.writeBytes(comp); cd.writeByte(0); cd.writeByte(0) }
            }.toByteArray()
            d.writeBytes("FORM"); d.writeInt(4 + 8 + comm.size + 8 + dataBytes); d.writeBytes(if (aifc) "AIFC" else "AIFF")
            d.writeBytes("COMM"); d.writeInt(comm.size); d.write(comm)
            d.writeBytes("SSND"); d.writeInt(dataBytes); d.write(ByteArray(dataBytes) { (it % 251 + 1).toByte() })
            return File(dir, "aiff/$name").apply { parentFile.mkdirs(); writeBytes(out.toByteArray()) }
        }
        val r22050 = byteArrayOf(0x40, 0x0D, 0xAC.toByte(), 0x44, 0, 0, 0, 0, 0, 0)
        val r44100 = byteArrayOf(0x40, 0x0E, 0xAC.toByte(), 0x44, 0, 0, 0, 0, 0, 0)
        // Enhanced-CD style clip: IMA4-compressed AIFC, 1764 packets of 64 samples at 22.05 kHz ≈ 5.1 s.
        val ima = Aiff.read(aiff("BAST1.AIF", true, "ima4", 1764, r22050, 34 * 1764))!!
        assertEquals(22050.0, ima.rate)
        assertEquals(5.12, ima.durationSec, 0.01)
        val imaFile = File(dir, "aiff/BAST1.AIF")
        val t = Track(imaFile.path, imaFile.length(), 0, durationSec = 0.0, sampleRate = 22050, bitDepth = 16, lossless = true)
        assertTrue(Playability.check(imaFile, t)!!.startsWith("Compressed AIFF (ima4)"))
        // Plain AIFF: 10 s of 16-bit mono at 44.1 kHz is fine once its length is known.
        val pcm = aiff("METH1.AIF", false, "", 441_000, r44100, 882_000)
        assertEquals(10.0, Aiff.read(pcm)!!.durationSec, 0.01)
        assertEquals(null, Playability.check(pcm, Track(pcm.path, pcm.length(), 0, durationSec = 10.0, sampleRate = 44100, bitDepth = 16, lossless = true)))
        // Not AIFF at all.
        assertEquals(null, Aiff.read(File(dir, "aiff/not.aif").apply { writeText("fLaC and other things") }))
    }

    /** Real files from a device, when WALKTAG_SAMPLES points at a folder holding them (skipped otherwise). */
    @Test fun realSamples() {
        val d = System.getenv("WALKTAG_SAMPLES")?.let(::File)
        assumeTrue("no samples", d != null && d.isDirectory)
        TagIO.configure(android = false)
        d!!.listFiles().orEmpty().filter { AudioExt.isAudio(it.name) }.sortedBy { it.name }.forEach { f ->
            val t = TagIO.read(f)
            println("SAMPLE ${f.name}: ${"%.1f".format(t.durationSec)} s, ${t.qualityLabel}, error=${t.readError}, issue=${t.playIssue}")
        }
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

    @Test fun coverDonor() {
        fun t(path: String, album: String, artist: String = "The Alchemist", aa: String = "", cover: Boolean = false) =
            Track(path = path, size = 1, lastModified = 1, album = album, artist = artist, albumArtist = aa, hasCover = cover)
        val noArt = t("/m/The Alchemist/1st Infantry/01.flac", "1st Infantry", artist = "The Alchemist feat. Prodigy")
        val withArt = t("/m/The Alchemist/1st Infantry/02.flac", "1st Infantry", cover = true)
        val elsewhere = t("/m/Alchemist/1st Infantry/03.flac", "1st infantry ", cover = true)
        val otherAlbum = t("/m/The Alchemist/1st Infantry/04.flac", "Chemical Warfare", cover = true)
        // Folder sama + album sama, walau artisnya "feat." berbeda.
        assertEquals(withArt, Library.coverDonor(noArt, listOf(noArt, otherAlbum, elsewhere, withArt)))
        // Folder lain: harus artis album sama.
        val lone = t("/m/Alchemist/1st Infantry/05.flac", "1st Infantry")
        assertEquals(withArt, Library.coverDonor(lone, listOf(lone, withArt)))
        assertEquals(null, Library.coverDonor(t("/x/Other/a.mp3", "1st Infantry", artist = "Someone"), listOf(withArt)))
        // Album kosong / album lain: tidak ada donor.
        assertEquals(null, Library.coverDonor(t("/m/The Alchemist/1st Infantry/06.flac", ""), listOf(withArt)))
        assertEquals(null, Library.coverDonor(t("/m/x/a.flac", "Smile"), listOf(otherAlbum)))
        // Tidak memakai lagu yang rusak.
        assertEquals(null, Library.coverDonor(noArt, listOf(withArt.copy(readError = "bad"))))
    }

    @Test fun emptyFolders() {
        val root = Files.createTempDirectory("music").toFile()
        File(root, "A/Album1").mkdirs(); File(root, "A/Album1/song.mp3").writeText("x")
        File(root, "A/Empty/Sub/Deeper").mkdirs()            // kosong bertingkat → satu folder teratas
        File(root, "B/Cover").mkdirs(); File(root, "B/Cover/cover.jpg").writeText("x") // bukan lagu tapi tetap file
        File(root, "C").mkdirs()                             // kosong
        File(root, ".hidden").mkdirs()                       // tersembunyi: dilewati
        File(root, "D/.thumbs").mkdirs()                     // hanya berisi folder tersembunyi kosong → kosong
        val found = Library.emptyFolders(root).map { it.relativeTo(root).path.replace('\\', '/') }.sorted()
        assertEquals(listOf("A/Empty", "C", "D"), found)
        assertTrue(Library.emptyFolders(File(root, "A/Album1")).isEmpty())
        // Folder yang baru saja dibuat tidak disentuh.
        File(root, "C").setLastModified(System.currentTimeMillis())
        val old = System.currentTimeMillis() - 3_600_000
        listOf("A/Empty", "A/Empty/Sub", "A/Empty/Sub/Deeper", "D", "D/.thumbs").forEach { File(root, it).setLastModified(old - 1000) }
        val recent = Library.emptyFolders(root, olderThan = old).map { it.relativeTo(root).path.replace('\\', '/') }.sorted()
        assertEquals(listOf("A/Empty", "D"), recent)
    }

    private fun image(w: Int, h: Int, format: String, progressive: Boolean = false): ByteArray {
        val img = java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val out = java.io.ByteArrayOutputStream()
        if (format == "jpg") {
            val wr = javax.imageio.ImageIO.getImageWritersByFormatName("jpg").next()
            val p = wr.defaultWriteParam
            if (progressive) p.progressiveMode = javax.imageio.ImageWriteParam.MODE_DEFAULT
            javax.imageio.ImageIO.createImageOutputStream(out).use { os -> wr.output = os; wr.write(null, javax.imageio.IIOImage(img, null, null), p) }
        } else javax.imageio.ImageIO.write(img, format, out)
        return out.toByteArray()
    }

    @Test fun coverCheck() {
        val good = image(600, 600, "jpg")
        CoverCheck.imageInfo(good)!!.let { assertEquals("jpeg", it.format); assertEquals(600, it.width); assertFalse(it.progressive) }
        assertEquals(null, CoverCheck.issue(listOf(CoverCheck.Pic(3, "image/jpeg", good))))
        assertEquals(null, CoverCheck.issue(emptyList()))
        // Marked "Other": Poweramp shows nothing. MP4 has no picture type, so it's fine there.
        assertTrue(CoverCheck.issue(listOf(CoverCheck.Pic(0, "image/jpeg", good)))!!.contains("Other"))
        assertEquals(null, CoverCheck.issue(listOf(CoverCheck.Pic(0, "image/jpeg", good)), typed = false))
        // Only the first picture counts: players take that one.
        assertTrue(CoverCheck.issue(listOf(CoverCheck.Pic(4, "image/jpeg", good), CoverCheck.Pic(3, "image/jpeg", good))) != null)
        val prog = image(600, 600, "jpg", progressive = true)
        assertTrue(CoverCheck.imageInfo(prog)!!.progressive)
        assertTrue(CoverCheck.issue(listOf(CoverCheck.Pic(3, "image/jpeg", prog)))!!.contains("progressive"))
        val big = image(3000, 3000, "png")
        CoverCheck.imageInfo(big)!!.let { assertEquals("png", it.format); assertEquals(3000, it.height) }
        assertTrue(CoverCheck.issue(listOf(CoverCheck.Pic(3, "image/png", big)))!!.contains("too large"))
        assertTrue(CoverCheck.issue(listOf(CoverCheck.Pic(3, "image/png", image(500, 500, "png"))))!!.contains("PNG"))
        assertTrue(CoverCheck.issue(listOf(CoverCheck.Pic(3, "image/jpeg", image(1600, 1600, "jpg"))))!!.contains("too large"))
        assertEquals("gif", CoverCheck.imageInfo(image(10, 20, "gif"))!!.format)
        assertTrue(CoverCheck.issue(listOf(CoverCheck.Pic(3, "image/jpeg", ByteArray(100) { 7 })))!!.contains("can't be read"))
    }

    @Test fun cueFolderNeedsCover() {
        val root = Files.createTempDirectory("cue").toFile()
        val a = File(root, "Album A").apply { mkdirs() }
        val b = File(root, "Album B").apply { mkdirs() }
        File(a, "album.cue").writeText("FILE \"album.flac\" WAVE")
        File(b, "album.cue").writeText("FILE \"album.flac\" WAVE")
        File(b, "cover.jpg").writeBytes(image(600, 600, "jpg"))
        val ts = mutableListOf(
            Track(File(a, "album.flac").invariantSeparatorsPath, 1, 1, hasCover = true),
            Track(File(b, "album.flac").invariantSeparatorsPath, 1, 1, hasCover = true),
        )
        Library.markCueFolders(ts)
        assertEquals(CoverCheck.CUE_NO_FOLDER_COVER, ts[0].coverProblem)
        assertEquals(null, ts[1].coverProblem)
        File(a, "cover.jpg").writeBytes(image(600, 600, "jpg"))
        Library.markCueFolders(ts)
        assertEquals(null, ts[0].coverProblem)
    }

    @Test fun flacCoverFixKeepsAudio() {
        assumeTrue("ffmpeg tidak ada", hasFfmpeg)
        val f = makeAudio("fix/a.flac", "-c:a", "flac")
        val before = CoverCheck.flacAudioHash(f)
        assertNotNull(before)
        TagIO.write(f, TagEdit(cover = CoverChange.Set(Cover(jpeg, "image/jpeg", 600, 600))))
        assertEquals(before, CoverCheck.flacAudioHash(f))
        assertEquals(null, TagIO.read(f).coverIssue)
    }
}
