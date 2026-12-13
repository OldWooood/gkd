package li.songe.gkd.db

import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.withTransaction
import li.songe.gkd.app
import li.songe.gkd.data.ActionLog
import li.songe.gkd.data.AppConfig
import li.songe.gkd.data.SubsConfig
import li.songe.gkd.data.SubsItem
import li.songe.gkd.util.dbFolder
import li.songe.gkd.util.json

// v17: 删除已无用的 category_config 表; 不再维护旧版本迁移链, 低版本数据由破坏性回退重置
@Database(
    version = 17,
    entities = [
        SubsItem::class,
        SubsConfig::class,
        ActionLog::class,
        AppConfig::class,
    ],
)
@TypeConverters(DbConverters::class)
abstract class AppDb : RoomDatabase() {
    abstract fun subsItemDao(): SubsItem.SubsItemDao
    abstract fun subsConfigDao(): SubsConfig.SubsConfigDao
    abstract fun appConfigDao(): AppConfig.AppConfigDao
    abstract fun actionLogDao(): ActionLog.ActionLogDao
}

@Suppress("unused")
class DbConverters {
    @TypeConverter
    fun fromListStringToString(list: List<String>): String {
        return json.encodeToString(list)
    }

    @TypeConverter
    fun fromStringToList(value: String): List<String> {
        if (value.isEmpty()) return emptyList()
        return try {
            json.decodeFromString(value)
        } catch (_: Exception) {
            emptyList()
        }
    }
}

object DbSet {
    private val db by lazy {
        Room.databaseBuilder(
            app,
            AppDb::class.java,
            dbFolder.resolve("gkd.db").absolutePath
        ).fallbackToDestructiveMigration(true).build()
    }
    val subsItemDao get() = db.subsItemDao()
    val subsConfigDao get() = db.subsConfigDao()
    val actionLogDao get() = db.actionLogDao()
    val appConfigDao get() = db.appConfigDao()

    suspend fun <T> withTransaction(block: suspend () -> T): T = db.withTransaction(block)
}
