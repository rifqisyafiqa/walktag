package walktag.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import walktag.core.Cover
import java.io.ByteArrayOutputStream
import kotlin.math.max

object Images {
    /** Sisi terpanjang cover yang disimpan. 600 px tajam di layar Walkman dan ukurannya kecil. */
    const val MAX_SIDE = 600

    /**
     * Ubah gambar apa pun (PNG, WebP, JPEG progresif, ...) menjadi JPEG baseline ≤600 px.
     * Pemutar Walkman tidak selalu bisa menampilkan JPEG progresif atau PNG besar.
     */
    fun toWalkmanCover(bytes: ByteArray): Cover? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        val scale = MAX_SIDE.toFloat() / max(src.width, src.height)
        val bmp = if (scale < 1f) Bitmap.createScaledBitmap(src, (src.width * scale).toInt(), (src.height * scale).toInt(), true) else src
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
        val cover = Cover(out.toByteArray(), "image/jpeg", bmp.width, bmp.height)
        if (bmp !== src) bmp.recycle()
        src.recycle()
        return cover
    }

    fun decodeThumb(bytes: ByteArray, maxSide: Int = 400): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
