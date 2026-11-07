package app.glyph

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.glyph.data.Db
import app.glyph.sync.Drive
import app.glyph.sync.md5Of
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException

/** Debug-only (no id extra = just log the folder listing): downloads one Drive file to a temp file, interrupts it after `cut` bytes, resumes with Range, verifies MD5, deletes the temp file. Touches neither Drive content nor the library. */
class DebugDownload : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val id = i.getStringExtra("id")
        if (i.hasExtra("sync")) { // same code path as a library start, without the UI; then dump the rows
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                app.glyph.sync.Sync.start(c.applicationContext); kotlinx.coroutines.delay(15_000)
                Db.get(c).snapshot().forEach { Log.i("Glyph", "debug row: id=${it.id} ${it.title} md5=${it.md5} pos=${it.position} drive=${it.driveFileId} driveMd5=${it.driveMd5} gone=${it.driveGone} path=${it.localPath}") }
                pending.finish()
            }
            return
        }
        val cut = i.getStringExtra("cut")?.toLongOrNull() ?: 1_000_000L
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            val part = File(c.cacheDir, "debug_download.part").apply { delete() }
            try {
                val t = (Drive.authorize(c.applicationContext) as? Drive.Auth.Token)?.value ?: run { Log.w("Glyph", "debug download: no silent token"); return@launch }
                if (id == null) return@launch Drive.listFolder(t).orEmpty().forEach { Log.i("Glyph", "debug list: ${it.id} ${it.name} size=${it.size} md5=${it.md5}") }
                val meta = Drive.meta(id, t)
                Log.i("Glyph", "debug download: ${meta.name} size=${meta.size} md5=${meta.md5}")
                try { Drive.fetch(id, meta.size, part, t, limit = cut) } catch (e: IOException) { Log.i("Glyph", "debug download: interrupted, part=${part.length()} bytes (${e.message})") }
                val before = part.length()
                Drive.fetch(id, meta.size, part, t)
                Log.i("Glyph", "debug download: resumed from $before, now ${part.length()}/${meta.size} bytes, md5 match=${md5Of(part) == meta.md5}")
            } catch (e: Throwable) { Log.w("Glyph", "debug download failed", e)
            } finally { part.delete(); Log.i("Glyph", "debug download: temp deleted=${!part.exists()}"); pending.finish() }
        }
    }
}
