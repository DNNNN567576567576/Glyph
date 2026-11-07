package app.glyph

import app.glyph.reader.pdf.PdfPos
import app.glyph.reader.pdf.Pixels
import org.junit.Assert.*
import org.junit.Test

class PixelsTest {
    private val white = 0xFFFFFFFF.toInt(); private val black = 0xFF000000.toInt(); private val red = 0xFFFF0000.toInt()
    private fun img(w: Int, h: Int, f: (Int, Int) -> Int) = IntArray(w * h) { f(it % w, it / w) }

    @Test fun bboxOfBlock() {
        val b = Pixels.bbox(img(100, 100) { x, y -> if (x in 20 until 60 && y in 10 until 50) black else white }, 100, 100)!!
        assertArrayEquals(floatArrayOf(0.2f, 0.1f, 0.6f, 0.5f), b, 1e-6f)
    }
    @Test fun blankPageHasNoBox() = assertNull(Pixels.bbox(IntArray(100) { white }, 10, 10))
    @Test fun textPageIsNotPicture() = assertFalse(Pixels.isPicture(img(200, 280) { x, y -> if (y % 14 < 2 && x in 20..180) black else white }, 200, 280))
    @Test fun solidColourIsPicture() = assertTrue(Pixels.isPicture(img(200, 280) { _, _ -> red }, 200, 280))
    @Test fun unionAndPad() {
        val t = Pixels.textBoxes(mapOf(0 to floatArrayOf(0.1f, 0.1f, 0.8f, 0.9f), 1 to floatArrayOf(0.105f, 0.08f, 0.805f, 0.92f)))
        assertArrayEquals(floatArrayOf(0.1f - 0.012f, 0.08f - 0.008f, 0.805f + 0.012f, 0.92f + 0.008f), t[0], 1e-6f)
    }
    @Test fun noTextPagesGivesWholePage() = assertArrayEquals(floatArrayOf(0f, 0f, 1f, 1f), Pixels.textBoxes(emptyMap())[0], 0f)
    @Test fun mirroredMarginsGiveTwoCrops() {
        val t = Pixels.textBoxes(mapOf(0 to floatArrayOf(0.05f, 0.1f, 0.8f, 0.9f), 1 to floatArrayOf(0.2f, 0.1f, 0.95f, 0.9f)))
        assertTrue(t[0][0] < t[1][0])
    }
    @Test fun bandsFromThreeRuns() {
        val rows = BooleanArray(Pixels.PROFILE).also { r -> for (i in 10..14) r[i] = true; for (i in 40..250) r[i] = true; for (i in 280..285) r[i] = true }
        val (h, f) = Pixels.bands(rows)
        assertEquals(15f / Pixels.PROFILE, h, 1e-6f); assertEquals(280f / Pixels.PROFILE, f, 1e-6f)
    }
    @Test fun positionRoundTrip() { assertEquals(PdfPos(41, 0), PdfPos.parse(PdfPos(41, 0).format())); assertEquals(PdfPos(7, 120), PdfPos.parse("7:120")) }
    @Test fun badPositionIsFirstPage() { assertEquals(PdfPos(0, 0), PdfPos.parse(null)); assertEquals(PdfPos(0, 0), PdfPos.parse("garbage")); assertEquals(PdfPos(0, 0), PdfPos.parse("-3:x")) }
}
