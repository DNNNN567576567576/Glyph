package app.glyph

import app.glyph.data.Book
import app.glyph.sync.*
import app.glyph.sync.SyncAction.*
import org.junit.Assert.*
import org.junit.Test

class SyncPlanTest {
    private fun book(id: Long, md5: String, fid: String? = null, name: String? = null, title: String = "T", format: String = "pdf", path: String = "/x", gone: Boolean = false) =
        Book(id = id, title = title, author = null, format = format, localPath = path, md5 = md5, driveFileId = fid, driveName = name, driveMd5 = if (fid != null) md5 else null, driveGone = gone)
    private fun file(id: String, name: String, md5: String?, size: Long = 100, mime: String = "application/pdf") = DriveFile(id, name, mime, size, md5)

    @Test fun linksExistingBookWithoutDuplicateOrDownload() {
        val a = file("f1", "All Tomorrows.pdf", "aa")
        assertEquals(listOf(Link(1, a)), planSync(listOf(book(1, "aa")), listOf(a)))
    }
    @Test fun md5CaseIgnored() = assertEquals(1, planSync(listOf(book(1, "aa")), listOf(file("f1", "a.pdf", "AA"))).filterIsInstance<Link>().size)
    @Test fun newFileAddsTile() {
        val a = file("f2", "New.epub", "bb", mime = "application/epub+zip")
        assertEquals(listOf(Add(a)), planSync(listOf(book(1, "aa", "f1", "A.pdf")), listOf(file("f1", "A.pdf", "aa"), a)))
    }
    @Test fun unchangedDoesNothing() = assertTrue(planSync(listOf(book(1, "aa", "f1", "A.pdf")), listOf(file("f1", "A.pdf", "aa"))).isEmpty())
    @Test fun renamePdf() =
        assertEquals(listOf(Rename(1, "B.pdf")), planSync(listOf(book(1, "aa", "f1", "A.pdf")), listOf(file("f1", "B.pdf", "aa"))))
    @Test fun titleFollowsNameRules() {
        assertTrue(titleFollowsName(book(1, "a", "f", "A.pdf", title = "custom")))                                   // PDF: always
        assertTrue(titleFollowsName(book(1, "a", "f", "My_Book.epub", title = "My Book", format = "epub")))        // EPUB titled from the file name
        assertFalse(titleFollowsName(book(1, "a", "f", "My_Book.epub", title = "Real Metadata Title", format = "epub"))) // EPUB metadata title stays
    }
    @Test fun differentMd5Replaces() {
        val f = file("f1", "A.pdf", "bb")
        assertEquals(listOf(Replace(1, f)), planSync(listOf(book(1, "aa", "f1", "A.pdf")), listOf(f)))
    }
    @Test fun replaceSkippedWhenNewContentAlreadyOwnedByAnotherBook() =
        assertTrue(planSync(listOf(book(1, "aa", "f1", "A.pdf"), book(2, "bb")), listOf(file("f1", "A.pdf", "bb"))).none { it is Replace })
    @Test fun goneIsFlaggedNotDeleted() {
        assertEquals(listOf(MarkGone(1, true)), planSync(listOf(book(1, "aa", "f1", "A.pdf")), emptyList()))
        assertTrue(planSync(listOf(book(1, "aa", "f1", "A.pdf", gone = true)), emptyList()).isEmpty()) // already flagged
    }
    @Test fun neverDownloadedGoneTileIsFlagged() =
        assertEquals(listOf(MarkGone(1, true)), planSync(listOf(book(1, "aa", "f1", "A.pdf", path = "")), listOf(file("f9", "z.txt", "cc", mime = "text/plain"))))
    @Test fun returnedFileClearsGone() =
        assertEquals(listOf(MarkGone(1, false)), planSync(listOf(book(1, "aa", "f1", "A.pdf", gone = true)), listOf(file("f1", "A.pdf", "aa"))))
    @Test fun manualBookWithoutDriveIsNeverGone() = assertTrue(planSync(listOf(book(1, "aa")), emptyList()).isEmpty())
    @Test fun missingMd5AndZeroSizeAreIgnored() {
        val plan = planSync(emptyList(), listOf(file("a", "a.pdf", null), file("b", "b.pdf", "bb", size = 0), file("c", "c.pdf", "")))
        assertTrue(plan.isEmpty())
    }
    @Test fun unusableFileDoesNotMarkItsBookGone() =
        assertTrue(planSync(listOf(book(1, "aa", "f1", "A.pdf")), listOf(file("f1", "A.pdf", null))).isEmpty())
    @Test fun duplicateContentInDriveAddsOneRow() {
        val plan = planSync(emptyList(), listOf(file("f2", "Copy.pdf", "aa"), file("f1", "Book.pdf", "aa")))
        assertEquals(1, plan.size); assertEquals("f1", (plan[0] as Add).file.id) // lowest name wins, deterministic
    }
    @Test fun duplicateContentKeepsTheTrackedFile() {
        val plan = planSync(listOf(book(1, "aa", "f9", "Z.pdf")), listOf(file("f1", "A.pdf", "aa"), file("f9", "Z.pdf", "aa")))
        assertTrue(plan.isEmpty())
    }
    @Test fun revertedOnDriveDropsPendingReplace() {
        val f = file("f1", "A.pdf", "aa")
        val b = Book(id = 1, title = "T", author = null, format = "pdf", localPath = "/x", md5 = "aa", driveFileId = "f1", driveName = "A.pdf", driveMd5 = "bb")
        assertEquals(listOf(Link(1, f)), planSync(listOf(b), listOf(f)))
    }
    @Test fun movedCopyRelinksAndIsNotGone() {
        val f = file("f2", "A.pdf", "aa")
        assertEquals(listOf(Link(1, f)), planSync(listOf(book(1, "aa", "f1", "A.pdf")), listOf(f)))
    }
    @Test fun ignoresOtherTypesAndAcceptsMime() {
        val plan = planSync(emptyList(), listOf(file("a", "n.txt", "aa", mime = "text/plain"), file("b", "noext", "bb", mime = "application/epub+zip")))
        assertEquals(listOf("b"), plan.map { (it as Add).file.id })
        assertEquals("epub", driveFormat(file("b", "noext", "bb", mime = "application/epub+zip")))
    }
    @Test fun resumeOffsets() {
        assertEquals(0, resumeOffset(0, 100)); assertEquals(40, resumeOffset(40, 100)); assertEquals(100, resumeOffset(100, 100))
        assertEquals(0, resumeOffset(101, 100)) // stale/oversized part restarts
        assertNull(rangeHeader(0)); assertEquals("bytes=40-", rangeHeader(40))
    }
}
