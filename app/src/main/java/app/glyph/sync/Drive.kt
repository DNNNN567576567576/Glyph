package app.glyph.sync

import android.app.PendingIntent
import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.coroutines.resume

class HttpError(val code: Int, body: String = "") : IOException("HTTP $code $body")

/** Read-only Drive access over plain HTTP. Nothing here writes to Drive. */
object Drive {
    private const val FILES = "https://www.googleapis.com/drive/v3/files"
    const val FOLDER = "Glyph Storage"

    sealed interface Auth {
        data class Token(val value: String) : Auth
        data class Consent(val intent: PendingIntent) : Auth
        data class Failed(val error: Throwable) : Auth
    }

    /** Silent when Google already has consent; otherwise Consent, which the UI launches only when the owner taps. */
    suspend fun authorize(ctx: Context): Auth = suspendCancellableCoroutine { c ->
        val req = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive.readonly"))).build()
        Identity.getAuthorizationClient(ctx).authorize(req)
            .addOnSuccessListener { r ->
                c.resume(when {
                    r.hasResolution() -> Auth.Consent(r.pendingIntent!!)
                    r.accessToken != null -> Auth.Token(r.accessToken!!)
                    else -> Auth.Failed(IOException("no access token"))
                })
            }
            .addOnFailureListener { c.resume(Auth.Failed(it)) }
    }

    private fun open(url: String, token: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        setRequestProperty("Authorization", "Bearer $token"); connectTimeout = 15_000; readTimeout = 30_000
    }

    private fun getJson(url: String, token: String): JSONObject {
        val c = open(url, token)
        try {
            if (c.responseCode !in 200..299) throw HttpError(c.responseCode, c.errorStream?.bufferedReader()?.readText().orEmpty())
            return JSONObject(c.inputStream.bufferedReader().readText())
        } finally { c.disconnect() }
    }

    private fun q(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Top-level PDF/EPUB candidates of "Glyph Storage" in My Drive (all files; the planner filters). Null = folder not found. */
    fun listFolder(token: String): List<DriveFile>? {
        val folders = getJson("$FILES?q=${q("name='$FOLDER' and 'root' in parents and mimeType='application/vnd.google-apps.folder' and trashed=false")}&fields=files(id)", token).getJSONArray("files")
        if (folders.length() == 0) return null
        val parent = folders.getJSONObject(0).getString("id")
        val out = mutableListOf<DriveFile>()
        var page: String? = null
        do {
            val url = "$FILES?q=${q("'$parent' in parents and trashed=false")}&pageSize=1000&fields=${q("nextPageToken,files(id,name,mimeType,size,md5Checksum,modifiedTime)")}" + (page?.let { "&pageToken=${q(it)}" } ?: "")
            val j = getJson(url, token)
            val fs = j.getJSONArray("files")
            for (i in 0 until fs.length()) fs.getJSONObject(i).let {
                out += DriveFile(it.getString("id"), it.optString("name"), it.optString("mimeType"), it.optString("size").toLongOrNull() ?: 0, it.optString("md5Checksum").ifEmpty { null })
            }
            page = j.optString("nextPageToken").ifEmpty { null }
        } while (page != null)
        return out
    }

    fun meta(id: String, token: String): DriveFile = getJson("$FILES/$id?fields=id,name,mimeType,size,md5Checksum", token).let {
        DriveFile(it.getString("id"), it.optString("name"), it.optString("mimeType"), it.optString("size").toLongOrNull() ?: 0, it.optString("md5Checksum").ifEmpty { null })
    }

    /**
     * Appends the file's bytes to [part], resuming from what is already there with a Range request.
     * [limit] stops early with an IOException once the part is that long (debug interruption test). [onBytes] gets the part's length.
     */
    fun fetch(id: String, total: Long, part: File, token: String, limit: Long = Long.MAX_VALUE, onBytes: (Long) -> Unit = {}) {
        var from = resumeOffset(part.length(), total)
        if (part.exists() && part.length() != from) part.delete()
        if (from == total) return onBytes(total) // already complete; the caller verifies
        val c = open("$FILES/$id?alt=media", token)
        try {
            rangeHeader(from)?.let { c.setRequestProperty("Range", it) }
            android.util.Log.i("Glyph", "fetch ${rangeHeader(from) ?: "full"} -> HTTP ${c.responseCode}, total=$total")
            val append = when (c.responseCode) { 206 -> true; 200 -> false; else -> throw HttpError(c.responseCode) } // 200 = server ignored Range: start over
            if (!append) from = 0
            FileOutputStream(part, append).use { o ->
                var n = from; val buf = ByteArray(1 shl 16)
                c.inputStream.use { i ->
                    while (true) {
                        val r = i.read(buf); if (r < 0) break
                        o.write(buf, 0, r); n += r; onBytes(n)
                        if (n >= limit) throw IOException("interrupted at $n")
                    }
                }
            }
            if (part.length() != total) throw IOException("short read ${part.length()}/$total") // part kept for the next Range resume
        } finally { c.disconnect() }
    }
}
