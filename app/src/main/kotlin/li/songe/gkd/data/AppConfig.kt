package li.songe.gkd.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

private var lastAppConfigId = 0L

@Synchronized
private fun buildUniqueAppConfigId(): Long {
    val id = System.currentTimeMillis()
    if (id > lastAppConfigId) {
        lastAppConfigId = id
    } else {
        lastAppConfigId += 1
    }
    return lastAppConfigId
}

@Serializable
@Entity(
    tableName = "app_config",
    indices = [
        Index(
            value = ["subs_id", "app_id"],
            unique = true,
        ),
    ],
)
data class AppConfig(
    @PrimaryKey @ColumnInfo(name = "id") val id: Long = buildUniqueAppConfigId(),
    @ColumnInfo(name = "enable") val enable: Boolean,
    @ColumnInfo(name = "subs_id") val subsId: Long,
    @ColumnInfo(name = "app_id") val appId: String,
) {
    @Dao
    interface AppConfigDao {
        @Query("SELECT * FROM app_config")
        suspend fun queryAll(): List<AppConfig>

        @Update
        suspend fun update(vararg objects: AppConfig): Int

        @Delete
        suspend fun delete(vararg objects: AppConfig): Int

        @Query("DELETE FROM app_config WHERE subs_id=:subsItemId")
        suspend fun delete(subsItemId: Long): Int

        @Query("DELETE FROM app_config WHERE subs_id IN (:subsIds)")
        suspend fun deleteBySubsId(vararg subsIds: Long): Int

        @Insert(onConflict = OnConflictStrategy.REPLACE)
        suspend fun insert(vararg users: AppConfig): List<Long>

        @Query("SELECT * FROM app_config WHERE subs_id=:subsId")
        fun queryAppTypeConfig(subsId: Long): Flow<List<AppConfig>>

        @Query("SELECT * FROM app_config WHERE subs_id IN (SELECT si.id FROM subs_item si WHERE si.enable = 1)")
        fun queryUsedList(): Flow<List<AppConfig>>

        @Insert(onConflict = OnConflictStrategy.IGNORE)
        suspend fun insertOrIgnore(vararg objects: AppConfig): List<Long>

        @Query("SELECT * FROM app_config WHERE subs_id IN (:subsItemIds)")
        suspend fun querySubsItemConfig(subsItemIds: List<Long>): List<AppConfig>
    }
}
