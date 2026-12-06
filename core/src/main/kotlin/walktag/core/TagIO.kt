package walktag.core

import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.audio.wav.WavOptions
import org.jaudiotagger.audio.wav.WavSaveOptions
import org.jaudiotagger.audio.flac.metadatablock.MetadataBlockDataPicture
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.Tag
import org.jaudiotagger.tag.TagOptionSingleton
import org.jaudiotagger.tag.flac.FlacTag
import org.jaudiotagger.tag.wav.WavTag
import org.jaudiotagger.tag.images.ArtworkFactory
import org.jaudiotagger.tag.reference.ID3V2Version
import org.jaudiotagger.tag.reference.PictureTypes
import org.jaudiotagger.tag.vorbiscomment.VorbisCommentFieldKey
import org.jaudiotagger.tag.vorbiscomment.VorbisCommentTag
import org.jaudiotagger.tag.vorbiscomment.util.Base64Coder
import java.io.File
import java.util.logging.Level
import java.util.logging.Logger

/** Gambar cover yang sudah di-encode (sebaiknya JPEG baseline, cocok untuk Walkman). */
class Cover(val bytes: ByteArray, val mime: String, val width: Int, val height: Int)

sealed interface CoverChange {
    data object Keep : CoverChange
    data object Remove : CoverChange
    class Set(val cover: Cover) : CoverChange
}

/**
 * Perubahan tag. Nilai null = biarkan; string kosong = hapus field.
 * [lyrics] null = biarkan lirik tersemat; kosong = hapus.
 */
data class TagEdit(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val year: String? = null,
    val trackNo: String? = null,
    val genre: String? = null,
    val lyrics: String? = null,
    val cover: CoverChange = CoverChange.Keep,
)

object TagIO {
    @Volatile private var configured = false

    /** Panggil sekali. [android] = true di HP (pustaka tidak boleh memakai javax.imageio). */
    fun configure(android: Boolean) {
        Logger.getLogger("org.jaudiotagger").level = Level.OFF
        TagOptionSingleton.getInstance().apply {
            isAndroid = android
            // ID3v2.3 paling luas dukungannya (Walkman, mobil, Windows).
            iD3V2Version = ID3V2Version.ID3_V23
            isId3v2PaddingWillShorten = false
            // WAV: pakai chunk ID3 (mendukung cover & lirik), tetap tulis INFO untuk pemutar lama.
            wavOptions = WavOptions.READ_ID3_UNLESS_ONLY_INFO_AND_SYNC
            wavSaveOptions = WavSaveOptions.SAVE_BOTH_AND_SYNC
        }
        configured = true
    }

    private fun ensure() { if (!configured) configure(android = false) }

    fun read(f: File): Track {
        ensure()
        val base = Track(
            path = f.absolutePath,
            size = f.length(),
            lastModified = f.lastModified(),
            hasLrc = Lrc.sidecarFor(f).exists(),
            lossless = f.extension.lowercase() in AudioExt.LOSSLESS,
            format = f.extension.uppercase(),
        )
        return try {
            val af = AudioFileIO.read(f)
            val h = af.audioHeader
            val t: Tag? = af.tag
            base.copy(
                title = t.field(FieldKey.TITLE),
                artist = t.field(FieldKey.ARTIST),
                album = t.field(FieldKey.ALBUM),
                albumArtist = t.field(FieldKey.ALBUM_ARTIST),
                year = t.field(FieldKey.YEAR),
                trackNo = t.field(FieldKey.TRACK),
                genre = t.field(FieldKey.GENRE),
                hasCover = t != null && runCatching { t.artworkList.isNotEmpty() }.getOrDefault(false),
                hasEmbeddedLyrics = t.field(FieldKey.LYRICS).isNotBlank(),
                durationSec = runCatching { h.preciseTrackLength }.getOrDefault(0.0),
                bitrateKbps = runCatching { h.bitRateAsNumber }.getOrDefault(0L),
                sampleRate = runCatching { h.sampleRateAsNumber }.getOrDefault(0),
                bitDepth = runCatching { h.bitsPerSample }.getOrDefault(0),
                lossless = base.lossless || runCatching { h.isLossless }.getOrDefault(false) ||
                    runCatching { h.encodingType + " " + h.format }.getOrDefault("").contains("alac", ignoreCase = true),
                format = runCatching { h.format }.getOrNull()?.takeIf { it.isNotBlank() } ?: base.format,
            ).let { t ->
                // jaudiotagger can't work out the length of some AIFF/AIFC files; read it from the header.
                if (t.durationSec < 1.0 && Playability.isAiff(t)) {
                    Aiff.read(f)?.let { a -> t.copy(durationSec = a.durationSec, sampleRate = if (t.sampleRate > 0) t.sampleRate else a.rate.toInt(), bitDepth = if (t.bitDepth > 0) t.bitDepth else a.bits) } ?: t
                } else t
            }.let { it.copy(playIssue = Playability.check(f, it), probe = Playability.VERSION, coverIssue = coverIssueOf(t, it.ext), coverProbe = CoverCheck.VERSION) }
        } catch (e: Throwable) {
            base.copy(readError = e.message ?: e.javaClass.simpleName)
        }
    }

