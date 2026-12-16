package app.blockwork.domain.devices

import app.blockwork.domain.BikeSample
import app.blockwork.domain.HeartRateSample
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

enum class ConnectionState { Disconnected, Connecting, Connected }

/**
 * System-level Bluetooth pairing (bonding) with a sensor. Most sensors work without it, so
 * [Idle] covers both "bonded" and "not bonded, nothing going on".
 */
enum class PairingState {
    Idle,

    /** The system is pairing, usually with a dialog on screen. Reconnecting now would break it. */
    InProgress,

    /** Pairing failed, was declined, or the sensor lost its key. Every further connect prompts again. */
    Failed,
}

enum class DeviceKind { HeartRateMonitor, Trainer }

/** A device found while scanning. */
data class DiscoveredDevice(
    val address: String,
    val name: String?,
    val kind: DeviceKind,
    val rssi: Int,
)

/** A device the user selected; the app reconnects to it automatically. */
data class PairedDevice(
    val address: String,
    val name: String?,
    val kind: DeviceKind,
)

data class DeviceStatus(
    val connection: ConnectionState = ConnectionState.Disconnected,
    val address: String? = null,
    val name: String? = null,
    val batteryPercent: Int? = null,
    val model: String? = null,
    val firmware: String? = null,
    /** Last connection error, cleared on successful connect. */
    val error: String? = null,
    val pairing: PairingState = PairingState.Idle,
)

/** Common part of all sensors. Implementations must be safe to call from any coroutine. */
interface SensorDevice {
    val status: StateFlow<DeviceStatus>

    /**
     * Connects to [address] and suspends until the device is ready (true) or the attempt
     * failed (false). Never throws except for cancellation. [name] is the advertised name, if known.
     */
    suspend fun connect(address: String, name: String? = null): Boolean

    suspend fun disconnect()

    /** Sets [DeviceStatus.pairing] back to [PairingState.Idle], so that connecting is allowed again. */
    fun resetPairing() = Unit
}

interface HeartRateMonitor : SensorDevice {
    /** Latest sample; null while disconnected. */
    val heartRate: StateFlow<HeartRateSample?>

    /**
     * RR intervals in milliseconds, one emission per notification that carries any, in arrival
     * order. Unlike [heartRate] nothing is conflated, so beat-to-beat series stay complete.
     */
    val rrIntervals: SharedFlow<List<Int>>
}

data class PowerRange(val minWatts: Int, val maxWatts: Int, val incrementWatts: Int) {
    fun clamp(watts: Int): Int = watts.coerceIn(minWatts, maxWatts)
}

data class TrainerCapabilities(
    val cadenceSupported: Boolean? = null,
    val powerMeasurementSupported: Boolean? = null,
    val powerTargetSupported: Boolean? = null,
    val powerRange: PowerRange? = null,
    /** Raw Fitness Machine Feature value as hex, for diagnostics. */
    val featureRawHex: String? = null,
)

enum class ControlResult { Success, NotConnected, NotSupported, Rejected, Failed }

interface SmartTrainer : SensorDevice {
    /** Latest sample; null while disconnected. */
    val bikeData: StateFlow<BikeSample?>

    val capabilities: StateFlow<TrainerCapabilities>

    /** Sets the ERG target. Requests control from the trainer first if needed. */
    suspend fun setTargetPower(watts: Int): ControlResult

    /** Stops ERG mode and releases control (trainer goes back to free resistance). */
    suspend fun releaseControl(): ControlResult
}
