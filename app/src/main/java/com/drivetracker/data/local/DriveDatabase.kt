package com.drivetracker.data.local

import androidx.room.*
import com.drivetracker.data.model.DriveDataPoint
import com.drivetracker.data.model.DriveSession
import com.drivetracker.data.model.DriveStats
import com.drivetracker.data.model.WheelAssignment
import kotlinx.coroutines.flow.Flow

@Dao
interface DriveSessionDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSession(session: DriveSession): Long

    @Query("SELECT * FROM drive_sessions ORDER BY timestamp DESC")
    fun getAllSessions(): Flow<List<DriveSession>>

    @Query("SELECT * FROM drive_sessions ORDER BY timestamp DESC LIMIT 1")
    suspend fun getLatestSession(): DriveSession?

    @Query("SELECT * FROM drive_sessions WHERE id = :sessionId LIMIT 1")
    fun getSessionById(sessionId: Long): Flow<DriveSession?>

    @Query("""
        SELECT 
            COALESCE(SUM(distanceKm), 0) as totalDistanceKm,
            COALESCE(SUM(durationMs), 0) as totalDurationMs,
            COALESCE(SUM(stoppedTimeMs), 0) as totalStoppedTimeMs,
            COUNT(*) as totalTrips,
            COALESCE(MAX(topSpeedKmh), 0) as topSpeedKmh,
            COALESCE(MIN(CASE WHEN best0to100Ms > 0 THEN best0to100Ms END), 0) as best0to100Ms,
            COALESCE(SUM(leftTurns), 0) as totalLeftTurns,
            COALESCE(SUM(rightTurns), 0) as totalRightTurns,
            COALESCE(SUM(brakeEvents), 0) as totalBrakeEvents,
            COALESCE(SUM(laneChanges), 0) as totalLaneChanges,
            COALESCE(SUM(sharpTurns), 0) as totalSharpTurns,
            COALESCE(SUM(hardAccelEvents), 0) as totalHardAccels,
            COALESCE(MAX(maxDecelerationMs2), 0) as maxDecelerationMs2,
            COALESCE(MAX(maxAccelerationMs2), 0) as maxAccelerationMs2,
            COALESCE(MAX(peakGForce), 0) as peakGForce,
            COALESCE(MAX(topCornerSpeedKmh), 0) as topCornerSpeedKmh,
            COALESCE(AVG(safetyScore), 100) as avgSafetyScore
        FROM drive_sessions
    """)
    fun getAggregatedStats(): Flow<AggregatedStats>

    @Delete
    suspend fun deleteSession(session: DriveSession)

    @Update
    suspend fun updateSession(session: DriveSession)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDataPoints(points: List<DriveDataPoint>)

    @Query("SELECT * FROM drive_data_points WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    fun getDataPointsForSession(sessionId: Long): Flow<List<DriveDataPoint>>

    @Delete
    suspend fun deleteSessions(sessions: List<DriveSession>)
}

@Dao
interface WheelAssignmentDao {
    @Query("SELECT * FROM wheel_assignments")
    suspend fun getAll(): List<WheelAssignment>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(assignment: WheelAssignment)

    @Query("DELETE FROM wheel_assignments WHERE mac = :mac")
    suspend fun delete(mac: String)

    @Query("DELETE FROM wheel_assignments WHERE wheel = :wheel")
    suspend fun deleteByWheel(wheel: String)
}

data class AggregatedStats(
    val totalDistanceKm: Float,
    val totalDurationMs: Long,
    val totalStoppedTimeMs: Long,
    val totalTrips: Int,
    val topSpeedKmh: Float,
    val best0to100Ms: Long,
    val totalLeftTurns: Int,
    val totalRightTurns: Int,
    val totalBrakeEvents: Int,
    val totalLaneChanges: Int,
    val totalSharpTurns: Int = 0,
    val totalHardAccels: Int = 0,
    val maxDecelerationMs2: Float,
    val maxAccelerationMs2: Float,
    val peakGForce: Float,
    val topCornerSpeedKmh: Float,
    val avgSafetyScore: Float = 100f
)

@Database(
    entities = [DriveSession::class, DriveDataPoint::class, WheelAssignment::class],
    version = 7,
    exportSchema = false
)
abstract class DriveDatabase : RoomDatabase() {
    abstract fun driveSessionDao(): DriveSessionDao
    abstract fun wheelAssignmentDao(): WheelAssignmentDao

    companion object {
        const val DATABASE_NAME = "drive_tracker_db"

        /** v7: TPMS wheel assignments move from SharedPreferences into the DB. Additive — keeps all trips. */
        val MIGRATION_6_7 = object : androidx.room.migration.Migration(6, 7) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS wheel_assignments " +
                        "(mac TEXT NOT NULL, wheel TEXT NOT NULL, PRIMARY KEY(mac))"
                )
            }
        }

        /** v6: event counters for the new detector. Additive only — keeps all existing trips. */
        val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE drive_sessions ADD COLUMN sharpTurns INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE drive_sessions ADD COLUMN hardAccelEvents INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE drive_sessions ADD COLUMN autoStarted INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE drive_data_points ADD COLUMN isHardAccel INTEGER NOT NULL DEFAULT 0")
            }
        }
    }
}
