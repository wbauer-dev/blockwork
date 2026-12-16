package app.blockwork.domain.devices

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.min

/** Exponential backoff for reconnect attempts. */
class Backoff(
    private val initialMillis: Long = 1_000,
    private val maxMillis: Long = 15_000,
) {
    fun delayFor(attempt: Int): Long = min(maxMillis, initialMillis shl attempt.coerceIn(0, 16))
}

/**
 * Keeps a [SensorDevice] connected: connects, waits for a disconnect, reconnects with
 * backoff. Runs until the calling coroutine is cancelled, then disconnects.
 *
 * Android shows its pairing dialog on every connect to a sensor whose pairing is broken, so
 * reconnecting stops after a failed pairing until [SensorDevice.resetPairing] or a change of
 * the pairing in the system settings.
 */
class ConnectionSupervisor(
    private val device: SensorDevice,
    private val backoff: Backoff = Backoff(),
) {
    suspend fun maintain(address: String, name: String? = null) {
        var failedAttempts = 0
        device.resetPairing()
        try {
            while (currentCoroutineContext().isActive) {
                awaitPairingSettled()
                val connected = device.connect(address, name) &&
                    device.status.value.connection == ConnectionState.Connected
                if (connected) {
                    failedAttempts = 0
                    awaitDisconnect()
                    delay(backoff.delayFor(0))
                } else {
                    delay(backoff.delayFor(failedAttempts++))
                }
            }
        } finally {
            withContext(NonCancellable) { device.disconnect() }
        }
    }

    private suspend fun awaitPairingSettled() {
        val settled = withTimeoutOrNull(PAIRING_TIMEOUT_MS) {
            device.status.first { it.pairing != PairingState.InProgress }
        }
        if (settled == null) device.resetPairing()
        device.status.first { it.pairing != PairingState.Failed }
    }

    /**
     * Suspends until the link is gone. A sensor that stays connected although its pairing failed
     * works without it, so the failure is dropped and a later link loss reconnects as usual.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun awaitDisconnect() {
        device.status
            .distinctUntilChangedBy { it.connection to it.pairing }
            .transformLatest { s ->
                when {
                    s.connection == ConnectionState.Disconnected -> emit(Unit)
                    s.pairing == PairingState.Failed -> {
                        delay(LINK_SURVIVED_MS)
                        device.resetPairing()
                    }
                    s.pairing == PairingState.InProgress -> {
                        delay(PAIRING_TIMEOUT_MS)
                        device.resetPairing()
                    }
                }
            }
            .first()
    }

    private companion object {
        const val PAIRING_TIMEOUT_MS = 60_000L
        const val LINK_SURVIVED_MS = 10_000L
    }
}
