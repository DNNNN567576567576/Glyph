package app.glyph.data

import android.content.Context
import androidx.room.*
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
    val driveFileId: String? = null, // next phase
)

@Dao
interface BookDao {
    @Query("SELECT * FROM Book ORDER BY id DESC") fun all(): Flow<List<Book>>
    @Query("SELECT * FROM Book WHERE id = :id") suspend fun byId(id: Long): Book?
    @Query("SELECT * FROM Book WHERE md5 = :md5") suspend fun byMd5(md5: String): Book?
    @Query("SELECT * FROM Book WHERE format = 'pdf'") suspend fun pdfs(): List<Book>
    @Insert suspend fun insert(b: Book): Long
    @Query("UPDATE Book SET position = :pos, positionUpdatedAt = :t WHERE id = :id") suspend fun setPosition(id: Long, pos: String, t: Long)
    @Query("UPDATE Book SET lastOpenedAt = :t WHERE id = :id") suspend fun touch(id: Long, t: Long)
}

@Database(entities = [Book::class], version = 1, exportSchema = false)
abstract class Db : RoomDatabase() {
    abstract fun books(): BookDao
    companion object {
        @Volatile private var inst: Db? = null
        fun get(c: Context): BookDao = (inst ?: synchronized(this) {
            inst ?: Room.databaseBuilder(c.applicationContext, Db::class.java, "glyph.db").build().also { inst = it }
        }).books()
    }
}
