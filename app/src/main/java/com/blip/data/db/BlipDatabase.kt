package com.blip.data.db

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(tableName = "devices")
data class DeviceEntity(
    @PrimaryKey val id: String,
    val source: String,
    val name: String?,
    val type: String,
    val address: String?,
    val addressKind: String,
    val firstSeen: Long,
    val lastSeen: Long,
    val timesSeen: Int,
    val lastRssi: Int?,
    val rawJson: String,
    // User-owned fields. Scanner updates never touch these.
    @ColumnInfo(defaultValue = "NULL") val nickname: String? = null,
    @ColumnInfo(defaultValue = "0") val pinned: Boolean = false,
    @ColumnInfo(defaultValue = "0") val markedMine: Boolean = false,
)

/** The columns a scan may write, so a scan can never overwrite a nickname or pin. */
data class DeviceScanUpdate(
    val id: String,
    val source: String,
    val name: String?,
    val type: String,
    val address: String?,
    val addressKind: String,
    val firstSeen: Long,
    val lastSeen: Long,
    val timesSeen: Int,
    val lastRssi: Int?,
    val rawJson: String,
)

@Entity(
    tableName = "sightings",
    indices = [Index("deviceId"), Index("timeMs")],
    foreignKeys = [
        ForeignKey(
            entity = DeviceEntity::class,
            parentColumns = ["id"],
            childColumns = ["deviceId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class SightingEntity(
    @PrimaryKey(autoGenerate = true) val rowId: Long = 0,
    val deviceId: String,
    val timeMs: Long,
    val rssi: Int?,
    val distanceMeters: Float?,
    val confidence: Float?,
    val measured: Boolean,
    val latitude: Double? = null,
    val longitude: Double? = null,
)

data class KnownDevice(
    val id: String,
    val firstSeen: Long,
    val lastSeen: Long,
    val timesSeen: Int,
    val nickname: String?,
    val pinned: Boolean,
    val markedMine: Boolean,
)

@Dao
interface DeviceDao {
    @Upsert(entity = DeviceEntity::class)
    suspend fun upsertScans(devices: List<DeviceScanUpdate>)

    @Insert
    suspend fun insertSightings(sightings: List<SightingEntity>)

    @Transaction
    suspend fun save(devices: List<DeviceScanUpdate>, sightings: List<SightingEntity>) {
        upsertScans(devices)
        insertSightings(sightings)
    }

    @Query("SELECT id, firstSeen, lastSeen, timesSeen, nickname, pinned, markedMine FROM devices")
    suspend fun known(): List<KnownDevice>

    @Query("UPDATE devices SET nickname = :nickname WHERE id = :id")
    suspend fun setNickname(id: String, nickname: String?)

    @Query("UPDATE devices SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: String, pinned: Boolean)

    @Query("DELETE FROM sightings WHERE timeMs < :cutoffMs")
    suspend fun pruneSightings(cutoffMs: Long)

    @Query("DELETE FROM devices WHERE lastSeen < :cutoffMs AND pinned = 0 AND markedMine = 0")
    suspend fun pruneDevices(cutoffMs: Long)
}

/** One reading of a Wi-Fi access point, taken with your position, for estimating where the AP is. */
@Entity(tableName = "ap_samples", indices = [Index("deviceId", "timeMs")])
data class ApSampleEntity(
    @PrimaryKey(autoGenerate = true) val rowId: Long = 0,
    val deviceId: String,
    val timeMs: Long,
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float,
    val rssi: Int,
)

@Dao
interface ApDao {
    @Insert
    suspend fun insert(sample: ApSampleEntity)

    /** The most recent readings for one AP, newest first. */
    @Query("SELECT * FROM ap_samples WHERE deviceId = :id ORDER BY timeMs DESC LIMIT :limit")
    suspend fun recent(id: String, limit: Int): List<ApSampleEntity>

    @Query("SELECT DISTINCT deviceId FROM ap_samples")
    suspend fun ids(): List<String>

    @Query("DELETE FROM ap_samples WHERE timeMs < :cutoffMs")
    suspend fun prune(cutoffMs: Long)
}

@Database(
    entities = [DeviceEntity::class, SightingEntity::class, ApSampleEntity::class],
    version = 2,
    exportSchema = true,
)
abstract class BlipDatabase : RoomDatabase() {
    abstract fun devices(): DeviceDao
    abstract fun accessPoints(): ApDao

    companion object {
        /** Version 2 adds Wi-Fi AP readings. Existing history is kept. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ap_samples` (`rowId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`deviceId` TEXT NOT NULL, `timeMs` INTEGER NOT NULL, `latitude` REAL NOT NULL, " +
                        "`longitude` REAL NOT NULL, `accuracyMeters` REAL NOT NULL, `rssi` INTEGER NOT NULL)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_ap_samples_deviceId_timeMs` ON `ap_samples` (`deviceId`, `timeMs`)",
                )
            }
        }

        fun create(context: Context): BlipDatabase =
            Room.databaseBuilder(context.applicationContext, BlipDatabase::class.java, "blip.db")
                .addMigrations(MIGRATION_1_2)
                .build()
    }
}
