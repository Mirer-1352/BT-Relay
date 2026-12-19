package com.blelay.ui

import com.blelay.Fixtures
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.activity.ComponentActivity
import android.graphics.Canvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import com.blelay.RelayService
import com.blelay.diagnostics.*
import org.robolectric.Shadows.shadowOf
import com.blelay.protocol.*
import com.blelay.ui.theme.BleRelayTheme
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.*
import java.io.File

/** Desktop rendering of real Compose views with fixtures. Never contacts a
 * physical Android device, opens a Bluetooth connection or joins a network. */
@Config(sdk = [35], qualifiers = "zh-rCN-w390dp-h844dp-normal-port-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
class BtRelayUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val phone = Form(Role.B, "", 18267, ClientSelection.None, emptyList())
    private val pad = phone.copy(role = Role.A)
    private val mac = Fixtures.mac(8)
    private val item = RemoteDevice(mac, "Demo Sensor", -48, true, listOf("180A", "180F", "181C"))
    private val listing = RemoteSession(round = 1, devices = listOf(item,
        RemoteDevice(Fixtures.mac(14), "Demo Beacon", -62, true, listOf("181A")),
        RemoteDevice(Fixtures.mac(15), "未命名外设", -77, false, emptyList())))
    private fun connected(role: Role): Snapshot {
        val now = SystemClock.elapsedRealtime()
        val ad = ScanSample(mac, 0, item.name, byteArrayOf(2,1,6), -48, 17, 1,0,255,127,0)
        return Snapshot(role = role, startedAt = now - 85300, peer = if (role == Role.B) Fixtures.display() else Fixtures.display(2),
            target = mac, sample = ad, lastAt = now - 71000, packets = 62, forwarded = 61, system = 61,
            ready = true, access = 2, client = if (role == Role.B) Fixtures.exampleApp else "",
            physical = mac, gattStatus = "写特征 · 成功", gattActive = true, lastDataAt = now,
            remote = ScanWire.Progress(true,61,0,0), stats = GattStats(1, 0, 1, 5, 79, 0))
    }
    private fun draw(form: Form, live: Snapshot = Snapshot(), dark: Boolean = false, scale: Float = 1f,
                     primary: () -> Unit = {}) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                BleRelayTheme(dark) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        HomePage(form, live, null, false, "", "", {}, {}, {}, {}, {}, primary, {}, {})
                    }
                }
            }
        }
    }
    private fun shot(name: String, dialog: Boolean = false) {
        compose.waitForIdle()
        val bitmap = compose.runOnIdle {
            val window = if (dialog) org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView
                else compose.activity.window.decorView
            Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888).also {
                window.draw(Canvas(it))
            }
        }
        val directory = File(System.getProperty("btrelay.snapshots")!!)
        directory.mkdirs()
        assertTrue(bitmap.width > 300 && bitmap.height > 300)
        File(directory, "$name.png").outputStream().use {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
    @Test fun phoneSetup() {
        draw(phone)
        compose.onNodeWithText("搜索监听端").assertIsDisplayed()
        compose.onNodeWithText("未选择应用").assertExists()
        compose.onNodeWithText("BT Relay").assertIsDisplayed()
        shot("phone-setup")
    }
    @Test fun connectedPhoneStopIsAlwaysVisible() {
        var stops = 0
        draw(phone, connected(Role.B)) { stops++ }
        compose.onNodeWithText("外设已连接").assertIsDisplayed()
        compose.onNodeWithText("79").assertExists()
        shot("phone-live")
        compose.onNodeWithText("断开连接").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, stops) }
    }
    @Test @Config(qualifiers = "zh-rCN-w1152dp-h768dp-large-land-xhdpi")
    fun tabletSetup() {
        draw(pad)
        compose.onNodeWithText("开始监听").assertIsDisplayed()
        compose.onNodeWithText("本机地址").assertIsDisplayed()
        compose.onNodeWithText("只读").assertDoesNotExist()
        compose.onNodeWithText("随机生成").assertIsDisplayed()
        shot("tablet-setup")
    }
    @Test @Config(qualifiers = "zh-rCN-w1152dp-h768dp-large-land-xhdpi")
    fun tabletActive() {
        draw(pad, connected(Role.A), dark = true)
        compose.onNodeWithText("停止监听").assertIsDisplayed()
        compose.onNodeWithText("已连上实物").assertIsDisplayed()
        shot("tablet-live-dark")
    }
    @Test @Config(qualifiers = "zh-rCN-w320dp-h610dp-normal-port-xhdpi")
    fun largeFontNoHiddenStop() {
        draw(phone, connected(Role.B), dark = true, scale = 1.5f)
        compose.onNodeWithText("断开连接").assertIsDisplayed()
        shot("narrow-dark")
    }

    @Test fun manualCodeIsRequiredAndRoleSwitchDoesNotCarryItOver() {
        compose.setContent { BleRelayTheme { BtRelayScreen() } }
        compose.onNodeWithText("开始监听").performClick()
        compose.onNodeWithText("请设置 8–32 位配对码，或点随机生成").assertIsDisplayed()
        compose.onNodeWithText("随机生成").performScrollTo().performClick()
        compose.onNodeWithText("隐藏").assertExists()
        compose.onNodeWithText("模拟端").performScrollTo().performClick()
        compose.onNodeWithText("搜索监听端").assertIsDisplayed()
        compose.onNodeWithText("IPv4 地址").performTextInput("${Fixtures.shared()}:18100")
        compose.onNodeWithText("端口 18100").assertExists()
        compose.onNodeWithText("选择目标应用").performClick()
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(Fixtures.exampleApp)
        compose.onNodeWithText("使用手填包名").performClick()
        compose.onNodeWithText(Fixtures.exampleApp).assertExists()
        compose.onNodeWithText("连接监听端").performClick()
        compose.onNodeWithText("请填写监听端设置的 8–32 位配对码").assertIsDisplayed()
        assertFalse(RelayState.live.value.running)
    }
    @Test fun normalUseHasNoLegacyModes() {
        compose.setContent { BleRelayTheme { BtRelayScreen() } }
        compose.onNodeWithText("监听端").assertIsSelected()
        compose.onNodeWithText("仅扫描").assertDoesNotExist()
        compose.onNodeWithText("读写").assertDoesNotExist()
        compose.onNodeWithText("手动输入地址").assertDoesNotExist()
        compose.onNodeWithText("模拟端").performClick()
        compose.onNodeWithText("选择").performScrollTo().performClick()
        compose.onNodeWithText("仅扫描").assertDoesNotExist()
        compose.onNodeWithText("选择使用蓝牙的应用").assertIsDisplayed()
        compose.onNodeWithText(Fixtures.exampleApp).assertDoesNotExist()
        compose.onNodeWithContentDescription("关闭").performClick()
        compose.onNodeWithContentDescription("使用指南").performClick()
        compose.onNodeWithText("3  连接监听端").assertExists()
        compose.onNodeWithContentDescription("关闭").performClick()
        assertFalse(RelayState.live.value.running)
    }
    @Test fun takeoverNeedsAnExplicitSimulatorDecisionAndUsesTheRightSession() {
        val app = shadowOf(compose.activity.application)
        try {
            RelayState.live.value = Snapshot(role = Role.B, takeover = 29)
            compose.setContent { BleRelayTheme { BtRelayScreen() } }
            compose.onNodeWithText("接管监听端？").assertIsDisplayed()
            assertNull(app.nextStartedService)
            compose.onNodeWithText("取消").performClick()
            val cancel = checkNotNull(app.nextStartedService)
            assertEquals(RelayService.DECLINE, cancel.action)
            assertEquals(29, cancel.getIntExtra("round", -1))
            compose.runOnIdle { RelayState.live.value = Snapshot(role = Role.B, takeover = 30) }
            compose.onNodeWithText("确认接管").performClick()
            val accept = checkNotNull(app.nextStartedService)
            assertEquals(RelayService.ACCEPT, accept.action)
            assertEquals(30, accept.getIntExtra("round", -1))
            compose.runOnIdle { RelayState.live.value = Snapshot(role = Role.B) }
            compose.onNodeWithText("确认接管").assertDoesNotExist()
        } finally { RelayState.live.value = Snapshot() }
    }

    @Test fun licensesAndNoticesAreReadableOffline() {
        compose.setContent { BleRelayTheme { LicenseDialog {} } }
        fun loaded(value: String) {
            compose.waitUntil(8_000) {
                compose.onAllNodesWithText(value, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
        }
        loaded("GNU GENERAL PUBLIC LICENSE")
        compose.onNodeWithText("Apache-2.0").performClick()
        loaded("Apache License")
        compose.onNodeWithText("声明").performClick()
        loaded("GPL-3.0-only")
    }

    @Test fun pairedPhoneHasRemoteSearchWithoutSelectedTarget() {
        draw(phone, Snapshot(role = Role.B, peer = Fixtures.display(), ready = true, access = 2,
            client = Fixtures.exampleApp, startedAt = SystemClock.elapsedRealtime() - 5400))
        compose.onNodeWithText("配对成功").assertExists()
        compose.onNodeWithText("扫描监听端附近的设备").assertIsDisplayed()
        compose.onNodeWithText("断开连接").assertIsDisplayed()
        shot("phone-paired")
    }
    @Test fun remoteResultsFilterAndReturnOnlyTheTappedMac() {
        var chosen = ""
        compose.setContent { BleRelayTheme { DevicePickerDialog(listing, { chosen = it }, {}, {}, {}) } }
        compose.onNodeWithText("Demo Sensor").assertIsDisplayed()
        compose.onNodeWithText("Demo Beacon").assertExists()
        shot("remote-list", dialog = true)
        compose.onNode(hasSetTextAction()).performTextInput("181c")
        compose.onNodeWithText("Demo Beacon").assertDoesNotExist()
        compose.onNodeWithText("Demo Sensor").performClick()
        compose.runOnIdle { assertEquals(mac, chosen) }
    }
    @Test fun pausedSearchShowsResultsAndRefreshDoesNotSelect() {
        var pause = 0
        var refresh = 0
        var selected = false
        compose.setContent {
            var scanning by remember { mutableStateOf(true) }
            BleRelayTheme { DevicePickerDialog(listing.copy(scanning = scanning),
                { selected = true }, { pause++; scanning = false }, { refresh++; scanning = true }, {}) }
        }
        compose.onNodeWithText("暂停扫描").performClick()
        compose.onNodeWithText("Demo Sensor").assertExists()
        compose.onNodeWithText("重新扫描").performClick()
        compose.runOnIdle { assertEquals(1, pause); assertEquals(1, refresh); assertFalse(selected) }
    }
    @Test fun standbyShowsNoApprovalOrScanActions() {
        draw(pad, Snapshot(role = Role.A, registered = true, startedAt = SystemClock.elapsedRealtime()))
        compose.onNodeWithText("正在监听").assertIsDisplayed()
        compose.onNodeWithText("停止监听").assertIsDisplayed()
        compose.onNodeWithText("扫描附近的设备").assertDoesNotExist()
        compose.onNodeWithText("一致，配对").assertDoesNotExist()
        compose.onNodeWithText("打开电池优化设置").performScrollTo().assertIsDisplayed()
    }
}
