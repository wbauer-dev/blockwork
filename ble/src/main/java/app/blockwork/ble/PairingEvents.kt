package app.blockwork.ble

import android.bluetooth.BluetoothDevice
import app.blockwork.domain.devices.PairingState

/** Translates the system's pairing broadcasts for a device into a [PairingState]. */
internal object PairingEvents {

    /** [bondState] and [previousBondState] only matter for ACTION_BOND_STATE_CHANGED; null = nothing to change. */
    fun stateFor(action: String?, bondState: Int, previousBondState: Int): PairingState? = when (action) {
        // Sent when the system shows its dialog. Since Android 17 also for re-pairing a sensor that
        // lost its key, where the bond state can stay "bonded" the whole time.
        BluetoothDevice.ACTION_PAIRING_REQUEST -> PairingState.InProgress
        // The sensor does not know our key any more (Android 16+; since 17 only after re-pairing failed).
        BluetoothDevice.ACTION_KEY_MISSING -> PairingState.Failed
        BluetoothDevice.ACTION_BOND_STATE_CHANGED -> when (bondState) {
            BluetoothDevice.BOND_BONDING -> PairingState.InProgress
            BluetoothDevice.BOND_BONDED -> PairingState.Idle
            BluetoothDevice.BOND_NONE ->
                // From "bonded": the user removed the sensor in the system settings, so a clean start is possible.
                if (previousBondState == BluetoothDevice.BOND_BONDING) PairingState.Failed else PairingState.Idle
            else -> null
        }
        else -> null
    }
}
