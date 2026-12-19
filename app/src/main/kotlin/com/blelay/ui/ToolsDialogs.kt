package com.blelay.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.blelay.BuildConfig
import com.blelay.diagnostics.*
import com.blelay.protocol.*
import kotlinx.coroutines.*

@Composable
internal fun ConfirmDialog(title: String, detail: String, action: String, cancel: () -> Unit, yes: () -> Unit) {
    AlertDialog(onDismissRequest = cancel, title = { Text(title) },
        text = { Text(detail, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { Button(onClick = yes) { Text(action) } },
        dismissButton = { TextButton(onClick = cancel) { Text("取消") } })
}

@Composable
private fun Panel(title: String, close: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 556.dp).fillMaxWidth(.94f).fillMaxHeight(.88f),
            shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    Tool(Glyph.Cross, "关闭", close)
                }
                body()
            }
        }
    }
}

@Composable
internal fun ToolsDialog(
    form: Form, live: Snapshot, open: (Page) -> Unit, close: () -> Unit, isolate: () -> Unit,
    verify: () -> Unit, wifi: () -> Unit
) {
    val source = live.role?.let { it == Role.A } ?: form.source
    val c = MaterialTheme.colorScheme
    Panel("设置与诊断", close) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Heading("连接设置", if (source) "监听端" else "模拟端")
            PickRow(Glyph.Network, "通信端口  ${form.port}",
                if (live.running) "停止后可以修改" else "两端使用相同的端口", enabled = !live.running) { open(Page.PORT) }
            if (!source && form.recent.isNotEmpty()) PickRow(Glyph.History, "清除最近地址",
                if (live.running) "断开后可以清除" else "清除监听端地址历史", enabled = !live.running) { open(Page.FORGET) }
            if (live.running) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("低延迟 Wi-Fi")
                        Hint("亮屏且应用在前台时有效，可能增加耗电。本次停止后释放。")
                    }
                    Switch(live.fastWifi, { wifi() })
                }
            }
            HorizontalDivider()
            Heading("诊断")
            PickRow(Glyph.History, "诊断记录", "查看连接过程，复制排障信息") { open(Page.LOGS) }
            if (!live.running) {
                if (!source) PickRow(Glyph.Radio, if (form.client.probe) "退出隔离验证" else "隔离验证",
                    "使用临时地址和独立验证应用，排除本机直连", selected = form.client.probe, click = isolate)
            } else {
                if (!source) {
                    val enabled = live.verifying || (live.ready && live.sample != null && live.peer != null &&
                        !live.gattPending && !live.gattActive)
                    PickRow(Glyph.Search, if (live.verifying) "停止扫描验证" else "验证系统扫描",
                        if (!enabled) "需先收到广播，并断开应用与外设的连接" else "暂停投递 4 秒，区分本机直收与中继",
                        enabled = enabled, click = verify)
                    live.direct?.let { Line("本机直收", "$it 帧") }
                    if (live.ready) Line("系统接入", live.module)
                    if (live.discoveryError != null) Hint("系统设置页未能记录设备，普通 BLE 扫描仍可用。")
                }
                live.sample?.let { sample ->
                    Line("广播类型", if (sample.eventType and 16 == 0) "扩展" else "传统")
                    Line("广播长度", "${sample.raw.size} 字节")
                    Line("可连接", if (sample.eventType and 1 == 0) "否" else "是")
                    val uuids = RawAdvertisement.services(sample.raw)
                    if (uuids.isNotEmpty()) Line("广播服务", uuids.joinToString(" · ") { RawAdvertisement.short(it) })
                    SelectionContainer {
                        Text(RawAdvertisement.hex(sample.raw), style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace, color = c.onSurfaceVariant)
                    }
                }
            }
            HorizontalDivider()
            PickRow(Glyph.Help, "使用指南") { open(Page.GUIDE) }
            PickRow(Glyph.Help, "开源与许可", "GPL-3.0 · 查看协议与项目源码") { open(Page.LICENSES) }
            Hint("BT Relay ${BuildConfig.VERSION_NAME}  ·  ${if (BuildConfig.DEBUG) "调试版" else "正式版"}")
            Hint("${BuildConfig.APPLICATION_ID}  ·  Android ${android.os.Build.VERSION.RELEASE}")
        }
    }
}

