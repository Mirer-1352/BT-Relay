package com.blelay.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.provider.Settings as SystemSettings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import com.blelay.BleRelayApp
import com.blelay.RelayService
import com.blelay.diagnostics.*
import com.blelay.listener.Permissions
import com.blelay.protocol.*
import kotlinx.coroutines.*

internal enum class Page { HOME, GUIDE, TOOLS, REMOTE, SEARCH, CLIENT, PORT, LOGS, FORGET, SWITCH, LICENSES }
internal enum class Action { START, VERIFY, SEARCH }
internal data class Form(
    val role: Role, val address: String, val port: Int,
    val client: ClientSelection, val recent: List<Endpoint>
) {
    val source get() = role == Role.A
    val configured get() = source || address.isNotBlank()
}
internal fun Context.toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

@Composable
fun BtRelayScreen() {
    val context = LocalContext.current
    val prefs = remember { (context.applicationContext as BleRelayApp).settings }
    val scope = rememberCoroutineScope()
    val live by RelayState.live.collectAsState()
    val last by RelayState.last.collectAsState()
    var role by rememberSaveable { mutableStateOf(live.role ?: prefs.role) }
    var address by rememberSaveable { mutableStateOf(prefs.address) }
    var port by rememberSaveable { mutableIntStateOf(prefs.port) }
    var pkg by rememberSaveable { mutableStateOf(prefs.client.name) }
    // Do not put the pairing code in a saved-state bundle.
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var pending by rememberSaveable { mutableStateOf<Action?>(null) }
    var page by remember { mutableStateOf(Page.HOME) }
    var saving by remember { mutableStateOf(false) }
    var recent by remember { mutableStateOf(prefs.recent) }
    val source = role == Role.A
    val form = Form(role, address, port, ClientSelection(pkg), recent)
    LaunchedEffect(live.peer, live.role, live.search.selected) {
        recent = prefs.recent
        live.role?.let { role = it; code = "" }
        if ((live.peer == null || live.search.selected.isNotEmpty()) && page == Page.REMOTE) page = Page.HOME
        if (live.peer == null && page == Page.SWITCH) page = Page.HOME
    }

    fun permissions(action: Action) = Permissions.required(
        action == Action.VERIFY || action == Action.START && source
    )
    fun start() {
        if (saving || live.running) return
        if (!source && !form.client.active) { page = Page.CLIENT; return }
        if (!Pairing.valid(code)) { error = "请输入 8–32 位配对码，支持数字、英文字母和半角符号"; return }
        val endpoint = if (source) null else Endpoint.parse(address, port)
        if (!source && endpoint == null) { error = "请输入局域网或 Tailscale 的 IPv4 地址，可附带端口"; return }
        Permissions.issue(context, source)?.let { error = it; return }
        val selected = form
        val secret = code
        val host = endpoint?.host ?: ""
        val number = endpoint?.port ?: selected.port
        if (!source) { address = host; port = number }
        error = ""
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    prefs.configure(selected.role, host, number, selected.client)
                }
                recent = prefs.recent
                RelayService.start(context, selected.role, secret, if (selected.source) "" else selected.client.name)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "无法保存配置，请检查本机存储空间" }
            finally { saving = false }
        }
    }
    fun perform(action: Action) {
        error = ""
        page = Page.HOME
        if (!Permissions.granted(context, permissions(action))) {
            error = if (action == Action.VERIFY || source)
                "请在应用设置中允许附近设备、扫描时的精确位置及局域网访问"
                else "请在应用设置中允许附近设备和局域网访问"
            return
        }
        when (action) {
            Action.SEARCH -> page = Page.SEARCH
            Action.VERIFY -> RelayService.action(context, RelayService.VERIFY)
            Action.START -> start()
        }
    }
    val permissionsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val action = pending
        pending = null
        if (action != null) perform(action)
    }
    fun request(action: Action) {
        if (action == Action.START && !Pairing.valid(code)) {
            error = if (source) "请设置 8–32 位配对码，或点随机生成" else "请填写监听端设置的 8–32 位配对码"
            return
        }
        val needs = permissions(action).toMutableList()
        if (action == Action.START && !Permissions.granted(context, listOf(Manifest.permission.POST_NOTIFICATIONS)))
            needs += Manifest.permission.POST_NOTIFICATIONS
        if (Permissions.granted(context, needs)) perform(action)
        else { pending = action; permissionsLauncher.launch(needs.toTypedArray()) }
    }
    fun beginSearch() {
        if (live.peer == null) return
        RelayService.action(context, RelayService.SEARCH, live.search.round)
        page = Page.REMOTE
    }
    fun open(next: Page) {
        if (saving || pending != null) return
        when (next) {
            Page.SEARCH -> request(Action.SEARCH)
            Page.REMOTE -> when {
                live.search.selected.isNotBlank() -> page = Page.SWITCH
                live.search.picking -> page = Page.REMOTE
                else -> beginSearch()
            }
            else -> page = next
        }
    }
    fun close() { page = Page.HOME }
    fun clearError() {
        error = ""
        if (!live.running) RelayState.live.value = Snapshot()
    }
    fun pick(endpoint: Endpoint) {
        address = endpoint.host
        port = endpoint.port
        clearError()
        close()
    }
    fun openProbe() {
        runCatching {
            context.startActivity(Intent().setClassName(GattAccess.PROBE, GattAccess.PROBE + ".MainActivity")
                .putExtra("address", live.target))
        }.onFailure { context.toast("请先安装 BT Relay 独立验证应用") }
    }

    HomePage(
        form = form, live = live, last = last, saving = saving || pending != null,
        issue = error.ifEmpty { live.error.orEmpty() }, code = code,
        onCode = { code = it; clearError() },
        onRole = { if (role != it) { role = it; code = ""; clearError() } },
        onAddress = { address = it.take(32); clearError() }, onPick = ::pick, open = ::open,
        onPrimary = {
            when {
                live.running -> RelayService.stop(context)
                !form.configured -> request(Action.SEARCH)
                !source && !form.client.active -> open(Page.CLIENT)
                else -> request(Action.START)
            }
        },
        openProbe = ::openProbe,
        onIssue = {
            val intent = if (error.ifEmpty { live.error.orEmpty() }.contains("定位开关"))
                Intent(SystemSettings.ACTION_LOCATION_SOURCE_SETTINGS)
            else Intent(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
            runCatching { context.startActivity(intent) }.onFailure { context.toast("请手动打开系统设置") }
        }
    )

    if (live.takeover != 0) {
        ConfirmDialog("接管监听端？", "另一台模拟端正在使用此监听端。接管会断开原连接并释放外设，你可以重新扫描选择。35 秒内未确认将保留原连接。",
            "确认接管", { RelayService.action(context, RelayService.DECLINE, live.takeover) },
            { RelayService.action(context, RelayService.ACCEPT, live.takeover) })
        return
    }
    when (page) {
        Page.HOME -> Unit
        Page.GUIDE -> GuideDialog(::close)
        Page.LICENSES -> LicenseDialog { page = Page.TOOLS }
        Page.REMOTE -> if (live.peer != null) DevicePickerDialog(live.search,
            choose = { RelayService.action(context, RelayService.CHOOSE, live.search.round, it) },
            pause = { RelayService.action(context, RelayService.PAUSE, live.search.round) },
            refresh = ::beginSearch, onClose = ::close)
        Page.SWITCH -> ConfirmDialog("更换中继外设？", "将断开当前外设，并重新扫描监听端附近的设备。",
            "断开并扫描", ::close, ::beginSearch)
        Page.SEARCH -> SearchDialog({ pick(Endpoint(it.host, it.port)) }, ::close)
        Page.CLIENT -> ClientDialog(form.client, ::close) { pkg = it.name; clearError(); close() }
        Page.PORT -> PortDialog(if (!source) Endpoint.parse(address, port)?.port ?: port else port, ::close) {
            if (!source) address = Endpoint.parse(address, port)?.host ?: address
            port = it
            clearError()
            close()
        }
        Page.TOOLS -> ToolsDialog(form, live, ::open, ::close,
            { pkg = if (form.client.probe) prefs.client.name else GattAccess.PROBE; close() },
            { request(Action.VERIFY) }, { RelayService.action(context, RelayService.WIFI) })
        Page.LOGS -> LogDialog(live, ::close)
        Page.FORGET -> ConfirmDialog("清除最近地址？", "清除本机保存的监听端地址和历史记录。", "清除", ::close) {
            close()
            saving = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { prefs.forget() }
                    address = ""
                    recent = emptyList()
                    clearError()
                } catch (_: Exception) { error = "未能清除最近地址" }
                finally { saving = false }
            }
        }
    }
}
