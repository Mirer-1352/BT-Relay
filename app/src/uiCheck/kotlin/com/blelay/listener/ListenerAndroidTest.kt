package com.blelay.listener

import com.blelay.Fixtures
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanRecord
import android.os.Parcel
import android.bluetooth.le.ScanResult
import android.os.SystemClock
import com.blelay.RelayService
import com.blelay.diagnostics.Role
import com.blelay.protocol.ScanWire
import javax.crypto.KeyGenerator
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** Stand-in AES key avoids depending on the device-only Android Keystore.
 * Uses the production GCM and AtomicFile code. No hardware or network activity. */
@Config(sdk = [35])
@RunWith(RobolectricTestRunner::class)
class ListenerAndroidTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @After fun cleanup() { StartSecret.clear() }

    @Test fun listenerSecretNeverTravelsInServiceIntent() {
        val code = "Hosted9876"
        RelayService.start(app, Role.A, code)
        val call = checkNotNull(shadowOf(app).nextStartedService)
        val data = checkNotNull(call.extras)
        assertFalse(data.toString().contains(code))
        assertEquals(setOf("role", "client", "token"), data.keySet())
        val key = call.getStringExtra("token")
        assertNull(StartSecret.take("wrong"))
        assertArrayEquals(code.toCharArray(), StartSecret.take(key))
        assertNull(StartSecret.take(key))
    }
    @Test fun startHandlesExpireAndCannotBeReusedAfterStop() {
        val first = StartSecret.issue("Changed12345")
        val next = StartSecret.issue("NewSecret987")
        assertNull(StartSecret.take(first))
        SystemClock.sleep(61_000)
        assertNull(StartSecret.take(next))
        val last = StartSecret.issue("Secret12345")
        StartSecret.clear()
        assertNull(StartSecret.take(last))
    }
    @Test fun sealedRecoverySurvivesNewInstanceAndRejectsDifferentPortOrKey() {
        val code = "ExampleRecovery1098"
        val secret = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val original = ListenerLease(app) { secret }
        val blob = original.seal(code.toCharArray(), ScanWire.PORT)
        assertFalse(blob.decodeToString().contains(code))
        assertFalse(blob.contentEquals(original.seal(code.toCharArray(), ScanWire.PORT)))
        original.save(blob)
        val restored = ListenerLease(app) { secret }
        assertArrayEquals(code.toCharArray(), restored.restore(ScanWire.PORT))
        assertTrue(runCatching { restored.restore(18268) }.isFailure)
        assertTrue(runCatching { ListenerLease(app) { KeyGenerator.getInstance("AES").generateKey() }
            .restore(ScanWire.PORT) }.isFailure)
        val path = File(app.noBackupFilesDir, "active-listener-v1.bin")
        assertArrayEquals(blob, path.readBytes())
        original.clear()
        assertFalse(path.exists())
        assertTrue(runCatching { restored.restore(ScanWire.PORT) }.isFailure)
    }

    @Test @Suppress("DEPRECATION")
    fun screenOffDiscoveryUsesNonEmptyFiltersMatchingCommonAdvertisements() {
        val filters = BleScan.discoveryFilters().map { filter ->
            // The system Bluetooth service receives filters through Binder.
            val parcel = Parcel.obtain()
            try {
                filter.writeToParcel(parcel, 0)
                parcel.setDataPosition(0)
                ScanFilter.CREATOR.createFromParcel(parcel)
            } finally { parcel.recycle() }
        }
        assertTrue(filters.isNotEmpty())
        assertTrue(filters.all { it.advertisingDataType > 0 })
        val parse = ScanRecord::class.java.getDeclaredMethod("parseFromBytes", ByteArray::class.java)
        parse.isAccessible = true
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice(Fixtures.mac(8))
        for (payload in listOf(
            byteArrayOf(2,1,6),
            byteArrayOf(6,9) + "Model".toByteArray(),
            byteArrayOf(3,3,0xA1.toByte(),0xF0.toByte()),
            byteArrayOf(4,-1,0x34,0x12,0),
            byteArrayOf(4,0x16,0x1A,0x18,0)
        )) {
            val record = parse.invoke(null, payload) as ScanRecord
            val sample = ScanResult(device, record, -60, 0)
            assertEquals(listOf(payload[1].toInt() and 255), filters.filter { it.matches(sample) }
                .map { it.advertisingDataType })
        }
    }
}
