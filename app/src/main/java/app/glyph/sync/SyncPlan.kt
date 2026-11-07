package app.glyph.sync

import app.glyph.data.Book
import app.glyph.library.nameFromFile

/** One entry of the Drive folder listing. [md5] is null when Drive reports none. */
data class DriveFile(val id: String, val name: String, val mime: String, val size: Long, val md5: String?)

sealed interface SyncAction {
    data class Link(val bookId: Long, val file: DriveFile) : SyncAction      // same bytes already on the phone: no download
    data class Add(val file: DriveFile) : SyncAction                          // new tile, not downloaded
    data class Rename(val bookId: Long, val name: String) : SyncAction
    data class Replace(val bookId: Long, val file: DriveFile) : SyncAction    // newer version; position kept
    data class MarkGone(val bookId: Long, val gone: Boolean) : SyncAction     // flag only; the book stays
}

/** "pdf" / "epub" by extension, else by mime type; null for anything else. */
fun driveFormat(f: DriveFile): String? = when {
    f.name.endsWith(".pdf", true) || f.mime == "application/pdf" -> "pdf"
    f.name.endsWith(".epub", true) || f.mime == "application/epub+zip" -> "epub"
    else -> null
}

/** True when the book's title was derived from the Drive file name, so a rename should retitle it (EPUB metadata titles stay). */
fun titleFollowsName(b: Book) = b.format == "pdf" || b.title == nameFromFile(b.driveName ?: "").title

/** Pure decision step: what to change locally, given the books and the Drive folder listing. Never deletes anything. */
fun planSync(local: List<Book>, drive: List<DriveFile>): List<SyncAction> {
    val liveIds = drive.mapTo(HashSet()) { it.id }
    val linkedIds = local.mapNotNullTo(HashSet()) { it.driveFileId }
    // usable = PDF/EPUB with a size and an md5; unverifiable files are skipped. Same content twice in Drive: one wins (the one we already track).
    val usable = drive.filter { driveFormat(it) != null && it.size > 0 && !it.md5.isNullOrBlank() }
        .groupBy { it.md5!!.lowercase() }
        .map { (_, g) -> g.firstOrNull { it.id in linkedIds } ?: g.minWith(compareBy({ it.name }, { it.id })) }
        .sortedBy { it.name }
    val byMd5 = local.associateBy { it.md5 }
    val byFile = local.filter { it.driveFileId != null }.associateBy { it.driveFileId }
    val out = mutableListOf<SyncAction>()
    val relinked = HashSet<Long>()
    for (f in usable) {
        val m = f.md5!!.lowercase()
        val b = byFile[f.id]
        if (b != null) {
            if (b.md5 == m) {
                if (b.driveMd5 != m) out += SyncAction.Link(b.id, f) // reverted on Drive before the newer version came down: drop the pending replace
                else if (f.name != b.driveName) out += SyncAction.Rename(b.id, f.name)
            }
            else if (byMd5[m] == null) out += SyncAction.Replace(b.id, f)
        } else {
            val same = byMd5[m]
            when {
                same == null -> out += SyncAction.Add(f)
                same.driveFileId == null || same.driveFileId !in liveIds -> { out += SyncAction.Link(same.id, f); relinked += same.id }
            }
        }
    }
    for (b in local) if (b.driveFileId != null && b.id !in relinked) {
        val gone = b.driveFileId !in liveIds
        if (gone != b.driveGone) out += SyncAction.MarkGone(b.id, gone)
    }
    return out
}

/** Where to resume a partial download of [total] bytes from a .part file of [partLen] bytes. A part that is too long is useless. */
fun resumeOffset(partLen: Long, total: Long): Long = if (partLen in 1..total) partLen else 0

fun rangeHeader(from: Long): String? = if (from > 0) "bytes=$from-" else null
