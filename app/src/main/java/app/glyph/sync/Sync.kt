package app.glyph.sync

import android.app.PendingIntent
import android.content.Context
import android.net.ConnectivityManager
import android.os.StatFs
import android.util.Log
import app.glyph.data.Book
import app.glyph.data.Db
import app.glyph.library.coverFile
import app.glyph.library.describeFile
import app.glyph.library.nameFromFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "Glyph"

fun md5Of(f: File): String {
    val md = MessageDigest.getInstance("MD5"); val buf = ByteArray(1 shl 16)
    f.inputStream().use { i -> while (true) { val n = i.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
    return md.digest().joinToString("") { "%02x".format(it) }
}

/**
 * Drive -> library sync and downloads.
 * shortcut: downloads run while the app process is alive, no background work (no WorkManager); a killed download
 * resumes from its .part file on the next library start. Runs in an app-level scope so leaving the library does not cancel it.
 */
object Sync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    private val requested = LinkedHashSet<Long>() // tapped tiles, downloaded first (after the one in flight: shortcut, no pre-emption)
    private var token: String? = null

    val message = MutableStateFlow<String?>(null)
    val consent = MutableStateFlow<PendingIntent?>(null)
    val progress = MutableStateFlow<Map<Long, Float>>(emptyMap())
    val downloaded = MutableSharedFlow<Long>(extraBufferCapacity = 8)

    private object NeedConsent : Exception()

    fun start(ctx: Context) = launchRun(ctx.applicationContext, true)

    /** A tapped, not-yet-downloaded tile: download now, even on a metered network. */
    fun request(ctx: Context, id: Long) { synchronized(requested) { requested += id }; launchRun(ctx.applicationContext, false) }

    private fun launchRun(ctx: Context, sync: Boolean) {
        if (!running.compareAndSet(false, true)) return
        scope.launch {
            try {
                if (sync) { message.value = null; sync(ctx) }
                pump(ctx)
            } catch (e: NeedConsent) { Log.i(TAG, "sync: Drive needs consent")
            } catch (e: Throwable) { Log.w(TAG, "sync failed (offline?): $e")
            } finally { running.set(false) }
            if (synchronized(requested) { requested.isNotEmpty() }) launchRun(ctx, false)
        }
    }

    private suspend fun auth(ctx: Context): String = when (val a = Drive.authorize(ctx)) {
        is Drive.Auth.Token -> a.value.also { token = it; consent.value = null }
        is Drive.Auth.Consent -> { consent.value = a.intent; throw NeedConsent }
        is Drive.Auth.Failed -> throw a.error // offline etc.: library works, next start retries
    }

    /** Runs [block] with a token; one 401 triggers one re-authorize. */
    private suspend fun <T> call(ctx: Context, block: (String) -> T): T {
        try { return block(token ?: auth(ctx)) } catch (e: HttpError) {
            if (e.code != 401) throw e
            token = null
            return block(auth(ctx))
        }
    }

    private suspend fun sync(ctx: Context) {
        val dao = Db.get(ctx)
        val files = call(ctx) { Drive.listFolder(it) }
        if (files == null) { message.value = "Create a folder named \"${Drive.FOLDER}\" in My Drive."; return }
        val actions = planSync(dao.snapshot(), files)
        Log.i(TAG, "sync: ${files.size} files on Drive, ${actions.size} actions")
        for (a in actions) {
            Log.i(TAG, "sync action: $a")
            when (a) {
                is SyncAction.Link -> dao.link(a.bookId, a.file.id, a.file.name, a.file.md5!!.lowercase(), a.file.size)
                is SyncAction.Add -> {
                    val n = nameFromFile(a.file.name); val m = a.file.md5!!.lowercase()
                    dao.insert(Book(title = n.title, author = n.author, format = driveFormat(a.file)!!, localPath = "", md5 = m,
                        driveFileId = a.file.id, driveMd5 = m, driveSize = a.file.size, driveName = a.file.name))
                }
                is SyncAction.Rename -> dao.byId(a.bookId)?.let { b ->
                    if (titleFollowsName(b)) nameFromFile(a.name).let { dao.setTitle(b.id, it.title, it.author) }
                    dao.setDriveName(b.id, a.name)
                }
                is SyncAction.Replace -> dao.byId(a.bookId)?.let { b ->
                    val m = a.file.md5!!.lowercase()
                    if (b.localPath.isEmpty()) { // never downloaded: just retarget the tile
                        if (titleFollowsName(b)) nameFromFile(a.file.name).let { dao.setTitle(b.id, it.title, it.author) }
                        dao.setMd5(b.id, m)
                    }
                    dao.setNewer(b.id, m, a.file.size, a.file.name) // downloaded: the pending download replaces the file
                }
                is SyncAction.MarkGone -> dao.setGone(a.bookId, a.gone)
            }
        }
    }

    private fun metered(ctx: Context) = (ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered

    private suspend fun pump(ctx: Context) {
        val dao = Db.get(ctx); val tried = HashSet<Long>()
        while (true) {
            val pending = dao.pending()
            val tapped = synchronized(requested) {
                requested.retainAll(pending.mapTo(HashSet()) { it.id })
                requested.firstOrNull()?.also { requested -= it }
            }
            val next = pending.firstOrNull { it.id == tapped }
                ?: pending.firstOrNull { it.id !in tried }?.takeIf { !metered(ctx) } ?: break
            tried += next.id
            progress.value += (next.id to 0f)
            val ok = try { download(ctx, next) } catch (e: NeedConsent) { progress.value -= next.id; throw e } catch (e: Throwable) { Log.w(TAG, "download ${next.driveName} failed: $e"); null }
            progress.value -= next.id
            when (ok) {
                true -> downloaded.tryEmit(next.id)
                false -> { message.value = "Not enough storage to download books."; break }
                null -> message.value = "A download failed. It will retry next start."
            }
        }
    }

    /** true = done, false = out of storage (stop the queue), null = failed (retry next sync). */
    private suspend fun download(ctx: Context, b: Book): Boolean? {
        val dir = File(ctx.filesDir, "books").apply { mkdirs() }
        val part = File(dir, "${b.driveFileId}.part")
        val need = b.driveSize - part.length().coerceAtMost(b.driveSize)
        if (StatFs(dir.path).availableBytes < need + (64 shl 20)) return false
        var last = -1
        call(ctx) { t ->
            Drive.fetch(b.driveFileId!!, b.driveSize, part, t) { n ->
                val pct = (n * 100 / b.driveSize).toInt()
                if (pct != last) { last = pct; progress.value += (b.id to n.toFloat() / b.driveSize) }
            }
        }
        val md5 = md5Of(part)
        if (md5 != b.driveMd5) { part.delete(); Log.w(TAG, "download ${b.driveName}: md5 mismatch $md5 != ${b.driveMd5}"); return null }
        val target = File(dir, "$md5.${b.format}")
        Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        val named = describeFile(ctx, target, md5, b.driveName ?: target.name)
        Db.get(ctx).downloaded(b.id, md5, target.path, named.title, named.author)
        // the old version goes only now: new file verified, row updated
        if (b.localPath.isNotEmpty() && b.md5 != md5) {
            File(b.localPath).delete(); coverFile(ctx, b.md5).delete(); File(ctx.filesDir, "scans/${b.md5}.json").delete()
        }
        Log.i(TAG, "download ok: ${b.driveName} ${b.driveSize} bytes md5=$md5 (${if (b.localPath.isEmpty()) "new" else "replaced"})")
        return true
    }
}
