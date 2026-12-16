package app.blockwork.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import app.blockwork.domain.devices.ConnectionState
import app.blockwork.domain.devices.DeviceStatus
import app.blockwork.domain.devices.PairingState
import app.blockwork.domain.devices.SensorDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import no.nordicsemi.android.ble.BleManager
import no.nordicsemi.android.ble.callback.FailCallback
import no.nordicsemi.android.ble.exception.BluetoothDisabledException
import no.nordicsemi.android.ble.exception.DeviceDisconnectedException
import no.nordicsemi.android.ble.exception.RequestFailedException
import no.nordicsemi.android.ble.data.Data
import no.nordicsemi.android.ble.ktx.suspend
import no.nordicsemi.android.ble.observer.ConnectionObserver
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Base for BLE sensors: connection handling, status flow and Device Information / Battery reads.
 * Subclasses provide a [SensorBleManager] that discovers and subscribes to their own service.
 */
@SuppressLint("MissingPermission") // callers ensure BLUETOOTH_CONNECT is granted
abstract class BleSensorDevice(protected val context: Context) : SensorDevice {

    protected val _status = MutableStateFlow(DeviceStatus())
    override val status: StateFlow<DeviceStatus> = _status.asStateFlow()

    protected abstract val manager: SensorBleManager

    /** Called when the link is gone; clear live values here. */
    protected abstract fun onDisconnected()

    private val adapter
        get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    /**
     * True if the sensor [name] asks for pairing on its own when it is not paired. Android then shows
     * one dialog for the sensor's request and another for the pairing itself. Starting the pairing
     * from our side first saves the first one.
     */
    protected open fun asksForPairing(name: String?): Boolean = false

    @Volatile private var pairOnConnect = false

    private val watchingPairing = AtomicBoolean(false)

