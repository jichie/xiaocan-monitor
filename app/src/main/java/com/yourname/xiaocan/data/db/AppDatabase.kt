package com.yourname.xiaocan.data.db

import android.content.Context
import androidx.room.*

// ── 地址管理 ──
@Entity(tableName = "locations")
data class LocationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val latitude: String,
    val longitude: String,
    val cityCode: Int = 110101,
    val enabled: Boolean = true,
    val orderIndex: Int = 0,
)

@Dao
interface LocationDao {
    @Query("SELECT * FROM locations ORDER BY orderIndex ASC, id ASC")
    fun getAll(): kotlinx.coroutines.flow.Flow<List<LocationEntity>>

    @Query("SELECT * FROM locations WHERE enabled = 1 ORDER BY orderIndex ASC, id ASC")
    suspend fun getEnabledList(): List<LocationEntity>

    @Query("SELECT * FROM locations WHERE id = :id")
    suspend fun getById(id: Long): LocationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: LocationEntity): Long

    @Update
    suspend fun update(entity: LocationEntity)

    /** 单选启用：仅启用指定 id 的地址，同时停用其余全部地址 */
    @Query("UPDATE locations SET enabled = CASE WHEN id = :id THEN 1 ELSE 0 END")
    suspend fun enableOnly(id: Long)

    @Delete
    suspend fun delete(entity: LocationEntity)
}

// ── 去重缓存 ──
@Entity(tableName = "seen_promos")
data class SeenPromoEntity(
    @PrimaryKey val pid: String,
    val date: String,
)

@Dao
interface SeenPromoDao {
    @Query("SELECT pid FROM seen_promos WHERE date = :today")
    fun getTodaySeen(today: String): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(entity: SeenPromoEntity)

    @Query("DELETE FROM seen_promos WHERE date != :today")
    fun deleteOld(today: String)
}

// ── 推送历史 ──
@Entity(tableName = "push_history")
data class PushHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val pid: String,
    val name: String,
    val platform: String,
    val netPrice: Double,
    val locationName: String = "",
    val pushTime: Long,
)

@Dao
interface PushHistoryDao {
    @Query("SELECT * FROM push_history WHERE pushTime > :cutoff ORDER BY pushTime DESC LIMIT 200")
    fun getRecent(cutoff: Long): kotlinx.coroutines.flow.Flow<List<PushHistoryEntity>>

    @Insert
    fun insert(entity: PushHistoryEntity)
}

// ── 已抢订单 ──
@Entity(tableName = "grabbed_orders")
data class GrabbedOrderEntity(
    @PrimaryKey val promotionOrderId: Long,
    val orderIdStr: String = "",
    val pid: String = "",
    val name: String = "",
    val platform: String = "",
    val orderAmount: Double = 0.0,
    val cashbackAmount: Double = 0.0,
    val createTime: Long = 0L,
    val icon: String = "",
    val status: Int = 0,
    val grabbedAt: Long = System.currentTimeMillis(),
    val voucherSubmitTime: Long = 0L,
    val rebateConditionStr: String = "",   // 反馈要求（如"用餐反馈（需含字含图）"）
    val timeoutTime: Long = 0L,            // 小蚕服务端返回的真实凭证提交截止时间（毫秒戳）
    val storeId: Long = 0L,                // 小蚕门店 ID，自动审核 UPO 报文需要
    val voucherReminderDeadline: Long = 0L, // 已提醒过的截止时间戳（截止时间变化后允许再次提醒）
)

@Dao
interface GrabbedOrderDao {
    @Query("SELECT * FROM grabbed_orders ORDER BY createTime DESC LIMIT 200")
    fun getAll(): kotlinx.coroutines.flow.Flow<List<GrabbedOrderEntity>>

    @Query("SELECT * FROM grabbed_orders WHERE createTime > :cutoff ORDER BY createTime DESC LIMIT 200")
    fun getRecent(cutoff: Long): kotlinx.coroutines.flow.Flow<List<GrabbedOrderEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: GrabbedOrderEntity)

    @Query("SELECT * FROM grabbed_orders WHERE promotionOrderId = :id LIMIT 1")
    suspend fun getById(id: Long): GrabbedOrderEntity?

    @Update
    suspend fun update(entity: GrabbedOrderEntity)

    /** 进行中且未提交凭证的订单（凭证截止提醒候选） */
    @Query("SELECT * FROM grabbed_orders WHERE status = 0 AND voucherSubmitTime = 0")
    suspend fun getVoucherPending(): List<GrabbedOrderEntity>

    /** 标记某订单已在指定截止时间点推送过提醒（截止时间被延时后可再次提醒） */
    @Query("UPDATE grabbed_orders SET voucherReminderDeadline = :deadline WHERE promotionOrderId = :id")
    suspend fun markVoucherReminder(id: Long, deadline: Long)

    @Query("DELETE FROM grabbed_orders")
    suspend fun clearAll()
}