@Composable
internal fun LicenseDialog(close: () -> Unit) {
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    val names = listOf("LICENSE", "Apache-2.0.txt", "NOTICE")
    var index by rememberSaveable { mutableIntStateOf(0) }
    val license by produceState("", index) {
        value = ""
        value = withContext(Dispatchers.IO) {
            runCatching { context.assets.open(names[index]).bufferedReader().use { it.readText() } }
                .getOrDefault("无法读取本地文件，请从项目仓库查看许可证。")
        }
    }
    Panel("开源与许可", close) {
        Hint("BT Relay · © 2026 Mirer-1352 及项目贡献者")
        TextButton(onClick = {
            runCatching { uri.openUri("https://github.com/Mirer-1352/BT-Relay") }
                .onFailure { context.toast("请在浏览器中打开 GitHub 项目主页") }
        }) { Text("在 GitHub 查看源码") }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("GPL-3.0", "Apache-2.0", "声明").forEachIndexed { i, label ->
                FilterChip(selected = index == i, onClick = { index = i }, label = { Text(label) })
            }
        }
        key(index) {
            SelectionContainer(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Text(license, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
internal fun GuideDialog(close: () -> Unit) {
    Panel("使用指南", close) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Heading("1  在外设旁开始监听")
            Hint("支持 BLE 的普通 Android 15 及以上设备即可。开启蓝牙和定位，允许附近设备、扫描所需的精确位置、局域网访问及通知。选择「监听端」，设置 8–32 位配对码，记下配对码后点「开始监听」。")
            Hint("接入后可读写附近的外设，写入可能改变设备状态。不要把配对码透露给不信任的人。更换配对码请先停止监听。")
            Heading("2  为模拟端加载模块")
            Hint("在模拟端的 LSPosed 启用 BT Relay，作用域只选系统「蓝牙」com.android.bluetooth。只启用正在使用的版本。首次安装或更新后需让蓝牙进程重新加载，建议空闲时重启模拟端。")
            Hint("无需给目标应用、监听端或系统设置勾选模块。两端都需更新到同一版本。")
            Heading("3  连接监听端")
            Hint("模拟端可搜索局域网，也可输入监听端的 IPv4 地址和端口。远程使用请手填监听端的 Tailscale 地址，无需映射公网端口。选择要使用蓝牙的应用，填入配对码后连接。监听端无需点击确认。已有连接时，新模拟端可确认接管，原模拟端会断开。")
            Heading("4  扫描并选择一台外设")
            Hint("模拟端点「扫描监听端附近的设备」，按名称、地址或服务 UUID 搜索。点选目标，等显示「可以连接外设」后再去目标应用中搜索连接。如已通过本机蓝牙直连，请在目标应用中断开。系统设置可能隐藏部分 BLE 外设。")
            Hint("两端的连接、读写或通知计数增加，说明正在中继。需要切换时在模拟端点「更换外设」。每次仅接入一个模拟端和一台外设。")
            Heading("待机、断线与停用")
            Hint("监听端空闲时不扫描。系统可能限制熄屏联网，建议允许后台用电并接通电源。系统回收进程后会尝试恢复监听，手动停止、强行停止或重启设备后需重新开启。")
            Hint("网络恢复后会重新扫描并寻找同一地址。原有蓝牙操作不会重放，请在目标应用重新连接。断开模拟端后，监听端仍会等待下一台设备。停止监听可撤销本次授权。")
            Heading("数据与权限")
            Hint("BT Relay 不读取定位坐标。配对码不会以明文发送。监听期间在本机加密保存恢复信息，停止监听时清除。在外设附近时，手机上的应用也可能通过本机蓝牙直连。")
        }
    }
}

@Composable
private fun EntryDialog(
    title: String, initial: String, field: String, help: String, valid: (String) -> Boolean,
    onClose: () -> Unit, numeric: Boolean = false, onSelect: (String) -> Unit
) {
    var text by rememberSaveable { mutableStateOf(initial) }
    val accepted = valid(text)
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 460.dp).fillMaxWidth(.92f), shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(text, {
                    if (!numeric || (it.length <= 5 && it.all { c -> c.isDigit() })) text = it.take(22)
                }, Modifier.fillMaxWidth(), label = { Text(field) }, singleLine = true,
                    isError = text.isNotEmpty() && !accepted,
                    keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Ascii))
                Hint(help)
                if (numeric) TextButton(onClick = { text = ScanWire.PORT.toString() }) { Text("恢复默认值") }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onClose) { Text("取消") }
                    Spacer(Modifier.width(10.dp))
                    Button(onClick = { onSelect(text) }, enabled = accepted) { Text(if (numeric) "确定" else "选用") }
                }
            }
        }
    }
}

@Composable
internal fun PortDialog(initial: Int, close: () -> Unit, select: (Int) -> Unit) {
    EntryDialog("通信端口", initial.toString(), "TCP 端口", "范围 1024–65535，两端保持一致",
        { it.toIntOrNull() in 1024..65535 }, close, numeric = true) { select(it.toInt()) }
}

private data class LauncherApp(val name: String, val pkg: String)

@Composable
internal fun ClientDialog(selected: ClientSelection, close: () -> Unit, select: (ClientSelection) -> Unit) {
    val context = LocalContext.current
    var search by rememberSaveable { mutableStateOf("") }
    var list by remember { mutableStateOf<List<LauncherApp>?>(null) }
    LaunchedEffect(context) {
        list = withContext(Dispatchers.IO) {
            runCatching {
                val pm = context.packageManager
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
                    .mapNotNull {
                        val pkg = it.activityInfo.packageName
                        if (!GattAccess.client(pkg) || pkg in setOf(GattAccess.PROBE,
                                BuildConfig.APPLICATION_ID, "com.blelay.debug", "com.blelay")) return@mapNotNull null
                        LauncherApp(it.loadLabel(pm).toString().take(80), pkg)
                    }.distinctBy { it.pkg }.sortedBy { it.name.lowercase() }
            }.getOrDefault(emptyList())
        }
    }
    val q = search.trim()
    val matches = list.orEmpty().filter { it.name.contains(q, true) || it.pkg.contains(q, true) }
    Panel("选择使用蓝牙的应用", close) {
        OutlinedTextField(search, { search = it.take(180) }, Modifier.fillMaxWidth(), singleLine = true,
            placeholder = { Text("应用名或完整包名") }, leadingIcon = { Mark(Glyph.Search) })
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (GattAccess.client(q) && q !in setOf(BuildConfig.APPLICATION_ID, "com.blelay",
                    "com.blelay.debug", GattAccess.PROBE) && matches.none { it.pkg == q }) {
                item { PickRow(Glyph.Edit, "使用手填包名", q) { select(ClientSelection(q)) } }
            }
            if (list == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            else if (matches.isEmpty()) item { Hint("如未列出应用，可输入完整包名。") }
            items(matches, key = { it.pkg }) { item ->
                PickRow(Glyph.Phone, item.name, item.pkg, selected.name == item.pkg) { select(ClientSelection(item.pkg)) }
            }
        }
    }
}
