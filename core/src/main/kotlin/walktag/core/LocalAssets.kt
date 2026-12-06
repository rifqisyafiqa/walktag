package walktag.core

import java.io.File

/** Cover & lirik yang sudah ada di folder lagu, dipakai sebelum mencari di internet. */
object LocalAssets {
    private val IMAGE_EXT = setOf("jpg", "jpeg", "png")

    /** Nama file cover depan, urut prioritas. Booklet/back/disc/inside sengaja tidak dipakai. */
    private val COVER_NAMES = listOf("cover", "front", "folder", "albumart", "album", "artwork", "frontcover", "front cover", "cover front")
    private val NOT_COVER = Regex("""back|booklet|inside|inlay|disc|cd\d|matrix|photo|tray|obi|spine|label|insert|digipa|small""", RegexOption.IGNORE_CASE)
    /** Subfolder tempat scan cover biasa disimpan. */
    private val ART_DIRS = setOf("scans", "scan", "artwork", "art", "covers", "cover", "images")

    private fun images(dir: File): List<File> =
        dir.listFiles()?.filter { it.isFile && it.extension.lowercase() in IMAGE_EXT && !it.name.startsWith(".") && it.length() > 1024 }.orEmpty()

    private fun pick(files: List<File>): File? {
        for (n in COVER_NAMES) files.firstOrNull { it.nameWithoutExtension.equals(n, true) }?.let { return it }
        // "AlbumArt_{GUID}_Large.jpg" (Windows Media Player)
        files.firstOrNull { it.name.startsWith("AlbumArt", true) && it.name.contains("large", true) }?.let { return it }
        files.firstOrNull { f -> COVER_NAMES.any { f.nameWithoutExtension.startsWith(it, true) } && !NOT_COVER.containsMatchIn(f.name) }?.let { return it }
        // "Sleeve Front.png", "01 Front.jpg"
        files.firstOrNull { f -> f.nameWithoutExtension.contains("front", true) && !NOT_COVER.containsMatchIn(f.name) }?.let { return it }
        return null
    }

    /** Cover depan untuk lagu di [dir]: di folder itu sendiri, subfolder scan, atau (untuk folder "CD1/Disc 2") folder induknya. */
    fun coverFor(dir: File): File? {
        val here = images(dir)
        pick(here)?.let { return it }
        dir.listFiles()?.filter { it.isDirectory && it.name.lowercase() in ART_DIRS }?.forEach { sub -> pick(images(sub))?.let { return it } }
        // Satu-satunya gambar di folder, dan bukan booklet/back → anggap cover.
        here.singleOrNull()?.takeIf { !NOT_COVER.containsMatchIn(it.name) }?.let { return it }
        if (DISC_DIR.matches(dir.name)) dir.parentFile?.let { p -> pick(images(p))?.let { return it } }
        return null
    }

    private val DISC_DIR = Regex("""(?i)^(cd|disc|disk)\s*\d+.*""")

    /** Lirik teks dengan nama sama dengan lagunya ("01 - Judul.txt"), bila ada dan tidak kosong. */
    fun lyricsFor(audio: File): String? {
        val dir = audio.parentFile ?: return null
        val base = audio.nameWithoutExtension
        val f = dir.listFiles()?.firstOrNull { it.isFile && it.extension.equals("txt", true) && it.nameWithoutExtension.equals(base, true) }
            ?: return null
        if (f.length() == 0L || f.length() > 200_000) return null
        val text = runCatching { f.readText(Charsets.UTF_8).removePrefix("﻿") }.getOrNull()?.trim() ?: return null
        return text.takeIf { it.lines().count { l -> l.isNotBlank() } >= 2 }
    }

    /** .lrc dengan nama sama tapi beda huruf besar/kecil (mis. "Lagu.LRC"), yang tidak terdeteksi sebagai sidecar. */
    fun lrcAnyCase(audio: File): File? {
        val exact = Lrc.sidecarFor(audio)
        if (exact.exists()) return exact
        val base = audio.nameWithoutExtension
        return audio.parentFile?.listFiles()?.firstOrNull { it.isFile && it.extension.equals("lrc", true) && it.nameWithoutExtension.equals(base, true) }
    }
}