// ── 待抢订单（预约抢单）──
@Entity(tableName = "pending_grabs")
data class PendingGrabEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val pid: String,
    val promotionId: Long,
    val platformType: Int,
    val name: String,
    val platform: String,
    val startTime: String,       // "HH:mm"
    val net: Double,
    val orderAmount: Double,
    val rebate: Double,
    val stock: Int,
    val icon: String = "",
    val lat: String = "",
    val lng: String = "",
    val cityCode: Int = 0,
    val grabbed: Boolean = false,
    val stockNotified: Boolean = false,  // 库存=1 时是否已通知
    val useAdvance: Boolean = false,     // 使用超前抢单券：到点前 30 分钟自动报名
    val redPackId: Long = 0L,            // 预约抢单使用的红包（0 = 不使用）
    val createdAt: Long = System.currentTimeMillis(),
)

@Dao
interface PendingGrabDao {
    @Query("SELECT * FROM pending_grabs ORDER BY createdAt DESC")
    fun getAll(): kotlinx.coroutines.flow.Flow<List<PendingGrabEntity>>

    @Query("SELECT * FROM pending_grabs WHERE grabbed = 0 ORDER BY createdAt DESC")
    fun getPending(): kotlinx.coroutines.flow.Flow<List<PendingGrabEntity>>

    @Query("SELECT * FROM pending_grabs WHERE grabbed = 0")
    suspend fun getPendingList(): List<PendingGrabEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: PendingGrabEntity): Long

    @Update
    suspend fun update(entity: PendingGrabEntity)

    @Delete
    suspend fun delete(entity: PendingGrabEntity)

    @Query("DELETE FROM pending_grabs WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT * FROM pending_grabs WHERE pid = :pid AND grabbed = 0 LIMIT 1")
    suspend fun getByPid(pid: String): PendingGrabEntity?
}


// ── 活动缓存（持久化最近一次拉取的活动，重启不丢失）──
@Entity(tableName = "promo_cache")
data class PromoCacheEntity(
    @PrimaryKey val id: Int = 1,
    val jsonData: String,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Dao
interface PromoCacheDao {
    @Query("SELECT * FROM promo_cache WHERE id = 1 LIMIT 1")
    suspend fun get(): PromoCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(entity: PromoCacheEntity)

    @Query("DELETE FROM promo_cache")
    suspend fun clear()
}

// ── 数据库 ──
// ── 数据库 ──
@Database(
    entities = [LocationEntity::class, SeenPromoEntity::class, PushHistoryEntity::class, GrabbedOrderEntity::class, PendingGrabEntity::class, PromoCacheEntity::class],
    version = 11,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun locationDao(): LocationDao
    abstract fun seenPromoDao(): SeenPromoDao
    abstract fun pushHistoryDao(): PushHistoryDao
    abstract fun grabbedOrderDao(): GrabbedOrderDao
    abstract fun pendingGrabDao(): PendingGrabDao
    abstract fun promoCacheDao(): PromoCacheDao

    companion object {
        val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE grabbed_orders ADD COLUMN voucherSubmitTime INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE grabbed_orders ADD COLUMN rebateConditionStr TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_6_7 = object : androidx.room.migration.Migration(6, 7) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE grabbed_orders ADD COLUMN timeoutTime INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_7_8 = object : androidx.room.migration.Migration(7, 8) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE pending_grabs ADD COLUMN useAdvance INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_8_9 = object : androidx.room.migration.Migration(8, 9) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE grabbed_orders ADD COLUMN storeId INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_9_10 = object : androidx.room.migration.Migration(9, 10) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE grabbed_orders ADD COLUMN voucherReminderDeadline INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_10_11 = object : androidx.room.migration.Migration(10, 11) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                // 预约（定时）抢单支持红包：redPackId = 0 表示不使用
                db.execSQL("ALTER TABLE pending_grabs ADD COLUMN redPackId INTEGER NOT NULL DEFAULT 0")
            }
        }

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase =
            INSTANCE ?: synchronized(this) {
                Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "xiaocan_db")
                    // 不用 fallbackToDestructiveMigration：迁移缺失时会静默清空地址/订单/待抢数据
                    .addMigrations(MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11).build().also { INSTANCE = it }
            }
    }
}
