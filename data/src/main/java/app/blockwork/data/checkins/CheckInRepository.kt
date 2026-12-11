package app.blockwork.data.checkins

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import app.blockwork.domain.training.CheckIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The pre-ride readiness check-in (DB v8), at most one per day; a later one replaces it.
 * Self-reported wellbeing counts as health data: it stays on the phone like the rides.
 */
@Entity(tableName = "check_ins")
data class CheckInEntity(
    /** ISO date, e.g. 2026-12-11. */
    @PrimaryKey val date: String,
    val sleep: Int,
    val legs: Int,
    val stress: Int,
    val motivation: Int,
    val createdAt: Long,
)

@Dao
interface CheckInDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(checkIn: CheckInEntity)

    @Query("SELECT * FROM check_ins WHERE date = :date")
    fun observe(date: String): Flow<CheckInEntity?>
}

@Singleton
class CheckInRepository @Inject constructor(private val dao: CheckInDao) {

    fun observe(date: LocalDate): Flow<CheckIn?> = dao.observe(date.toString()).map { e ->
        // Rows outside the scale cannot come from the app; ignore rather than crash.
        e?.let { runCatching { CheckIn(it.sleep, it.legs, it.stress, it.motivation) }.getOrNull() }
    }

    suspend fun save(date: LocalDate, checkIn: CheckIn) = dao.upsert(
        CheckInEntity(date.toString(), checkIn.sleep, checkIn.legs, checkIn.stress, checkIn.motivation, System.currentTimeMillis()),
    )
}
