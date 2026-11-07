package app.glyph.reader.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Log
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Per-page dark/picture decision plus margin crops, as fractions [x0, y0, x1, y1] of the page. */
class Scan(val picture: BooleanArray, val picBox: Map<Int, FloatArray>, val textBox: Array<FloatArray>) {
    /** Text pages share one book-wide crop (index parity allows mirrored margins); picture pages get their own. null = whole page. */
    fun crop(i: Int): FloatArray? = if (picture.getOrElse(i) { false }) picBox[i] else textBox[i % 2]

    fun toJson(): String = JSONObject().put("v", VERSION).put("n", picture.size)
        .put("pic", JSONArray(picture.indices.filter { picture[it] }))
        .put("pbox", JSONObject().also { o -> picBox.forEach { (k, v) -> o.put(k.toString(), arr(v)) } })
        .put("text", JSONArray(textBox.map { arr(it) })).toString()

    companion object {
        const val VERSION = 5 // bump when thresholds change: invalidates cached files
        private fun arr(a: FloatArray) = JSONArray(a.map { it.toDouble() })
        private fun fl(j: JSONArray) = FloatArray(4) { j.getDouble(it).toFloat() }
        fun fromJson(s: String, n: Int): Scan? = runCatching {
            val j = JSONObject(s)
            if (j.getInt("v") != VERSION || j.getInt("n") != n) return null
            val pic = BooleanArray(n); val p = j.getJSONArray("pic"); for (k in 0 until p.length()) pic[p.getInt(k)] = true
            val pb = j.getJSONObject("pbox"); val t = j.getJSONArray("text")
            Scan(pic, pb.keys().asSequence().associate { it.toInt() to fl(pb.getJSONArray(it)) }, Array(2) { fl(t.getJSONArray(it)) })
        }.getOrNull()
    }
}

/** Pure pixel maths (ARGB int arrays) so it can be unit tested without a device. */
object Pixels {
    const val GW = 10; const val GH = 14
    const val FILL_T = 0.90f   // a cell is "picture" if this fraction of its pixels is non-white...
    const val COL_T = 0.30f    // ...or this fraction is coloured
    const val MIN_CELLS = 14   // picture page = at least this many picture cells (of 140)
    const val PROFILE = 300    // row-profile resolution for header/footer detection

    private fun r(c: Int) = (c shr 16) and 255
    private fun g(c: Int) = (c shr 8) and 255
    private fun b(c: Int) = c and 255
    private fun luma(c: Int) = (r(c) * 299 + g(c) * 587 + b(c) * 114) / 1000
    private fun spread(c: Int) = maxOf(r(c), g(c), b(c)) - minOf(r(c), g(c), b(c))
    /** Any ink at all (anti-aliased text counts): used for margin boxes. */
    fun inked(c: Int) = luma(c) < 250 || spread(c) > 12

    /** Bounding box of inked pixels as fractions, or null for a blank page. */
    fun bbox(px: IntArray, w: Int, h: Int): FloatArray? {
        var x0 = w; var y0 = h; var x1 = -1; var y1 = -1
        for (y in 0 until h) for (x in 0 until w) if (inked(px[y * w + x])) { if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y }
        return if (x1 < 0) null else floatArrayOf(x0.toFloat() / w, y0.toFloat() / h, (x1 + 1f) / w, (y1 + 1f) / h)
    }

    /** True if enough grid cells are almost solid or coloured. */
    fun isPicture(px: IntArray, w: Int, h: Int): Boolean {
        val cw = w / GW; val ch = h / GH; if (cw == 0 || ch == 0) return false
        var cells = 0
        for (cy in 0 until GH) for (cx in 0 until GW) {
            var nw = 0; var col = 0
            for (y in cy * ch until (cy + 1) * ch) for (x in cx * cw until (cx + 1) * cw) { val c = px[y * w + x]; if (luma(c) < 235) nw++; if (spread(c) > 35) col++ }
            val tot = (cw * ch).toFloat()
            if (nw / tot > FILL_T || col / tot > COL_T) cells++
        }
        return cells >= MIN_CELLS
    }

    fun pad(u: FloatArray) = floatArrayOf((u[0] - 0.012f).coerceAtLeast(0f), (u[1] - 0.008f).coerceAtLeast(0f), (u[2] + 0.012f).coerceAtMost(1f), (u[3] + 0.008f).coerceAtMost(1f))

    fun union(boxes: List<FloatArray>): FloatArray? = boxes.reduceOrNull { a, b -> floatArrayOf(minOf(a[0], b[0]), minOf(a[1], b[1]), maxOf(a[2], b[2]), maxOf(a[3], b[3])) }

    /** Book-wide text crop for [even-index, odd-index] pages. Separate crops only if margins are clearly mirrored. */
    fun textBoxes(byIndex: Map<Int, FloatArray>): Array<FloatArray> {
        val all = union(byIndex.values.toList()) ?: return Array(2) { floatArrayOf(0f, 0f, 1f, 1f) }
        val ev = union(byIndex.filterKeys { it % 2 == 0 }.values.toList()); val od = union(byIndex.filterKeys { it % 2 == 1 }.values.toList())
        val mirrored = ev != null && od != null && (Math.abs(ev[0] - od[0]) > 0.015f || Math.abs(ev[2] - od[2]) > 0.015f)
        return if (mirrored) arrayOf(pad(ev!!), pad(od!!)) else { val p = pad(all); arrayOf(p, p) }
    }

