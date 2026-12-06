package walktag.app

import android.content.ComponentName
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
 * Access to song files.
 * - Read: plain paths (READ_EXTERNAL_STORAGE).
 * - Write/delete/move: directly first (internal storage); when refused (microSD on Android 9),
 *   through the folder permission (SAF) the user granted.
 */
class Storage(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("storage", Context.MODE_PRIVATE)
    private val cr get() = ctx.contentResolver

    var treeUri: Uri?
        get() = prefs.getString("tree", null)?.let(Uri::parse)
        set(v) { prefs.edit().putString("tree", v?.toString()).apply() }

    /** The folder the user picked, as a plain path. */
    val rootPath: String? get() = treeUri?.let { treeToPath(it) }

    fun takeGrant(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { cr.takePersistableUriPermission(uri, flags) }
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

    private fun noAccess(path: String) = IOException("No write access to $path. Pick the music folder again.")

    private fun openOut(path: String): java.io.OutputStream {
        val f = File(path)
        // 1) directly
        runCatching { if (f.exists() && f.canWrite() || (!f.exists() && f.parentFile?.canWrite() == true)) return FileOutputStream(f) }
        // 2) SAF
        val uri = docUri(path) ?: throw noAccess(path)
        if (f.exists()) {
            return cr.openOutputStream(uri, "wt") ?: throw IOException("Could not open $path")
        }
        val parent = docUri(f.parent!!) ?: throw noAccess(f.parent!!)
        val created = DocumentsContract.createDocument(cr, parent, "application/octet-stream", f.name)
            ?: throw IOException("Could not create ${f.name}")
        return cr.openOutputStream(created, "wt") ?: throw IOException("Could not open ${f.name}")
    }

    /**
     * Overwrite [path] with the contents of [src], in place, so the song keeps its identity in the
     * media library and in playlists. Interrupted writes are handled by the caller's journal.
     */
    fun replaceWith(path: String, src: File) {
        openOut(path).use { out -> src.inputStream().use { it.copyTo(out, 256 * 1024) } }
        if (File(path).length() != src.length()) throw IOException("Written size does not match for $path")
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
        val uri = docUri(path) ?: throw noAccess(path)
        if (!DocumentsContract.deleteDocument(cr, uri)) throw IOException("Could not delete $path")
        removeFromMediaStore(path)
    }

    /** Delete a folder and everything in it (directly, or through SAF on microSD). */
    fun deleteTree(path: String) {
        val dir = File(path)
        if (!dir.exists()) return
        val root = rootPath
        if (root == null || path == root || !path.startsWith("$root/")) throw IOException("Outside the music folder: $path")
        if (!(runCatching { dir.deleteRecursively() }.getOrDefault(false) && !dir.exists())) {
            val uri = docUri(path) ?: throw noAccess(path)
            if (!DocumentsContract.deleteDocument(cr, uri)) throw IOException("Could not delete $path")
        }
        removeTreeFromMediaStore(path)
    }

    /** Create [path] and any missing parent folders inside the music folder. */
    fun ensureDir(path: String) {
        val d = File(path)
        if (d.isDirectory) return
        if (runCatching { d.mkdirs() }.getOrDefault(false) && d.isDirectory) return
        val parent = d.parent ?: throw IOException("Bad folder $path")
        ensureDir(parent)
        val parentUri = docUri(parent) ?: throw noAccess(parent)
        DocumentsContract.createDocument(cr, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, d.name)
            ?: throw IOException("Could not create folder ${d.name}")
        if (!d.isDirectory) throw IOException("Could not create folder $path")
    }

    /**
     * Move (and if needed rename) a file or folder inside the music folder. Never overwrites:
     * fails when [to] already exists.
     */
    fun move(from: String, to: String) {
        val src = File(from); val dst = File(to)
        val root = rootPath ?: throw IOException("No music folder")
        if (!from.startsWith("$root/") || !to.startsWith("$root/")) throw IOException("Outside the music folder")
        if (!src.exists()) throw IOException("Missing: ${src.name}")
        if (dst.exists()) throw IOException("Already exists: ${to.removePrefix("$root/")}")
        ensureDir(dst.parent!!)
        if (runCatching { src.renameTo(dst) }.getOrDefault(false) && dst.exists() && !src.exists()) return

        val srcUri = docUri(from) ?: throw noAccess(from)
        if (src.parent == dst.parent) {
            DocumentsContract.renameDocument(cr, srcUri, dst.name) ?: throw IOException("Could not rename ${src.name}")
        } else {
            // Moving keeps the old name; it must not clash in the new folder before the rename.
            if (src.name != dst.name && File(dst.parent, src.name).exists()) throw IOException("Name clash in ${dst.parent}")
            val srcParent = docUri(src.parent!!) ?: throw noAccess(src.parent!!)
            val dstParent = docUri(dst.parent!!) ?: throw noAccess(dst.parent!!)
            val moved = DocumentsContract.moveDocument(cr, srcUri, srcParent, dstParent)
                ?: throw IOException("Could not move ${src.name}")
            if (src.name != dst.name) {
                DocumentsContract.renameDocument(cr, moved, dst.name) ?: throw IOException("Moved, but could not rename to ${dst.name}")
            }
        }
        if (!dst.exists()) throw IOException("Move did not complete: ${src.name}")
    }

    /**
     * Copy a file from outside the music folder (e.g. Download) to [dest] inside it.
     * Never overwrites; a partial copy is removed and reported.
     */
    fun copyIn(src: File, dest: String) {
        val d = File(dest)
        if (d.exists()) throw IOException("Already exists: ${d.name}")
        ensureDir(d.parent!!)
        try {
            openOut(dest).use { out -> src.inputStream().use { it.copyTo(out, 256 * 1024) } }
            if (d.length() != src.length()) throw IOException("Copy incomplete: ${d.name}")
        } catch (e: Throwable) {
            runCatching { delete(dest) }
            throw e
        }
    }

    /** Delete a file outside the music folder (internal storage, e.g. Download). */
    fun deleteLocal(path: String): Boolean {
        val ok = runCatching { File(path).delete() }.getOrDefault(false)
        if (ok) removeFromMediaStore(path)
        return ok
    }

    /** Free space on the music folder's card. */
    fun freeBytes(): Long = rootPath?.let { runCatching { android.os.StatFs(it).availableBytes }.getOrNull() } ?: Long.MAX_VALUE

    private fun removeFromMediaStore(path: String) {
        runCatching {
            cr.delete(MediaStore.Files.getContentUri("external"), MediaStore.MediaColumns.DATA + "=?", arrayOf(path))
        }
    }

    fun removeTreeFromMediaStore(path: String) {
        runCatching {
            val uri = MediaStore.Files.getContentUri("external")
            cr.delete(uri, MediaStore.MediaColumns.DATA + " LIKE ?", arrayOf("$path/%"))
            cr.delete(uri, MediaStore.MediaColumns.DATA + "=?", arrayOf(path))
        }
    }

    /** Forget moved/removed paths in Android's media library. */
    fun forgetInMediaStore(paths: List<String>) = paths.forEach { removeFromMediaStore(it) }

    /** Ask Android's media scanner to read these files now (Sony Music player and most players use it). */
    fun mediaScan(paths: List<String>) {
        val existing = paths.filter { File(it).exists() }.toTypedArray()
        if (existing.isNotEmpty()) MediaScannerConnection.scanFile(ctx, existing, null, null)
    }

    /**
     * Ask Poweramp to rescan its library (it only re-reads files that changed).
     * [full] also makes Poweramp read changed album art again (a normal rescan keeps the old art cached).
     */
    fun powerampRescan(full: Boolean = false): Boolean = runCatching {
        val i = Intent("com.maxmpz.audioplayer.ACTION_SCAN_DIRS")
            .setComponent(ComponentName(POWERAMP, "com.maxmpz.audioplayer.player.PowerampAPIReceiver"))
            .putExtra("fullRescan", full)
            .putExtra("cause", "WalkTag changed tags")
        ctx.sendBroadcast(i)
        true
    }.getOrDefault(false)

    fun isInstalled(pkg: String): Boolean =
        runCatching { ctx.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)

    companion object {
        const val POWERAMP = "com.maxmpz.audioplayer"
        const val SONY_PLAYER = "com.sony.walkman.highresmediaplayer"
    }
}
