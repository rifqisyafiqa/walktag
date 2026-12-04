package walktag.app

import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Akses file lagu.
 * - Baca: lewat path biasa (izin READ_EXTERNAL_STORAGE).
 * - Tulis/hapus: coba langsung (memori internal); bila ditolak (kartu microSD di Android 9),
 *   pakai izin folder SAF yang dipilih pengguna.
 */
class Storage(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("storage", Context.MODE_PRIVATE)

    var treeUri: Uri?
        get() = prefs.getString("tree", null)?.let(Uri::parse)
        set(v) { prefs.edit().putString("tree", v?.toString()).apply() }

    /** Folder hasil pilihan pengguna, sebagai path biasa. */
    val rootPath: String? get() = treeUri?.let { treeToPath(it) }

    fun takeGrant(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { ctx.contentResolver.takePersistableUriPermission(uri, flags) }
        treeUri = uri
    }

    /** "primary:Music" → /storage/emulated/0/Music ; "1A2B-3C4D:Music" → /storage/1A2B-3C4D/Music */
    fun treeToPath(uri: Uri): String? {
        val id = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return null
        val vol = id.substringBefore(':')
        val rel = id.substringAfter(':', "")
        val base = if (vol.equals("primary", true)) "/storage/emulated/0" else "/storage/$vol"
        return if (rel.isEmpty()) base else "$base/$rel"
    }

    private fun docUri(path: String): Uri? {
        val tree = treeUri ?: return null
        val root = rootPath ?: return null
        if (!path.startsWith("$root/") && path != root) return null
        val treeId = DocumentsContract.getTreeDocumentId(tree)
        val rel = path.removePrefix(root).trimStart('/')
        val docId = if (rel.isEmpty()) treeId else if (treeId.endsWith(":")) treeId + rel else "$treeId/$rel"
        return DocumentsContract.buildDocumentUriUsingTree(tree, docId)
    }

    private fun openOut(path: String): java.io.OutputStream {
        val f = File(path)
        // 1) langsung
        runCatching { if (f.exists() && f.canWrite() || (!f.exists() && f.parentFile?.canWrite() == true)) return FileOutputStream(f) }
        // 2) SAF
        val uri = docUri(path) ?: throw IOException("Tidak ada izin tulis untuk $path. Pilih ulang folder musik.")
        if (f.exists()) {
            return ctx.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Gagal membuka $path")
        }
        val parent = docUri(f.parent!!) ?: throw IOException("Tidak ada izin tulis untuk folder ${f.parent}")
        val created = DocumentsContract.createDocument(ctx.contentResolver, parent, "application/octet-stream", f.name)
            ?: throw IOException("Gagal membuat ${f.name}")
        return ctx.contentResolver.openOutputStream(created, "wt") ?: throw IOException("Gagal membuka ${f.name}")
    }

    /** Timpa isi [path] dengan isi [src]. */
    fun replaceWith(path: String, src: File) {
        openOut(path).use { out -> src.inputStream().use { it.copyTo(out, 256 * 1024) } }
    }

    fun writeText(path: String, text: String) {
        openOut(path).use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }

    fun delete(path: String) {
        val f = File(path)
        if (!f.exists()) return
        if (runCatching { f.delete() }.getOrDefault(false) && !f.exists()) {
            removeFromMediaStore(path); return
        }
        val uri = docUri(path) ?: throw IOException("Tidak ada izin hapus untuk $path. Pilih ulang folder musik.")
        if (!DocumentsContract.deleteDocument(ctx.contentResolver, uri)) throw IOException("Gagal menghapus $path")
        removeFromMediaStore(path)
    }

    private fun removeFromMediaStore(path: String) {
        runCatching {
            ctx.contentResolver.delete(
                MediaStore.Files.getContentUri("external"),
                MediaStore.MediaColumns.DATA + "=?", arrayOf(path)
            )
        }
    }

    /** Beritahu pemindai media agar pemutar musik (Walkman) membaca tag/cover terbaru. */
    fun mediaScan(paths: List<String>) {
        val existing = paths.filter { File(it).exists() }.toTypedArray()
        if (existing.isNotEmpty()) MediaScannerConnection.scanFile(ctx, existing, null, null)
    }
}