    private val pairingReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            if (device == null || device.address != _status.value.address) return
            val state = PairingEvents.stateFor(
                intent.action,
                intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR),
                intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.ERROR),
            ) ?: return
            Log.i(TAG, "pairing ${device.address}: ${intent.action} -> $state")
            _status.update { it.copy(pairing = state) }
        }
    }

    private fun watchPairing() {
        if (!watchingPairing.compareAndSet(false, true)) return
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_PAIRING_REQUEST)
            addAction(BluetoothDevice.ACTION_KEY_MISSING)
        }
        // Exported, because the Bluetooth stack does not run under the system UID. Only the system
        // can send these protected broadcasts.
        ContextCompat.registerReceiver(context, pairingReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
    }

    override fun resetPairing() {
        _status.update { it.copy(pairing = PairingState.Idle) }
    }

    protected fun observe(m: BleManager) {
        m.connectionObserver = object : ConnectionObserver {
            override fun onDeviceConnecting(device: BluetoothDevice) = set(ConnectionState.Connecting)
            override fun onDeviceConnected(device: BluetoothDevice) {
                set(ConnectionState.Connecting)
                if (pairOnConnect && device.bondState == BluetoothDevice.BOND_NONE) {
                    Log.i(TAG, "starting pairing before the sensor asks: ${device.createBond()}")
                }
            }

            override fun onDeviceReady(device: BluetoothDevice) = set(ConnectionState.Connected)
            override fun onDeviceDisconnecting(device: BluetoothDevice) = Unit

            override fun onDeviceFailedToConnect(device: BluetoothDevice, reason: Int) {
                set(ConnectionState.Disconnected, connectionReasonMessage(reason))
            }

            override fun onDeviceDisconnected(device: BluetoothDevice, reason: Int) {
                onDisconnected()
                val error = if (reason == ConnectionObserver.REASON_LINK_LOSS) "Connection lost" else null
                set(ConnectionState.Disconnected, error)
            }
        }
    }

    private fun set(state: ConnectionState, error: String? = null) {
        _status.update {
            it.copy(
                connection = state,
                error = if (state == ConnectionState.Connected) null else error ?: it.error,
            )
        }
    }

    override suspend fun connect(address: String, name: String?): Boolean {
        val adapter = adapter
        if (adapter == null || !adapter.isEnabled) {
            _status.update { it.copy(connection = ConnectionState.Disconnected, address = address, error = "Bluetooth is off") }
            return false
        }
        val device = try {
            adapter.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            _status.update { it.copy(error = "Invalid address $address") }
            return false
        }
        _status.update { it.copy(address = address, name = device.name ?: name ?: it.name) }
        watchPairing()
        pairOnConnect = asksForPairing(device.name ?: name)
        // The sensor is only ready once paired, so leave time to answer the dialog.
        val pairing = pairOnConnect && device.bondState != BluetoothDevice.BOND_BONDED
        return try {
            manager.connect(device)
                .retry(2, 500)
                .useAutoConnect(false)
                .timeout(if (pairing) CONNECT_AND_PAIR_TIMEOUT_MS else CONNECT_TIMEOUT_MS)
                .suspend()
            set(ConnectionState.Connected)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "connect $address failed: $e")
            _status.update { it.copy(connection = ConnectionState.Disconnected, error = errorMessage(e)) }
            false
        }
    }

    override suspend fun disconnect() {
        try {
            manager.disconnect().suspend()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // not connected – nothing to do
        }
        onDisconnected()
        if (watchingPairing.compareAndSet(true, false)) context.unregisterReceiver(pairingReceiver)
        _status.update { it.copy(connection = ConnectionState.Disconnected, pairing = PairingState.Idle) }
    }

    /** Applies Device Information / Battery values read by the manager. */
    internal fun onInfo(model: String? = null, firmware: String? = null, battery: Int? = null) {
        _status.update {
            it.copy(
                model = model ?: it.model,
                firmware = firmware ?: it.firmware,
                batteryPercent = battery ?: it.batteryPercent,
            )
        }
    }

    /** BleManager with common optional services. */
    abstract inner class SensorBleManager : BleManager(context) {
        private var modelChar: BluetoothGattCharacteristic? = null
        private var firmwareChar: BluetoothGattCharacteristic? = null
        private var batteryChar: BluetoothGattCharacteristic? = null

        protected abstract fun findRequired(gatt: BluetoothGatt): Boolean
        protected open fun findOptional(gatt: BluetoothGatt) = Unit
        protected abstract fun initializeSensor()
        protected open fun invalidate() = Unit

        final override fun isRequiredServiceSupported(gatt: BluetoothGatt): Boolean = findRequired(gatt)

        final override fun isOptionalServiceSupported(gatt: BluetoothGatt): Boolean {
            gatt.getService(GattUuids.DEVICE_INFORMATION_SERVICE)?.let { s ->
                modelChar = s.getCharacteristic(GattUuids.MODEL_NUMBER)
                firmwareChar = s.getCharacteristic(GattUuids.FIRMWARE_REVISION)
            }
            batteryChar = gatt.getService(GattUuids.BATTERY_SERVICE)?.getCharacteristic(GattUuids.BATTERY_LEVEL)
            findOptional(gatt)
            return true
        }

        final override fun initialize() {
            initializeSensor()
            modelChar?.let { c -> readCharacteristic(c).with { _, d -> onInfo(model = d.string()) }.enqueue() }
            firmwareChar?.let { c -> readCharacteristic(c).with { _, d -> onInfo(firmware = d.string()) }.enqueue() }
            batteryChar?.let { c ->
                readCharacteristic(c).with { _, d -> onInfo(battery = d.getIntValue(Data.FORMAT_UINT8, 0)) }.enqueue()
            }
        }

        final override fun onServicesInvalidated() {
            modelChar = null
            firmwareChar = null
            batteryChar = null
            invalidate()
        }

        override fun getMinLogPriority(): Int = Log.INFO

        override fun log(priority: Int, message: String) {
            Log.println(priority, TAG, withoutValue(message))
        }

        private fun Data.string(): String? = getStringValue(0)?.trim()?.trimEnd('\u0000')
    }

    companion object {
        private const val TAG = "BleSensor"

        /** The library logs every received payload. Heart rate is health data and must not end up in logcat. */
        internal fun withoutValue(message: String): String = message.substringBefore(", value: ")

        internal fun errorMessage(e: Exception): String = when (e) {
            is BluetoothDisabledException -> "Bluetooth is off"
            is DeviceDisconnectedException -> "Device disconnected"
            is RequestFailedException -> when (e.status) {
                FailCallback.REASON_TIMEOUT -> NOT_REACHABLE
                FailCallback.REASON_DEVICE_NOT_SUPPORTED -> "Device does not offer the expected Bluetooth service"
                FailCallback.REASON_BLUETOOTH_DISABLED -> "Bluetooth is off"
                FailCallback.REASON_CANCELLED -> "Connection cancelled"
                else -> "Connection failed (code ${e.status})"
            }
            else -> e.message ?: e.javaClass.simpleName
        }

        internal fun connectionReasonMessage(reason: Int): String = when (reason) {
            ConnectionObserver.REASON_TIMEOUT -> NOT_REACHABLE
            ConnectionObserver.REASON_NOT_SUPPORTED -> "Device does not offer the expected Bluetooth service"
            ConnectionObserver.REASON_LINK_LOSS -> "Connection lost"
            else -> "Connection failed (reason $reason)"
        }

        private const val NOT_REACHABLE = "Not reachable – is the device awake and nearby?"
        private const val CONNECT_TIMEOUT_MS = 20_000L
        private const val CONNECT_AND_PAIR_TIMEOUT_MS = 45_000L
    }
}