    /** Marks which profile rows hold ink on one page. */
    fun rows(px: IntArray, w: Int, h: Int, into: BooleanArray) {
        for (y in 0 until h) { val r = y * PROFILE / h; if (!into[r]) for (x in 0 until w) if (inked(px[y * w + x])) { into[r] = true; break } }
    }

    /** (headerEnd, footerStart) as fractions: first and last ink runs of the text pages' union profile. */
    fun bands(rows: BooleanArray): Pair<Float, Float> {
        val runs = mutableListOf<IntArray>(); var y = 0
        while (y < PROFILE) { if (rows[y]) { val s = y; var e = y; var gap = 0; while (y < PROFILE && gap <= 3) { if (rows[y]) { e = y; gap = 0 } else gap++; y++ }; runs += intArrayOf(s, e) } else y++ }
        return if (runs.size >= 3) (runs.first()[1] + 1f) / PROFILE to runs.last()[0].toFloat() / PROFILE else 0.09f to 0.93f
    }

    /** Picture + caption crop of a picture page, ignoring the running header and page number bands. */
    fun pictureBox(px: IntArray, w: Int, h: Int, hdrEnd: Float, ftrStart: Float): FloatArray? {
        val ya = (hdrEnd * h).toInt(); val yb = (ftrStart * h).toInt()
        var x0 = w; var x1 = -1; var y0 = h; var y1 = -1
        for (y in ya until yb) for (x in 0 until w) if (inked(px[y * w + x])) { if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y }
        return if (x1 < 0) null else pad(floatArrayOf(x0.toFloat() / w, y0.toFloat() / h, (x1 + 1f) / w, (y1 + 1f) / h))
    }
}

object Scanner {
    private const val W = 200

    /** 200px-wide ARGB pixels of one page: (pixels, width, height). */
    fun thumb(r: PdfRenderer, i: Int): Triple<IntArray, Int, Int> = r.openPage(i).use { p ->
        val h = (W.toLong() * p.height / p.width).toInt().coerceAtLeast(1)
        val bm = Bitmap.createBitmap(W, h, Bitmap.Config.ARGB_8888); bm.eraseColor(Color.WHITE)
        p.render(bm, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        val px = IntArray(W * h); bm.getPixels(px, 0, W, 0, 0, W, h); bm.recycle(); Triple(px, W, h)
    }

    /** Blocking; call off the main thread. */
    fun scan(r: PdfRenderer): Scan {
        val n = r.pageCount; val pic = BooleanArray(n); val bbox = HashMap<Int, FloatArray>(); val rows = BooleanArray(Pixels.PROFILE)
        for (i in 0 until n) {
            val (px, w, h) = thumb(r, i)
            pic[i] = Pixels.isPicture(px, w, h)
            if (!pic[i]) { Pixels.bbox(px, w, h)?.let { bbox[i] = it }; Pixels.rows(px, w, h, rows) }
        }
        val (hdr, ftr) = Pixels.bands(rows); val pbox = HashMap<Int, FloatArray>()
        for (i in 0 until n) if (pic[i]) { val (px, w, h) = thumb(r, i); Pixels.pictureBox(px, w, h, hdr, ftr)?.let { pbox[i] = it } }
        return Scan(pic, pbox, Pixels.textBoxes(bbox))
    }

    /** Fallback while no scan exists: one page's picture/text decision. */
    fun isPicture(r: PdfRenderer, i: Int): Boolean { val (px, w, h) = thumb(r, i); return Pixels.isPicture(px, w, h) }
}

/** Process-wide scan jobs: started right after import, shared with a reader that opens before it finishes. */
object Scans {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val jobs = ConcurrentHashMap<String, Deferred<Scan?>>()

    // shortcut: killed with the process; an interrupted scan is restarted by the next library start or reader open
    fun get(ctx: Context, md5: String, path: String): Deferred<Scan?> = jobs.getOrPut(md5) {
        scope.async {
            val cache = File(ctx.filesDir, "scans/$md5.json")
            runCatching {
                ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    val r = PdfRenderer(fd)
                    try {
                        Scan.fromJson(cache.takeIf { it.exists() }?.readText() ?: "", r.pageCount) ?: run {
                            val t = System.nanoTime()
                            Scanner.scan(r).also { cache.parentFile!!.mkdirs(); cache.writeText(it.toJson()); Log.i("Glyph", "scan ${r.pageCount}p ${(System.nanoTime() - t) / 1_000_000} ms") }
                        }
                    } finally { r.close() }
                }
            }.onFailure { Log.w("Glyph", "scan failed", it); jobs.remove(md5) }.getOrNull()
        }
    }
}

/** Reader position for a PDF: page index plus an offset. shortcut: paged mode always writes offset 0; kept so a scrolling mode can use it. */
data class PdfPos(val page: Int, val offset: Int) {
    fun format() = "$page:$offset"
    companion object {
        fun parse(s: String?): PdfPos {
            val p = s?.split(':') ?: return PdfPos(0, 0)
            val page = p.getOrNull(0)?.toIntOrNull()?.takeIf { it >= 0 } ?: return PdfPos(0, 0)
            return PdfPos(page, p.getOrNull(1)?.toIntOrNull() ?: 0)
        }
    }
}
