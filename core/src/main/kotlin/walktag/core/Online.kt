package walktag.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs

/** Hasil pencarian metadata dari internet. */
@Serializable
data class OnlineMeta(
    val title: String,
    val artist: String,
    val album: String = "",
    val albumArtist: String = "",
    val year: String = "",
    val trackNo: String = "",
    val genre: String = "",
    val durationSec: Double = 0.0,
    val coverUrl: String = "",
)

@Serializable
data class LyricsResult(
    val id: Long = 0,
    val trackName: String? = null,
    val artistName: String? = null,
    val albumName: String? = null,
    val duration: Double? = null,
    val instrumental: Boolean = false,
    val plainLyrics: String? = null,
    val syncedLyrics: String? = null,
) {
    /** Lirik bertimestamp lebih disukai (bisa bergulir di Walkman). */
    val best: String get() = syncedLyrics?.takeIf { it.isNotBlank() } ?: plainLyrics.orEmpty()
}

object Http {
    var userAgent = "WalkTag/0.1 (tag editor untuk Walkman)"

    fun get(url: String, timeoutMs: Int = 15_000): Pair<Int, ByteArray> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs
        c.setRequestProperty("User-Agent", userAgent)
        c.instanceFollowRedirects = true
        try {
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            return code to (stream?.use { it.readBytes() } ?: ByteArray(0))
        } finally {
            c.disconnect()
        }
    }

    fun getText(url: String): Pair<Int, String> = get(url).let { (c, b) -> c to b.toString(Charsets.UTF_8) }
    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}

private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

object ITunes {
    @Serializable
    private data class Resp(val results: List<Item> = emptyList())

    @Serializable
    private data class Item(
        val trackName: String? = null,
        val artistName: String? = null,
        val collectionName: String? = null,
        val collectionArtistName: String? = null,
        val releaseDate: String? = null,
        val trackNumber: Int? = null,
        val primaryGenreName: String? = null,
        val trackTimeMillis: Long? = null,
        val artworkUrl100: String? = null,
    )

    /** Cari lagu. [country] kode toko iTunes (ID, US, JP, ...). */
    fun search(term: String, country: String = "ID", limit: Int = 15): List<OnlineMeta> {
        val url = "https://itunes.apple.com/search?media=music&entity=song&limit=$limit" +
            "&country=${Http.enc(country)}&term=${Http.enc(term)}"
        val (code, body) = Http.getText(url)
        if (code != 200) throw IOException("iTunes HTTP $code")
        return parse(body)
    }

    fun parse(body: String): List<OnlineMeta> =
        json.decodeFromString<Resp>(body).results.filter { !it.trackName.isNullOrBlank() }.map {
            OnlineMeta(
                title = it.trackName.orEmpty(),
                artist = it.artistName.orEmpty(),
                album = it.collectionName.orEmpty(),
                albumArtist = it.collectionArtistName ?: it.artistName.orEmpty(),
                year = it.releaseDate?.take(4).orEmpty(),
                trackNo = it.trackNumber?.toString().orEmpty(),
                genre = it.primaryGenreName.orEmpty(),
                durationSec = (it.trackTimeMillis ?: 0) / 1000.0,
                coverUrl = it.artworkUrl100?.replace("100x100bb", "600x600bb").orEmpty(),
            )
        }
}

object LrcLib {
    private const val BASE = "https://lrclib.net/api"

    /** Pencocokan tepat (artis, judul, durasi ±2 dtk). Null bila tidak ada. */
    fun get(artist: String, title: String, album: String, durationSec: Double): LyricsResult? {
        var url = "$BASE/get?artist_name=${Http.enc(artist)}&track_name=${Http.enc(title)}"
        if (album.isNotBlank()) url += "&album_name=${Http.enc(album)}"
        if (durationSec > 0) url += "&duration=${durationSec.toInt()}"
        val (code, body) = Http.getText(url)
        if (code == 404) return null
        if (code != 200) throw IOException("LRCLIB HTTP $code")
        return json.decodeFromString<LyricsResult>(body)
    }

    fun search(artist: String, title: String): List<LyricsResult> {
        val url = if (artist.isBlank()) "$BASE/search?q=${Http.enc(title)}"
        else "$BASE/search?track_name=${Http.enc(title)}&artist_name=${Http.enc(artist)}"
        val (code, body) = Http.getText(url)
        if (code != 200) throw IOException("LRCLIB HTTP $code")
        return parseList(body)
    }

    fun parseList(body: String): List<LyricsResult> = json.decodeFromString(body)

    /** Cari lirik terbaik untuk lagu: coba get tepat, lalu search + cocokkan durasi. */
    fun find(artist: String, title: String, album: String, durationSec: Double): LyricsResult? {
        if (artist.isNotBlank()) {
            runCatching { get(artist, title, album, durationSec) }.getOrNull()?.let { if (it.best.isNotBlank()) return it }
            if (album.isNotBlank()) runCatching { get(artist, title, "", durationSec) }.getOrNull()?.let { if (it.best.isNotBlank()) return it }
        }
        val list = search(artist, title).filter { it.best.isNotBlank() && !it.instrumental }
        return list
            .filter { durationSec <= 0 || it.duration == null || abs(it.duration - durationSec) <= 3 }
            .filter { Match.similarity(it.trackName.orEmpty(), title) >= 0.6 }
            .maxByOrNull { (if (!it.syncedLyrics.isNullOrBlank()) 1 else 0) + Match.similarity(it.artistName.orEmpty(), artist) }
    }
}

object Match {
    /** Kemiripan 0..1 berdasarkan token kata (Dice). */
    fun similarity(a: String, b: String): Double {
        val ta = Duplicates.norm(stripExtras(a)).split(' ').filter { it.isNotBlank() }.toSet()
        val tb = Duplicates.norm(stripExtras(b)).split(' ').filter { it.isNotBlank() }.toSet()
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        return 2.0 * ta.intersect(tb).size / (ta.size + tb.size)
    }

    private val EXTRAS = Regex("""\s*[(\[](?:feat|ft|with|remaster|remastered|\d{4} remaster|radio edit|explicit)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private fun stripExtras(s: String) = EXTRAS.replace(s, "")

    /** Pilih hasil online yang cukup yakin cocok dengan lagu lokal, atau null. */
    fun bestMeta(local: Track, artistHint: String, titleHint: String, candidates: List<OnlineMeta>): OnlineMeta? =
        candidates.map { c ->
            val st = similarity(c.title, titleHint)
            val sa = if (artistHint.isBlank()) 0.7 else similarity(c.artist, artistHint)
            val durOk = local.durationSec <= 0 || c.durationSec <= 0 || abs(local.durationSec - c.durationSec) <= 4
            Triple(c, st * 0.6 + sa * 0.4, st >= 0.8 && sa >= 0.6 && durOk)
        }.filter { it.third }.maxByOrNull { it.second }?.first
}
