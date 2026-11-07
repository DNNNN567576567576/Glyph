package app.glyph.library

import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color as AColor
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.alpha
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.glyph.sync.Sync
import app.glyph.R
import app.glyph.data.Book
import app.glyph.data.Db
import app.glyph.reader.epub.EpubReaderActivity
import app.glyph.reader.pdf.PdfReaderActivity
import app.glyph.reader.pdf.Scans
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val Bg = Color(0xFF120E1C)
private val Surface = Color(0xFF1E1733)
private val Accent1 = Color(0xFF3A2C5E)
private val Dim = Color(0xFF8F86A6)
private val Lilac = Color(0xFFB8A2E3)
private val Ink = Color(0xFFE6DFF2)
private val Amber = Color(0xFFE8B15A)
private val Pixel = FontFamily(Font(R.font.pixelify_sans))

class LibraryActivity : ComponentActivity() {
    private var openWhenDone = -1L // a tapped, not-yet-downloaded tile

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(AColor.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        val dao = Db.get(this)
        // scans normally start at import; this resumes any that a process death interrupted
        lifecycleScope.launch { dao.pdfs().forEach { Scans.get(applicationContext, it.md5, it.localPath) } }
        Sync.start(applicationContext)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                Sync.downloaded.collect { id -> if (id == openWhenDone) { openWhenDone = -1; dao.byId(id)?.let(::open) } }
            }
        }
        setContent {
            val consent by Sync.consent.collectAsState()
            val message by Sync.message.collectAsState()
            val connect = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { Sync.start(applicationContext) }
            val books by dao.all().collectAsState(initial = emptyList())
            val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(::import) }
            val add = { pick.launch(arrayOf("application/pdf", "application/epub+zip")) }
            Column(Modifier.fillMaxSize().background(Bg).systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    BasicText("GLYPH", Modifier.weight(1f), TextStyle(color = Lilac, fontFamily = Pixel, fontSize = 30.sp))
                    consent?.let { c ->
                        Box(Modifier.padding(end = 12.dp).background(Accent1).clickable { connect.launch(IntentSenderRequest.Builder(c.intentSender).build()) }.padding(horizontal = 10.dp, vertical = 8.dp)) {
                            BasicText("Connect Drive", style = TextStyle(color = Lilac, fontSize = 12.sp))
                        }
                    }
                    Box(Modifier.size(44.dp).background(Accent1).clickable(onClick = add), Alignment.Center) {
                        BasicText("+", style = TextStyle(color = Ink, fontFamily = Pixel, fontSize = 28.sp))
                    }
                }
                message?.let { BasicText(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), TextStyle(color = Dim, fontSize = 12.sp)) }
                if (books.isEmpty()) Empty(add) else Grid(books)
            }
        }
    }

    private fun import(uri: Uri) = lifecycleScope.launch {
        val name = contentResolver.query(uri, null, null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null } ?: uri.lastPathSegment ?: ""
        val book = runCatching { importBook(applicationContext, name) { contentResolver.openInputStream(uri) } }.getOrNull()
        if (book == null) Toast.makeText(this@LibraryActivity, "Could not add that file (PDF or EPUB only)", Toast.LENGTH_LONG).show()
    }

    private fun tapUndownloaded(b: Book) {
        if (b.driveGone) { Sync.message.value = "That book is no longer on Drive."; return }
        openWhenDone = b.id
        Sync.request(applicationContext, b.id)
    }

    private fun open(b: Book) =
        startActivity(Intent(this, if (b.format == "pdf") PdfReaderActivity::class.java else EpubReaderActivity::class.java).putExtra("id", b.id))

    @Composable private fun Empty(add: () -> Unit) {
        val shelf = ImageBitmap.imageResource(R.drawable.empty_shelf)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val wPx = with(androidx.compose.ui.platform.LocalDensity.current) { maxWidth.toPx() }
            val s = (wPx * 0.7f / shelf.width).toInt().coerceAtLeast(1) // whole-number pixel scale only
            Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
                PixelImage(shelf, s)
                Spacer(Modifier.height(32.dp))
                Box(Modifier.background(Lilac).clickable(onClick = add).padding(horizontal = 24.dp, vertical = 14.dp)) {
                    BasicText("ADD A BOOK", style = TextStyle(color = Bg, fontFamily = Pixel, fontSize = 20.sp))
                }
            }
        }
    }

    @Composable private fun Grid(books: List<Book>) {
        val progress by Sync.progress.collectAsState()
        val lastId = books.filter { it.lastOpenedAt > 0 }.maxByOrNull { it.lastOpenedAt }?.id
        LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            items(books, key = { it.id }) { b -> Tile(b, b.id == lastId, progress[b.id]) }
        }
    }

    @Composable private fun Tile(b: Book, last: Boolean, downloading: Float?) {
        val ready = b.localPath.isNotEmpty()
        Column(Modifier.then(if (ready) Modifier else Modifier.alpha(0.55f)).clickable { if (ready) open(b) else tapUndownloaded(b) }) {
            Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).background(Surface).clipToBounds().then(if (last) Modifier.border(3.dp, Amber) else Modifier)) {
                val ctx = LocalContext.current
                val cover by produceState<ImageBitmap?>(null, b.md5) {
                    value = withContext(Dispatchers.IO) { coverFile(ctx, b.md5).takeIf(File::exists)?.let { BitmapFactory.decodeFile(it.path)?.asImageBitmap() } }
                }
                cover?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                    ?: BasicText(b.title, Modifier.align(Alignment.Center).padding(8.dp), TextStyle(color = Dim, fontFamily = Pixel, fontSize = 15.sp, textAlign = TextAlign.Center), maxLines = 5, overflow = TextOverflow.Ellipsis)
                if (last) Candle(Modifier.align(Alignment.BottomEnd).padding(8.dp))
                downloading?.let { Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(it.coerceAtLeast(0.02f)).height(2.dp).background(Lilac)) }
            }
            Spacer(Modifier.height(6.dp))
            BasicText(b.title, style = TextStyle(color = Ink, fontSize = 13.sp, lineHeight = 16.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
            b.author?.let { BasicText(it, style = TextStyle(color = Dim, fontSize = 11.sp), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }

    /** The only animation in the app: 4-frame flicker, nearest-neighbour, whole-number scale. */
    @Composable private fun Candle(modifier: Modifier) {
        val frames = listOf(R.drawable.candle_0, R.drawable.candle_1, R.drawable.candle_2, R.drawable.candle_3).map { ImageBitmap.imageResource(it) }
        var f by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) { while (true) { delay(listOf(90L, 120L, 160L, 110L).random()); f = (f + 1) % 4 } }
        PixelImage(frames[f], 4, modifier)
    }
}

/** Draws [img] at exactly [scale] device pixels per source pixel, no smoothing. */
@Composable private fun PixelImage(img: ImageBitmap, scale: Int, modifier: Modifier = Modifier) {
    val size = IntSize(img.width * scale, img.height * scale)
    Canvas(modifier.size(with(androidx.compose.ui.platform.LocalDensity.current) { DpSize(size.width.toDp(), size.height.toDp()) })) {
        drawImage(img, dstOffset = IntOffset.Zero, dstSize = size, filterQuality = FilterQuality.None)
    }
}
