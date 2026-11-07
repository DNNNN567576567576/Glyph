package app.glyph.data

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(indices = [Index("md5", unique = true)])
data class Book(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val author: String?,
    val format: String,            // "pdf" | "epub"
    val localPath: String,
    val md5: String,
    val position: String? = null,  // opaque, owned by the reader engine
    val positionUpdatedAt: Long = 0,
    val lastOpenedAt: Long = 0,
    val driveFileId: String? = null,
    val driveMd5: String? = null,   // md5 Drive reported at last sync; differs from md5 = a newer version waits to download
    @ColumnInfo(defaultValue = "0") val driveSize: Long = 0,
    val driveName: String? = null,  // Drive file name at last sync (rename detection)
    @ColumnInfo(defaultValue = "0") val driveGone: Boolean = false, // not in the Drive folder at last sync; the book stays
)

@Dao
interface BookDao {
    @Query("SELECT * FROM Book ORDER BY id DESC") fun all(): Flow<List<Book>>
    @Query("SELECT * FROM Book WHERE id = :id") suspend fun byId(id: Long): Book?
    @Query("SELECT * FROM Book WHERE md5 = :md5") suspend fun byMd5(md5: String): Book?
    @Query("SELECT * FROM Book WHERE format = 'pdf' AND localPath != ''") suspend fun pdfs(): List<Book>
    @Query("SELECT * FROM Book") suspend fun snapshot(): List<Book>
    /** Not downloaded yet (localPath empty), or downloaded with a newer version on Drive. */
    @Query("SELECT * FROM Book WHERE driveFileId IS NOT NULL AND driveGone = 0 AND (localPath = '' OR (driveMd5 IS NOT NULL AND driveMd5 != md5)) ORDER BY id") suspend fun pending(): List<Book>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(b: Book): Long
    // sync writes touch only their own columns, so a reading position saved meanwhile is never overwritten
    @Query("UPDATE Book SET driveFileId = :fid, driveName = :name, driveMd5 = :md5, driveSize = :size, driveGone = 0 WHERE id = :id") suspend fun link(id: Long, fid: String, name: String, md5: String, size: Long)
    @Query("UPDATE Book SET driveName = :name WHERE id = :id") suspend fun setDriveName(id: Long, name: String)
    @Query("UPDATE Book SET title = :title, author = :author WHERE id = :id") suspend fun setTitle(id: Long, title: String, author: String?)
    @Query("UPDATE Book SET driveMd5 = :md5, driveSize = :size, driveName = :name, driveGone = 0 WHERE id = :id") suspend fun setNewer(id: Long, md5: String, size: Long, name: String)
    @Query("UPDATE Book SET md5 = :md5 WHERE id = :id") suspend fun setMd5(id: Long, md5: String)
    @Query("UPDATE Book SET driveGone = :gone WHERE id = :id") suspend fun setGone(id: Long, gone: Boolean)
    @Query("UPDATE Book SET md5 = :md5, localPath = :path, title = :title, author = :author WHERE id = :id") suspend fun downloaded(id: Long, md5: String, path: String, title: String, author: String?)
    @Query("UPDATE Book SET position = :pos, positionUpdatedAt = :t WHERE id = :id") suspend fun setPosition(id: Long, pos: String, t: Long)
    @Query("UPDATE Book SET lastOpenedAt = :t WHERE id = :id") suspend fun touch(id: Long, t: Long)
}

val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Book ADD COLUMN driveMd5 TEXT")
        db.execSQL("ALTER TABLE Book ADD COLUMN driveSize INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE Book ADD COLUMN driveName TEXT")
        db.execSQL("ALTER TABLE Book ADD COLUMN driveGone INTEGER NOT NULL DEFAULT 0")
    }
}

@Database(entities = [Book::class], version = 2, exportSchema = false)
abstract class Db : RoomDatabase() {
    abstract fun books(): BookDao
    companion object {
        @Volatile private var inst: Db? = null
        fun get(c: Context): BookDao = (inst ?: synchronized(this) {
            inst ?: Room.databaseBuilder(c.applicationContext, Db::class.java, "glyph.db").addMigrations(MIGRATION_1_2).build().also { inst = it }
        }).books()
    }
}
