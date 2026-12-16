package app.blockwork.ble

import android.bluetooth.BluetoothDevice
import app.blockwork.domain.devices.PairingState
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PairingEventsTest {

    private fun bond(state: Int, previous: Int) =
        PairingEvents.stateFor(BluetoothDevice.ACTION_BOND_STATE_CHANGED, state, previous)

    @Test fun successfulPairing() {
        assertThat(bond(BluetoothDevice.BOND_BONDING, BluetoothDevice.BOND_NONE)).isEqualTo(PairingState.InProgress)
        assertThat(bond(BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_BONDING)).isEqualTo(PairingState.Idle)
    }

    @Test fun declinedOrFailedPairing() {
        assertThat(bond(BluetoothDevice.BOND_NONE, BluetoothDevice.BOND_BONDING)).isEqualTo(PairingState.Failed)
    }

    @Test fun removingTheSensorInSystemSettingsAllowsConnectingAgain() {
        assertThat(bond(BluetoothDevice.BOND_NONE, BluetoothDevice.BOND_BONDED)).isEqualTo(PairingState.Idle)
    }

    @Test fun repairingALostKey() {
        assertThat(PairingEvents.stateFor(BluetoothDevice.ACTION_PAIRING_REQUEST, -1, -1)).isEqualTo(PairingState.InProgress)
        assertThat(PairingEvents.stateFor(BluetoothDevice.ACTION_KEY_MISSING, -1, -1)).isEqualTo(PairingState.Failed)
    }

    @Test fun onlyThePolarH9IsPairedUpFront() {
        assertThat(BleHeartRateMonitor.isKnownToAskForPairing("Polar H9 00000000")).isTrue()
        assertThat(BleHeartRateMonitor.isKnownToAskForPairing("Polar H10 00000000")).isFalse()
        assertThat(BleHeartRateMonitor.isKnownToAskForPairing("KICKR CORE 0000")).isFalse()
        assertThat(BleHeartRateMonitor.isKnownToAskForPairing(null)).isFalse()
    }

    @Test fun ignoresOtherBroadcasts() {
        assertThat(PairingEvents.stateFor(BluetoothDevice.ACTION_ACL_CONNECTED, -1, -1)).isNull()
        assertThat(PairingEvents.stateFor(null, -1, -1)).isNull()
        assertThat(bond(-1, -1)).isNull()
    }
}
