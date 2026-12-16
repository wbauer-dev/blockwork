package app.blockwork.ble

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LogRedactionTest {

    @Test fun receivedPayloadsAreNotLogged() {
        // Synthetic payload in the format of the BLE library's log messages.
        val message = "Notification received from 00002a37-0000-1000-8000-00805f9b34fb, value: (0x) 00-64"
        assertThat(BleSensorDevice.withoutValue(message))
            .isEqualTo("Notification received from 00002a37-0000-1000-8000-00805f9b34fb")
    }

    @Test fun otherMessagesStayUnchanged() {
        assertThat(BleSensorDevice.withoutValue("Device bonded")).isEqualTo("Device bonded")
    }
}
