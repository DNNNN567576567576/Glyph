@file:OptIn(ExperimentalReadiumApi::class)

package app.glyph.reader.epub

import android.graphics.Color as AColor
import android.os.Bundle
import android.util.Log
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.FragmentContainerView
import androidx.fragment.app.commitNow
import androidx.lifecycle.lifecycleScope
import app.glyph.data.Db
import app.glyph.reader.Chrome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.navigator.input.InputListener
import org.readium.r2.navigator.input.TapEvent
import org.readium.r2.navigator.preferences.Color
import org.readium.r2.navigator.preferences.FontFamily
import org.readium.r2.navigator.preferences.TextAlign
import org.readium.r2.navigator.util.DirectionalNavigationAdapter
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.positions
import org.readium.r2.shared.util.Url
import java.io.File

/** The owner's font size. Fixed on purpose: there is no UI and no code to change it. */
const val READER_FONT_SIZE = 1.1

class EpubReaderActivity : AppCompatActivity() {
    private var pub: Publication? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(null) // no fragment restore: the fragment factory is only set after the async open
        val chrome = Chrome(this)
        val container = FragmentContainerView(this).apply { id = View.generateViewId() }
        setContentView(chrome.build(container))
        val dao = Db.get(this)
        lifecycleScope.launch {
            val book = dao.byId(intent.getLongExtra("id", -1)) ?: return@launch finish()
            chrome.setTitle(book.title)
            dao.touch(book.id, System.currentTimeMillis())
            val pub = withContext(Dispatchers.IO) { openEpub(applicationContext, File(book.localPath)) } ?: run { Log.e("Glyph", "epub open failed"); return@launch finish() }
            this@EpubReaderActivity.pub = pub

            fun key(u: Any) = u.toString().substringBefore('#')
            val readingOrder = pub.readingOrder.map { key(it.url()) }
            val toc = mutableListOf<Link>().also { out -> fun walk(l: List<Link>) { for (x in l) { out += x; walk(x.children) } }; walk(pub.tableOfContents) }
            fun chapterFor(h: Url): String {
                val k = key(h)
                toc.firstOrNull { key(it.url()) == k }?.title?.let { return it }
                val i = readingOrder.indexOf(k)
                return toc.lastOrNull { readingOrder.indexOf(key(it.url())) in 0..i }?.title ?: ""
            }

            var positions: List<Locator> = emptyList()
            var last: Locator? = null
            fun show(l: Locator) {
                chrome.setChapter(chapterFor(l.href))
                chrome.setPage((l.locations.position ?: 1) - 1)
            }
            launch {
                positions = withContext(Dispatchers.Default) { pub.positions() }
                chrome.total = positions.size
                last?.let(::show)
            }
            chrome.onDrag = { i -> positions.getOrNull(i)?.let { chrome.setChapter(chapterFor(it.href)) } }

            val prefs = EpubPreferences(
                fontSize = READER_FONT_SIZE, backgroundColor = Color(AColor.BLACK), textColor = Color(AColor.WHITE),
                fontFamily = FontFamily.SERIF, textAlign = TextAlign.JUSTIFY, hyphens = true, language = pub.metadata.language,
                pageMargins = 0.5, lineHeight = 1.5, paragraphSpacing = 0.0, paragraphIndent = 0.4, publisherStyles = false)
            val initial = book.position?.let { runCatching { Locator.fromJSON(JSONObject(it)) }.getOrNull() }
                // shortcut: a saved locator whose chapter no longer exists (replaced book) opens at the start of the book, not the nearest chapter
                ?.takeIf { key(it.href) in readingOrder }
            supportFragmentManager.fragmentFactory = EpubNavigatorFactory(pub).createFragmentFactory(
                initialLocator = initial, initialPreferences = prefs,
                configuration = EpubNavigatorFragment.Configuration(shouldApplyInsetsPadding = false),
                paginationListener = object : EpubNavigatorFragment.PaginationListener {
                    override fun onPageChanged(pageIndex: Int, totalPages: Int, locator: Locator) = chrome.setMore(totalPages - pageIndex - 1)
                })
            supportFragmentManager.commitNow { add(container.id, EpubNavigatorFragment::class.java, null, "nav") }
            val nav = supportFragmentManager.findFragmentByTag("nav") as EpubNavigatorFragment
            chrome.onJump = { i -> positions.getOrNull(i)?.let { nav.go(it, animated = false) } }
            nav.addInputListener(DirectionalNavigationAdapter(nav))
            nav.addInputListener(object : InputListener { override fun onTap(event: TapEvent): Boolean { chrome.toggle(); return true } })
            nav.currentLocator.collect { l ->
                last = l; show(l)
                dao.setPosition(book.id, l.toJSON().toString(), System.currentTimeMillis())
            }
        }
    }

    override fun onDestroy() { super.onDestroy(); pub?.close() }
}
