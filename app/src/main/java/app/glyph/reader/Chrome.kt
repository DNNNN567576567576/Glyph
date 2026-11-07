package app.glyph.reader

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

private const val HEADER_GREY = 0xFF6A6A6A.toInt()
private const val PANEL_BG = 0xFF1A1A1A.toInt()
private const val PANEL_TEXT = 0xFF717171.toInt()
private const val PANEL_THUMB = 0xFF8D8D8D.toInt()

/** Thin line + round thumb. onDrag while moving (book untouched), onRelease on finger up. */
class ThinSlider(ctx: Context) : View(ctx) {
    var frac = 0f; set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    var dragging = false; private set
    var onDrag: (Float) -> Unit = {}
    var onRelease: (Float) -> Unit = {}
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF6B6B6B.toInt(); strokeWidth = 3f }
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = PANEL_THUMB }
    private val r = 22f
    override fun onDraw(c: Canvas) {
        val cy = height / 2f
        c.drawLine(r, cy, width - r, cy, line)
        c.drawCircle(r + frac * (width - 2 * r), cy, r, thumb)
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        fun f() = ((e.x - r) / (width - 2 * r)).coerceIn(0f, 1f)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { parent.requestDisallowInterceptTouchEvent(true); dragging = true; frac = f(); onDrag(frac) }
            MotionEvent.ACTION_MOVE -> { frac = f(); onDrag(frac) }
            MotionEvent.ACTION_UP -> { dragging = false; frac = f(); onRelease(frac) }
            MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }
}

/**
 * Everything both readers share: black full-screen immersive root, dim header (title left, "More N p." right)
 * and the bottom panel (title, "N of total", chapter, "More N p.", slider). Centre tap calls [toggle].
 */
class Chrome(private val act: Activity) {
    /** Number of positions (pages). The panel shows "N of total" and the slider spans 0 until total. */
    var total = 0
    /** 0-based index while dragging; the engine may update the chapter name live. */
    var onDrag: (Int) -> Unit = {}
    /** 0-based index when the slider is released: jump there. */
    var onJump: (Int) -> Unit = {}

    private fun tv(size: Float, color: Int, bold: Boolean = false) = TextView(act).apply {
        setTextColor(color); textSize = size; maxLines = 1
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private fun weighted(t: TextView) = t.apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
    private val hTitle = weighted(tv(14f, HEADER_GREY)).apply { setPadding(37, 8, 8, 8) }
    private val hMore = tv(14f, HEADER_GREY).apply { setPadding(8, 8, 37, 8) }
    private val pTitle = weighted(tv(16f, PANEL_TEXT, true))
    private val pCount = tv(16f, PANEL_TEXT, true)
    private val pChapter = weighted(tv(16f, PANEL_TEXT))
    private val pMore = tv(16f, PANEL_TEXT)
    private val slider = ThinSlider(act)
    private val panel = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL; setBackgroundColor(PANEL_BG); isClickable = true; visibility = View.GONE
        setPadding(56, 36, 56, 20)
        addView(LinearLayout(act).apply { addView(pTitle); addView(pCount) })
        addView(LinearLayout(act).apply { setPadding(0, 22, 0, 6); addView(pChapter); addView(pMore) })
        addView(slider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 90))
    }

    init {
        slider.onDrag = { f -> if (total > 1) { val i = Math.round(f * (total - 1)); pCount.text = "${i + 1} of $total"; onDrag(i) } }
        slider.onRelease = { f -> if (total > 1) onJump(Math.round(f * (total - 1))) }
    }

    fun setTitle(t: String) { hTitle.text = t; pTitle.text = t }
    fun toggle() { panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
    fun setChapter(s: String) { pChapter.text = s }
    fun setMore(pagesLeft: Int?) { val t = pagesLeft?.let { "More $it p." } ?: ""; hMore.text = t; pMore.text = t }

    /** Show the reader's current place (0-based). Ignored while the slider is being dragged. */
    fun setPage(index0: Int) {
        if (slider.dragging) return
        pCount.text = if (total == 0) "…" else "${index0 + 1} of $total"
        if (total > 1) slider.frac = index0.toFloat() / (total - 1)
    }

    /** Builds the black immersive screen around [content]; call setContentView(result). */
    fun build(content: View): View {
        val frame = FrameLayout(act).apply {
            addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        }
        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK)
            addView(LinearLayout(act).apply { addView(hTitle); addView(hMore) })
            addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        act.window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        WindowCompat.setDecorFitsSystemWindows(act.window, false)
        act.window.attributes = act.window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        root.setOnApplyWindowInsetsListener { v, i ->
            // keep clear of the camera cutout and, while they are transiently shown, the system bars
            val b = WindowInsetsCompat.toWindowInsetsCompat(i).getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom); i
        }
        // normal Android immersive behaviour: bars hidden, a swipe from the edge shows them briefly
        root.post { WindowInsetsControllerCompat(act.window, root).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
            isAppearanceLightStatusBars = false; isAppearanceLightNavigationBars = false
        } }
        return root
    }
}
