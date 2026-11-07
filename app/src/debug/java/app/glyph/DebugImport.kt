package app.glyph

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.glyph.data.Db
import app.glyph.library.importBook
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/** Debug-only automated import (the release build has no such path). Optional posfile seeds the saved position. */
class DebugImport : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val f = File(i.getStringExtra("path") ?: return)
        val seed = i.getStringExtra("posfile")?.let { File(it).readText().trim() }
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            val b = importBook(c.applicationContext, f.name) { f.inputStream() }
            Log.i("Glyph", "debug import ${f.name} -> id=${b?.id} title=${b?.title} author=${b?.author}")
            if (b != null && seed != null) Db.get(c).setPosition(b.id, seed, System.currentTimeMillis())
            pending.finish()
        }
    }
}
