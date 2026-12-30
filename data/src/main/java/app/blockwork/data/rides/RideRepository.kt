package app.blockwork.data.rides

import app.blockwork.domain.plan.LinkedRide
import app.blockwork.domain.plan.PlanProgress
import app.blockwork.domain.plan.RiddenWorkout
import app.blockwork.domain.plan.SessionOutcome
import app.blockwork.domain.plan.SessionStatus
import app.blockwork.domain.plan.TrainingPlan
import app.blockwork.domain.training.FtpCheck
import app.blockwork.domain.training.IntensityDistribution
import app.blockwork.domain.training.ReadinessCheck
import app.blockwork.domain.training.ReadinessLevel
import app.blockwork.domain.training.RideFingerprint
import app.blockwork.domain.training.RideLoad
import app.blockwork.domain.training.RideProfile
import app.blockwork.domain.training.RideSample
import app.blockwork.domain.training.RideStats
import app.blockwork.domain.training.RideSummary
import app.blockwork.domain.training.RrInterval
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RideRepository @Inject constructor(private val dao: RideDao) {

    val rides: Flow<List<RideEntity>> = dao.observeRides()

    fun observe(id: Long): Flow<RideEntity?> = dao.observeRide(id)

    /** Finished rides linked to training-plan sessions. */
    val planRides: Flow<List<LinkedRide>> = dao.observePlanRides().map { rows ->
        rows.mapNotNull { r ->
            r.plannedSessionId?.let { LinkedRide(it, r.id, r.durationSec ?: 0, r.completed) }
        }
    }

    suspend fun ride(id: Long): RideEntity? = dao.ride(id)

    suspend fun samples(id: Long): List<RideSample> = dao.samples(id).map { it.toDomain() }

    suspend fun rrIntervals(id: Long): List<RrInterval> = dao.rrIntervals(id).map { RrInterval(it.idx, it.elapsedSec, it.rrMs) }

    /**
     * Rides interrupted by the app being killed have samples but no summary:
     * compute it from the samples and mark the ride finished (not completed).
     */
    suspend fun recoverIfUnfinished(ride: RideEntity): RideEntity {
        if (ride.finished) return ride
        val summary = RideStats.summarize(samples(ride.id), ride.ftp)
        val recovered = ride.withSummary(summary, completed = false)
        dao.updateRide(recovered)
        return recovered
    }

    /**
     * Fingerprints of the finished rides from [since] on, for [FtpCheck]. Loads their samples one
     * ride at a time; call off the main thread.
     */
    suspend fun fingerprintsSince(since: LocalDate, zone: ZoneId = ZoneId.systemDefault()): List<RideFingerprint> =
        dao.finishedRidesSince(since.atStartOfDay(zone).toInstant().toEpochMilli()).map { ride ->
            FtpCheck.fingerprint(
                samples = samples(ride.id),
                date = Instant.ofEpochMilli(ride.startedAt).atZone(zone).toLocalDate(),
                ftp = ride.ftp,
                isFtpTest = ride.isFtpTest,
                completed = ride.completed,
            )
        }

    /** Finished rides never change, so their profiles are computed once per app run. */
    private val profileCache = ConcurrentHashMap<Long, RideProfile>()

    /**
     * Profiles of all finished rides for the history analyses, oldest first. Reads the samples of
     * rides not seen before; call off the main thread.
     */
    suspend fun profiles(zone: ZoneId = ZoneId.systemDefault()): List<RideProfile> {
        val rides = dao.finishedRidesSince(0)
        profileCache.keys.retainAll(rides.map { it.id }.toSet())
        return rides.map { profile(it, zone) }
    }

    private suspend fun profile(ride: RideEntity, zone: ZoneId): RideProfile =
        profileCache.getOrPut(ride.id) { RideProfile.of(samples(ride.id), ride.date(zone), ride.ftp) }

    /**
     * Finished rides from [since] on, on and off the plan, for [app.blockwork.domain.plan.PlanUpdater].
     * Reads the samples of rides not seen before; call off the main thread.
     */
    suspend fun riddenWorkouts(since: LocalDate, zone: ZoneId = ZoneId.systemDefault()): List<RiddenWorkout> =
        dao.finishedRidesSince(since.atStartOfDay(zone).toInstant().toEpochMilli()).map { ride ->
            val profile = profile(ride, zone)
            RiddenWorkout(
                rideId = ride.id,
                name = ride.workoutName,
                date = ride.date(zone),
                durationSec = ride.durationSec ?: 0,
                completed = ride.completed,
                isFtpTest = ride.isFtpTest,
                hard = ReadinessCheck.isHardRide(profile.powerZones, ride.isFtpTest),
                intensitySeconds = profile.intensitySeconds,
                plannedSessionId = ride.plannedSessionId,
            )
        }

    /** Links rides (by id) to plan sessions; null removes the link. */
    suspend fun linkToSessions(links: Map<Long, String?>) = dao.setPlannedSessions(links)

    /** Session RPE 1–10 after the ride; null clears it. */
    suspend fun setRpe(id: Long, rpe: Int?) = dao.setRpe(id, rpe?.takeIf { it in 1..10 })

    /** Days from [since] on with a hard ride ([ReadinessCheck.isHardRide]); reads those rides' samples. */
    suspend fun hardRideDays(since: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Set<LocalDate> =
        dao.finishedRidesSince(since.atStartOfDay(zone).toInstant().toEpochMilli())
            .filter { ride ->
                ride.isFtpTest || ReadinessCheck.isHardRide(IntensityDistribution.powerZones(samples(ride.id), ride.ftp), isFtpTest = false)
            }
            .map { it.date(zone) }
            .toSet()

    /** What [sessionOutcomes] needs from a ride's samples: intensity changes and the furthest step reached. */
    private data class RideFacts(val fingerprint: RideFingerprint, val lastStepIndex: Int?)

    /** Finished rides never change; their facts for [sessionOutcomes] are computed once per app run. */
    private val factsCache = ConcurrentHashMap<Long, RideFacts>()

    /**
     * Outcomes of the finished rides linked to [plan]'s sessions that have a template level, for
     * [app.blockwork.domain.plan.PlanAdaptation]. Off-plan rides that were counted for a session later are
     * left out: another workout says nothing about the session's level. Reads the samples of rides not
     * seen before; call off the main thread.
     */
    suspend fun sessionOutcomes(plan: TrainingPlan, zone: ZoneId = ZoneId.systemDefault()): List<SessionOutcome> {
        val sessions = plan.sessions.filter { it.level != null }.associateBy { it.id }
        return dao.planRides().mapNotNull { ride ->
            // A session's own workout carries the session id, also in its lighter version.
            val session = sessions[ride.plannedSessionId]?.takeIf { it.workout.id == ride.workoutId } ?: return@mapNotNull null
            val date = ride.date(zone)
            val facts = factsCache.getOrPut(ride.id) {
                val samples = samples(ride.id)
                RideFacts(
                    FtpCheck.fingerprint(samples, date, ride.ftp, ride.isFtpTest, ride.completed),
                    samples.maxOfOrNull { it.stepIndex },
                )
            }
            val fingerprint = facts.fingerprint
            val link = LinkedRide(session.id, ride.id, ride.durationSec ?: 0, ride.completed)
            SessionOutcome(
                sessionId = session.id,
                date = date,
                readiness = ride.readiness?.let { r -> ReadinessLevel.entries.firstOrNull { it.name == r } },
                finished = PlanProgress.status(plan, session, date, listOf(link)) == SessionStatus.Done,
                hardSec = fingerprint.hardSec,
                raisedSec = fingerprint.raisedSec,
                loweredSec = fingerprint.loweredSec,
                rpe = ride.rpe?.takeIf { it in 1..10 },
                // No samples at all: nothing was ridden, certainly not the intervals.
                lastStepIndex = facts.lastStepIndex ?: -1,
            )
        }
    }

    suspend fun delete(id: Long) {
        dao.deleteRide(id)
        factsCache.remove(id)
    }

    /** Deletes all rides and the readiness check-ins. */
    suspend fun deleteAll() {
        dao.deleteAll()
        factsCache.clear()
    }
}

fun RideEntity.date(zone: ZoneId = ZoneId.systemDefault()): LocalDate = Instant.ofEpochMilli(startedAt).atZone(zone).toLocalDate()

/** Finished rides with a duration count for training load; interrupted ones are left out until recovered. */
fun RideEntity.toLoad(zone: ZoneId = ZoneId.systemDefault()): RideLoad? {
    val duration = durationSec?.takeIf { finished && it > 0 } ?: return null
    return RideLoad(date(zone), duration, tss, energyKj)
}

internal fun RideSampleEntity.toDomain() = RideSample(
    elapsedSec = elapsedSec,
    timestampMillis = timestamp,
    powerWatts = power,
    cadenceRpm = cadence,
    speedKmh = speed,
    heartRateBpm = heartRate,
    targetWatts = targetPower,
    stepIndex = stepIndex,
    intensity = intensity,
)

internal fun RideEntity.withSummary(summary: RideSummary, completed: Boolean) = copy(
    finished = true,
    completed = completed,
    durationSec = summary.durationSec,
    avgPower = summary.avgPower,
    maxPower = summary.maxPower,
    normalizedPower = summary.normalizedPower,
    avgHeartRate = summary.avgHeartRate,
    maxHeartRate = summary.maxHeartRate,
    avgCadence = summary.avgCadence,
    energyKj = summary.energyKj,
    intensityFactor = summary.intensityFactor,
    tss = summary.tss,
    distanceMeters = summary.distanceMeters,
)