    fun readCover(f: File): ByteArray? {
        ensure()
        return runCatching { AudioFileIO.read(f).tag?.firstArtwork?.binaryData }.getOrNull()
    }

    /** The front cover when the song has one marked as such, otherwise its first picture. */
    fun readFrontCover(f: File): ByteArray? {
        ensure()
        return runCatching {
            val arts = AudioFileIO.read(f).tag?.artworkList.orEmpty().filter { it.binaryData?.isNotEmpty() == true }
            (arts.firstOrNull { it.pictureType == CoverCheck.FRONT } ?: arts.firstOrNull())?.binaryData
        }.getOrNull()
    }

    /** Only the cover check of [read], for songs read before it existed. */
    fun coverIssue(f: File): String? {
        ensure()
        return runCatching { coverIssueOf(AudioFileIO.read(f).tag, f.extension.lowercase()) }.getOrNull()
    }

    /** MP4 and WMA tags store no picture type, so only the image itself is checked there. */
    private fun coverIssueOf(t: Tag?, ext: String): String? {
        if (t == null) return null
        val pics = runCatching { t.artworkList }.getOrNull().orEmpty()
            .map { CoverCheck.Pic(it.pictureType, it.mimeType.orEmpty(), it.binaryData ?: ByteArray(0)) }
        return CoverCheck.issue(pics, typed = ext !in UNTYPED_ART)
    }

    private val UNTYPED_ART = setOf("m4a", "mp4", "aac", "wma")

    fun readEmbeddedLyrics(f: File): String {
        ensure()
        return runCatching { AudioFileIO.read(f).tag.field(FieldKey.LYRICS) }.getOrDefault("")
    }

    /** Tulis perubahan ke [f] (sebaiknya salinan sementara). Melempar exception bila gagal. */
    fun write(f: File, e: TagEdit) {
        ensure()
        val af = AudioFileIO.read(f)
        val tag = af.tagOrCreateAndSetDefault
        if (tag is WavTag && !tag.isExistingId3Tag) {
            // WAV tanpa chunk ID3: buat dulu supaya cover & lirik bisa disimpan.
            tag.setID3Tag(WavTag.createDefaultID3Tag())
            tag.setExistingId3Tag(true)
            tag.syncToId3FromInfoIfEmpty()
        }
        fun put(k: FieldKey, v: String?) {
            if (v == null) return
            val s = v.trim()
            if (s.isEmpty()) runCatching { tag.deleteField(k) }
            else runCatching { tag.setField(k, s) }.onFailure {
                // Nilai tidak valid (nomor trek bukan angka) atau field tidak didukung
                // format ini (mis. lirik di WAV): lewati. Judul/artis/album wajib berhasil.
                if (k == FieldKey.TITLE || k == FieldKey.ARTIST || k == FieldKey.ALBUM) throw it
            }
        }
        put(FieldKey.TITLE, e.title)
        put(FieldKey.ARTIST, e.artist)
        put(FieldKey.ALBUM, e.album)
        put(FieldKey.ALBUM_ARTIST, e.albumArtist)
        put(FieldKey.YEAR, e.year)
        put(FieldKey.TRACK, e.trackNo?.substringBefore('/'))
        put(FieldKey.GENRE, e.genre)
        put(FieldKey.LYRICS, e.lyrics)

        when (val c = e.cover) {
            CoverChange.Keep -> Unit
            CoverChange.Remove -> runCatching { tag.deleteArtworkField() }
            is CoverChange.Set -> setCover(tag, c.cover)
        }
        af.commit()
    }

    private fun setCover(tag: Tag, c: Cover) {
        runCatching { tag.deleteArtworkField() }
        when (tag) {
            // FLAC & OGG: bangun blok PICTURE sendiri agar tidak butuh javax.imageio.
            is FlacTag -> tag.setField(
                tag.createArtworkField(c.bytes, PictureTypes.DEFAULT_ID, c.mime, "", c.width, c.height, 24, 0)
            )
            is VorbisCommentTag -> {
                val pic = MetadataBlockDataPicture(c.bytes, PictureTypes.DEFAULT_ID, c.mime, "", c.width, c.height, 24, 0)
                tag.setField(
                    tag.createField(VorbisCommentFieldKey.METADATA_BLOCK_PICTURE, String(Base64Coder.encode(pic.rawContent)))
                )
            }
            else -> {
                val art = ArtworkFactory.getNew().apply {
                    binaryData = c.bytes
                    mimeType = c.mime
                    pictureType = PictureTypes.DEFAULT_ID
                    description = ""
                    width = c.width
                    height = c.height
                }
                tag.setField(art)
            }
        }
    }

    private fun Tag?.field(k: FieldKey): String =
        if (this == null) "" else runCatching { getFirst(k)?.trim().orEmpty() }.getOrDefault("")
}
