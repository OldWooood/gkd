package li.songe.gkd.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import li.songe.gkd.util.format

@Serializable
@Entity(
    tableName = "subs_item",
)
data class SubsItem(
    @PrimaryKey @ColumnInfo(name = "id") val id: Long,

    @ColumnInfo(name = "ctime") val ctime: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "mtime") val mtime: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "enable") val enable: Boolean = false,
    @ColumnInfo(name = "enable_update") val enableUpdate: Boolean = true,
    @ColumnInfo(name = "order") val order: Int,
    @ColumnInfo(name = "update_url") val updateUrl: String? = null,
    @ColumnInfo(name = "etag") val etag: String? = null,
    @ColumnInfo(name = "last_modified") val lastModified: String? = null,
) {

    val mtimeStr by lazy { mtime.format("yyyy-MM-dd HH:mm:ss") }

    @Dao
    interface SubsItemDao {
        @Update
        suspend fun update(vararg objects: SubsItem): Int

        @Query("UPDATE subs_item SET enable=:enable WHERE id=:id")
        suspend fun updateEnable(id: Long, enable: Boolean): Int

        @Insert(onConflict = OnConflictStrategy.REPLACE)
        suspend fun insert(vararg users: SubsItem): List<Long>

        @Insert(onConflict = OnConflictStrategy.IGNORE)
        suspend fun insertOrIgnore(vararg users: SubsItem): List<Long>

        @Delete
        suspend fun delete(vararg users: SubsItem): Int

        @Query("UPDATE subs_item SET mtime=:mtime WHERE id=:id")
        suspend fun updateMtime(id: Long, mtime: Long = System.currentTimeMillis()): Int

        @Query("SELECT * FROM subs_item ORDER BY `order`")
        fun query(): Flow<List<SubsItem>>

        @Query("SELECT * FROM subs_item ORDER BY `order`")
        suspend fun queryAll(): List<SubsItem>

        @Query("SELECT * FROM subs_item WHERE id=:id")
        suspend fun queryById(id: Long): SubsItem?

        @Query("SELECT * FROM subs_item WHERE update_url=:updateUrl")
        suspend fun queryByUpdateUrl(updateUrl: String): SubsItem?

        @Query("SELECT MAX(`order`) FROM subs_item")
        suspend fun queryMaxOrder(): Int?

        @Query("UPDATE subs_item SET etag=:etag, last_modified=:lastModified WHERE id=:id")
        suspend fun updateConditionalHeaders(id: Long, etag: String?, lastModified: String?): Int

        @Query("DELETE FROM subs_item WHERE id IN (:ids)")
        suspend fun deleteById(vararg ids: Long): Int
    }

}
