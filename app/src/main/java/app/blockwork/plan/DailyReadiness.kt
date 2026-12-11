package app.blockwork.plan

import app.blockwork.data.checkins.CheckInRepository
import app.blockwork.data.rides.RideRepository
import app.blockwork.data.rides.toLoad
import app.blockwork.domain.training.Readiness
import app.blockwork.domain.training.ReadinessCheck
import app.blockwork.domain.training.TrainingLoad
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/** Today's readiness from the check-in, the fatigue model and yesterday's rides (PLAN.md §3.7). */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class DailyReadiness @Inject constructor(
    private val checkIns: CheckInRepository,
    private val rides: RideRepository,
) {
    /** Null until the rider checked in on [today]: the check-in is what asks for advice. */
    fun on(today: LocalDate): Flow<Readiness?> = combine(checkIns.observe(today), rides.rides) { checkIn, rows -> checkIn to rows }
        .mapLatest { (checkIn, rows) ->
            if (checkIn == null) return@mapLatest null
            val loads = rows.mapNotNull { it.toLoad() }
            val lastHard = rides.hardRideDays(today.minusDays(1)).filter { it.isBefore(today) }.maxOrNull()
            ReadinessCheck.assess(checkIn, TrainingLoad.fitness(loads, today), loads.minOfOrNull { it.date }, lastHard, today)
        }
        .flowOn(Dispatchers.IO)
}
