package app.glyph.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Log
import app.glyph.data.Book
import app.glyph.data.Db
import app.glyph.reader.epub.openEpub
import app.glyph.reader.pdf.Scans
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.readium.r2.shared.publication.services.cover
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

private const val COVER_W = 360

fun coverFile(ctx: Context, md5: String) = File(ctx.filesDir, "covers/$md5.jpg")

/**
 * Copies a document into app-private storage, keyed by its MD5 (same value Drive reports as md5Checksum).
 * Importing the same bytes again returns the existing book. Returns null for anything that is not .pdf/.epub.
 */
suspend fun importBook(ctx: Context, displayName: String, open: () -> InputStream?): Book? = withContext(Dispatchers.IO) {
    val ext = displayName.substringAfterLast('.', "").lowercase()
    if (ext != "pdf" && ext != "epub") return@withContext null
    val dao = Db.get(ctx)
    val dir = File(ctx.filesDir, "books").apply { mkdirs() }
    val tmp = File(dir, "import.tmp")
    val md = MessageDigest.getInstance("MD5")
    (open() ?: return@withContext null).use { i -> tmp.outputStream().use { o -> val buf = ByteArray(1 shl 16); while (true) { val n = i.read(buf); if (n < 0) break; md.update(buf, 0, n); o.write(buf, 0, n) } } }
    val md5 = md.digest().joinToString("") { "%02x".format(it) }
    // a tile created by Drive sync (no file yet) is filled in rather than duplicated
    val tile = dao.byMd5(md5)?.also { if (it.localPath.isNotEmpty()) { tmp.delete(); return@withContext it } }
    val file = File(dir, "$md5.$ext")
    if (!tmp.renameTo(file)) { tmp.delete(); return@withContext null }

    val named = describeFile(ctx, file, md5, displayName)
    if (tile != null) { dao.downloaded(tile.id, md5, file.path, named.title, named.author); return@withContext dao.byId(tile.id) }
    val book = Book(title = named.title, author = named.author, format = ext, localPath = file.path, md5 = md5)
    book.copy(id = dao.insert(book))
}

/** Steps for every new book file, imported or downloaded: EPUB metadata title/author, cover, PDF scan start. Returns the title to show. */
suspend fun describeFile(ctx: Context, file: File, md5: String, displayName: String): Named {
    val ext = file.extension
    var named = nameFromFile(displayName)
    var cover: Bitmap? = null
    if (ext == "epub") {
        runCatching {
            openEpub(ctx, file)?.let { pub ->
                // an EPUB with no title falls back to the file name
                named = Named(pub.metadata.title?.takeIf { it.isNotBlank() } ?: named.title, pub.metadata.authors.firstOrNull()?.name?.takeIf { it.isNotBlank() })
                cover = pub.cover(); pub.close()
            }
        }.onFailure { Log.w("Glyph", "epub metadata failed", it) }
    } else {
        cover = runCatching { pdfCover(file) }.getOrNull()
        Scans.get(ctx, md5, file.path) // right after import, off the main thread
    }
    cover?.let { c ->
        val s = COVER_W.toFloat() / c.width
        val small = if (s < 1f) Bitmap.createScaledBitmap(c, COVER_W, (c.height * s).toInt().coerceAtLeast(1), true) else c
        coverFile(ctx, md5).apply { parentFile!!.mkdirs() }.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }
    }
    return named
}

private fun pdfCover(f: File): Bitmap = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
    PdfRenderer(fd).use { r -> r.openPage(0).use { p ->
        Bitmap.createBitmap(COVER_W, COVER_W * p.height / p.width, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE); p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
    } }
}
