package com.blelay

import com.blelay.diagnostics.Role
import org.junit.Assert.*
import org.junit.Test

class StoredOptionsTest {
    private val options = StoredOptions(Role.B, Fixtures.mac(2), "示例设备", Fixtures.shared(2), 18267, "3B".repeat(32))

    @Test fun firstRunAndConfiguredDeviceRoundTrip() {
        for (saved in listOf(StoredOptions(), options, options.copy(pin = null))) {
            assertEquals(saved, StoredOptions.decode(saved.encode()))
        }
    }
    @Test fun truncationOrTrailingDataCannotClearPairing() {
        val bytes = options.encode()
        for (size in bytes.indices) {
            assertTrue(runCatching { StoredOptions.decode(bytes.copyOf(size)) }.isFailure)
        }
        assertThrows(IllegalArgumentException::class.java) { StoredOptions.decode(bytes + 0) }
    }
    @Test fun invalidPeerOrAddressDenied() {
        for (invalid in listOf(options.copy(pin = ""), options.copy(pin = "xyz"),
            options.copy(address = Fixtures.display()), options.copy(port = 99999), options.copy(mac = "Wrong"))) {
            assertThrows(IllegalArgumentException::class.java) { invalid.encode() }
        }
    }
}
