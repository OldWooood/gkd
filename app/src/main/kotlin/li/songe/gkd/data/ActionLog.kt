package li.songe.gkd.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import li.songe.gkd.util.format
import li.songe.gkd.util.getShowActivityId

@Serializable
@Entity(
    tableName = "action_log",
    indices = [
        Index(value = ["subs_id", "id"]),
        Index(value = ["app_id", "id"]),
    ],
)
data class ActionLog(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Int = 0,
    @ColumnInfo(name = "ctime") val ctime: Long,
    @ColumnInfo(name = "app_id") val appId: String,
    @ColumnInfo(name = "activity_id") val activityId: String? = null,
    @ColumnInfo(name = "subs_id") val subsId: Long,
    @ColumnInfo(name = "subs_version", defaultValue = "0") val subsVersion: Int,
    @ColumnInfo(name = "group_key") val groupKey: Int,
    @ColumnInfo(name = "group_type", defaultValue = "2") val groupType: Int,
    @ColumnInfo(name = "rule_index") val ruleIndex: Int,
    @ColumnInfo(name = "rule_key") val ruleKey: Int? = null,
) {

    val showActivityId by lazy { getShowActivityId(appId, activityId) }

    val date by lazy { ctime.format("MM-dd HH:mm:ss SSS") }


    @Dao
    interface ActionLogDao {


        @Insert
        suspend fun insert(vararg objects: ActionLog): List<Long>


        @Query("DELETE FROM action_log WHERE subs_id IN (:subsIds)")
        suspend fun deleteBySubsId(vararg subsIds: Long): Int

        @Query("DELETE FROM action_log")
        suspend fun deleteAll()

        @Query("DELETE FROM action_log WHERE subs_id=:subsId")
        suspend fun deleteSubsAll(subsId: Long)

        @Query("DELETE FROM action_log WHERE app_id=:appId")
        suspend fun deleteAppAll(appId: String)

        @Query("SELECT * FROM action_log ORDER BY id DESC LIMIT 1000")
        fun query(): Flow<List<ActionLog>>

        @Query("SELECT * FROM action_log WHERE subs_id=:subsId ORDER BY id DESC LIMIT 1000")
        fun queryBySubsId(subsId: Long): Flow<List<ActionLog>>

        @Query("SELECT * FROM action_log WHERE app_id=:appId ORDER BY id DESC LIMIT 1000")
        fun queryByAppId(appId: String): Flow<List<ActionLog>>

        @Query("SELECT COUNT(*) FROM action_log")
        fun count(): Flow<Int>


        @Query("SELECT * FROM action_log ORDER BY id DESC LIMIT 1")
        fun queryLatest(): Flow<ActionLog?>

        @Query(
            """
            DELETE FROM action_log
            WHERE (
                    SELECT COUNT(*)
                    FROM action_log
                ) > 500
                AND id <= (
                    SELECT id
                    FROM action_log
                    ORDER BY id DESC
                    LIMIT 1 OFFSET 500
                )
        """
        )
        suspend fun deleteKeepLatest(): Int

        @Query("SELECT app_id FROM action_log GROUP BY app_id ORDER BY MAX(id) DESC")
        fun queryLatestUniqueAppIds(): Flow<List<String>>

        @Query("SELECT app_id FROM action_log WHERE subs_id=:subsItemId AND group_type=${SubsConfig.AppGroupType} GROUP BY app_id ORDER BY MAX(id) DESC")
        fun queryLatestUniqueAppIds(subsItemId: Long): Flow<List<String>>

        @Query("SELECT app_id FROM action_log WHERE subs_id=:subsItemId AND group_key=:globalGroupKey AND group_type=${SubsConfig.GlobalGroupType} GROUP BY app_id ORDER BY MAX(id) DESC")
        fun queryLatestUniqueAppIds(subsItemId: Long, globalGroupKey: Int): Flow<List<String>>
    }
}
