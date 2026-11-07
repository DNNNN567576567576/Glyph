package app.glyph.reader.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.Gravity
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import me.saket.telephoto.zoomable.ZoomableContentLocation
import me.saket.telephoto.zoomable.rememberZoomableState
import me.saket.telephoto.zoomable.zoomable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.lifecycleScope
import app.glyph.data.Book
import app.glyph.data.Db
import app.glyph.reader.Chrome
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.Executors

private val INVERT = ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f)))
private const val TAG = "Glyph"

/** PdfRenderer is not thread safe: every call goes through this one thread. */
class PageRenderer(private val r: PdfRenderer) {
    val pageCount = r.pageCount
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "pdf-render") }
    private val dispatcher = thread.asCoroutineDispatcher()

    /** Renders [box] (fractions of the page, null = whole page) to a bitmap [outW] pixels wide. */
    suspend fun render(i: Int, box: FloatArray?, outW: Int): Bitmap = withContext(dispatcher) {
        r.openPage(i).use { p ->
            val b = box ?: floatArrayOf(0f, 0f, 1f, 1f)
            val sc = outW / (p.width * (b[2] - b[0]))
            val bm = Bitmap.createBitmap(outW, (p.height * (b[3] - b[1]) * sc).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            bm.eraseColor(Color.WHITE)
            p.render(bm, null, Matrix().apply { postScale(sc, sc); postTranslate(-b[0] * p.width * sc, -b[1] * p.height * sc) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bm
        }
    }

    suspend fun isPicture(i: Int): Boolean = withContext(dispatcher) { Scanner.isPicture(r, i) }

    fun close() { thread.execute { runCatching { r.close() } }; thread.shutdown() }
}

class PdfReaderActivity : ComponentActivity() {
    private var pages: PageRenderer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val chrome = Chrome(this)
        val host = android.widget.FrameLayout(this)
        setContentView(chrome.build(host))
        val dao = Db.get(this)
        lifecycleScope.launch {
            val book = dao.byId(intent.getLongExtra("id", -1)) ?: return@launch finish()
            chrome.setTitle(book.title)
            dao.touch(book.id, System.currentTimeMillis())
            val r = withContext(Dispatchers.IO) {
                runCatching { PageRenderer(PdfRenderer(ParcelFileDescriptor.open(File(book.localPath), ParcelFileDescriptor.MODE_READ_ONLY))) }
            }.getOrElse { e ->
                Log.w(TAG, "pdf open failed", e)
                host.addView(TextView(this@PdfReaderActivity).apply {
                    text = if (e is SecurityException) "This PDF is password-protected and can't be opened." else "This PDF is damaged and can't be opened."
                    setTextColor(0xFF8D8D8D.toInt()); textSize = 16f; gravity = Gravity.CENTER; setPadding(64, 0, 64, 0)
                }, android.widget.FrameLayout.LayoutParams(-1, -1))
                return@launch
            }
            pages = r
            chrome.total = r.pageCount
            // a scan finished at import is picked up instantly; otherwise it is awaited in the background while pages render un-trimmed
            val scan = mutableStateOf<Scan?>(null)
            launch { scan.value = Scans.get(applicationContext, book.md5, book.localPath).await() }
            host.addView(ComposeView(this@PdfReaderActivity).apply { setContent { Pager(book, r, chrome, scan.value) } }, android.widget.FrameLayout.LayoutParams(-1, -1))
        }
    }

    override fun onDestroy() { super.onDestroy(); pages?.close() }

    @Composable private fun Pager(book: Book, r: PageRenderer, chrome: Chrome, scan: Scan?) {
        val n = r.pageCount
        val st = rememberPagerState(PdfPos.parse(book.position).page.coerceIn(0, n - 1)) { n }
        val scope = rememberCoroutineScope()
        val dao = remember { Db.get(this) }
        LaunchedEffect(st) {
            snapshotFlow { st.currentPage }.collect { p ->
                chrome.setPage(p); chrome.setMore(n - p - 1)
                dao.setPosition(book.id, PdfPos(p, 0).format(), System.currentTimeMillis())
            }
        }
        chrome.onJump = { i -> scope.launch { st.scrollToPage(i) } }
        val screenW = resources.displayMetrics.widthPixels
        HorizontalPager(st, Modifier.fillMaxSize(), beyondViewportPageCount = 1, key = { it }) { i ->
            PdfPage(i, r, scan, screenW) { o ->
                val f = o.x / screenW
                when {
                    f < 0.3f -> scope.launch { st.animateScrollToPage((st.currentPage - 1).coerceAtLeast(0)) }
                    f > 0.7f -> scope.launch { st.animateScrollToPage((st.currentPage + 1).coerceAtMost(n - 1)) }
                    else -> chrome.toggle()
                }
            }
        }
    }
}

/** One page's bitmaps; recycled when the page leaves the pager's window (current page and its neighbours). */
private class PageState {
    var picture by mutableStateOf<Boolean?>(null)
    var bitmap by mutableStateOf<Bitmap?>(null)
    var hi by mutableStateOf<Bitmap?>(null)   // 2x render, only while zoomed in
    var dead = false
    fun dispose() { dead = true; bitmap?.recycle(); bitmap = null; hi?.recycle(); hi = null }
}

@Composable private fun PdfPage(i: Int, r: PageRenderer, scan: Scan?, screenW: Int, onTap: (Offset) -> Unit) {
    val s = remember(i, scan) { PageState() }
    DisposableEffect(s) { onDispose { s.dispose() } }
    LaunchedEffect(s) {
        // decided before the page is shown, so it never flips from white to dark
        s.picture = scan?.picture?.getOrNull(i) ?: r.isPicture(i)
        val bm = r.render(i, scan?.crop(i), screenW)
        if (s.dead) bm.recycle() else s.bitmap = bm
    }
    val zs = rememberZoomableState()
    // shortcut: sharpness beyond 2x comes from one whole-page 2x re-render (not visible-region tiles); upgrade if 2x proves too soft
    LaunchedEffect(s) {
        snapshotFlow { (zs.zoomFraction ?: 0f) > 0.1f }.collect { z ->
            if (z && s.hi == null) { val b = r.render(i, scan?.crop(i), screenW * 2); if (s.dead) b.recycle() else s.hi = b }
            else if (!z) { val old = s.hi; s.hi = null; old?.recycle() }
        }
    }
    Box(Modifier.fillMaxSize()) {
        val bm = s.hi ?: s.bitmap
        if (bm != null && s.picture != null) {
            val base = s.bitmap!!
            LaunchedEffect(base) { zs.setContentLocation(ZoomableContentLocation.scaledInsideAndCenterAligned(Size(base.width.toFloat(), base.height.toFloat()))) }
            Image(bm.asImageBitmap(), null, Modifier.fillMaxSize().zoomable(zs, onClick = onTap), contentScale = ContentScale.Fit,
                filterQuality = FilterQuality.High, colorFilter = if (s.picture == false) INVERT else null)
        }
    }
}
