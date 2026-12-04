package walktag.core

import java.text.Normalizer
import kotlin.math.abs

object Quality {
    /** Lebih besar = kualitas lebih tinggi. Lossless selalu di atas lossy. */
    fun compare(a: Track, b: Track): Int = compareValuesBy(
        a, b,
        { if (it.lossless) 1 else 0 },
        { it.bitDepth.coerceAtMost(32) },
        { it.sampleRate },
        { effectiveBitrate(it) },
        { it.size },
        { (if (it.hasCover) 1 else 0) + (if (it.hasLyrics) 1 else 0) + (5 - it.missing().size) },
    )

    private fun effectiveBitrate(t: Track): Long =
        if (t.bitrateKbps > 0) t.bitrateKbps
        else if (t.durationSec > 0) (t.size * 8 / 1000 / t.durationSec).toLong()
        else 0
}

data class DuplicateGroup(val keep: Track, val remove: List<Track>) {
    val all get() = listOf(keep) + remove
}

object Duplicates {
    /**
     * Kelompokkan lagu yang sama: artis+judul sama (dari tag, atau tebakan nama file)
     * dan durasi berbeda paling banyak [toleranceSec] detik.
     * Yang kualitasnya tertinggi disimpan, sisanya diusulkan untuk dihapus.
     */
    fun find(tracks: List<Track>, toleranceSec: Double = 3.0): List<DuplicateGroup> {
        val byKey = tracks.groupBy { key(it) }.filterKeys { it.isNotBlank() }
        val result = mutableListOf<DuplicateGroup>()
        for ((_, list) in byKey) {
            if (list.size < 2) continue
            // Pecah lagi berdasarkan durasi (versi live/remix berdurasi beda tidak dianggap duplikat).
            val clusters = mutableListOf<MutableList<Track>>()
            for (t in list.sortedBy { it.durationSec }) {
                val c = clusters.lastOrNull()
                if (c != null && durationsMatch(c.first(), t, toleranceSec)) c.add(t) else clusters.add(mutableListOf(t))
            }
            for (c in clusters) {
                if (c.size < 2) continue
                val sorted = c.sortedWith { x, y -> Quality.compare(y, x) }
                result += DuplicateGroup(sorted.first(), sorted.drop(1))
            }
        }
        return result.sortedBy { it.keep.displayTitle.lowercase() }
    }

    private fun durationsMatch(a: Track, b: Track, tol: Double): Boolean =
        a.durationSec <= 0 || b.durationSec <= 0 || abs(a.durationSec - b.durationSec) <= tol

    fun key(t: Track): String {
        val (artist, title) = if (t.title.isNotBlank()) {
            t.artist to t.title
        } else {
            val g = NameGuess.fromFileName(t.fileName)
            g.artist to g.title
        }
        val nt = norm(title)
        if (nt.isBlank()) return ""
        return norm(artist) + "|" + nt
    }

    private val NOISE = Regex(
        """\((?:\d+|copy|salinan)\)|\s-\s(?:copy|salinan)\b|\[(?:\d+\s?k(?:bps)?|flac|mp3|hi-?res|24bit|16bit)]""",
        RegexOption.IGNORE_CASE
    )

    fun norm(s: String): String {
        val noAccent = Normalizer.normalize(s, Normalizer.Form.NFKD).replace(Regex("\\p{M}+"), "")
        return NOISE.replace(noAccent.lowercase(), " ")
            .replace("&", " and ")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")
    }
}

/** Tebak artis/judul dari nama file seperti "01 - Artis - Judul (1).mp3". */
object NameGuess {
    data class Guess(val artist: String, val title: String, val trackNo: String)

    private val LEAD_NUM = Regex("""^\s*(\d{1,3})(?:\s*[-._)]\s*|\s+)""")
    private val COPY_SUFFIX = Regex("""\s*(\(\d+\)|-\s*copy|- salinan|\(copy\))\s*$""", RegexOption.IGNORE_CASE)

    fun fromFileName(fileName: String): Guess {
        var s = fileName.substringBeforeLast('.').replace('_', ' ').trim()
        s = COPY_SUFFIX.replace(s, "").trim()
        var no = ""
        LEAD_NUM.find(s)?.let { m ->
            // Jangan anggap judul yang memang angka ("1979") sebagai nomor trek.
            if (m.range.last + 1 < s.length) { no = m.groupValues[1].trimStart('0').ifEmpty { "0" }; s = s.substring(m.range.last + 1) }
        }
        val parts = s.split(Regex("""\s+[-–—]\s+""")).map { it.trim() }.filter { it.isNotEmpty() }
        return when {
            parts.size >= 2 -> Guess(parts[0], parts.drop(1).joinToString(" - "), no)
            else -> Guess("", s.trim(), no)
        }
    }
}
