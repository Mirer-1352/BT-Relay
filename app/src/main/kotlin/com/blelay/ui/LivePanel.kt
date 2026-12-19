package com.blelay.ui

import android.os.SystemClock
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.blelay.BuildConfig
import com.blelay.R
import com.blelay.describe
import com.blelay.diagnostics.*
import com.blelay.protocol.DeviceDiscovery
import com.blelay.protocol.RawAdvertisement
import com.blelay.protocol.GattAccess
import com.blelay.protocol.ClientSelection
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import kotlinx.coroutines.delay


@Composable
internal fun LivePanel(s: Snapshot, source: Boolean, now: Long, open: (Page) -> Unit, probe: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val ad = s.sample
    val ready = if (source) s.remote?.ready == true else s.ready
    if (source && !s.restorable) Block {
        Hint("本机密钥存储暂不可用。若系统回收监听进程，需手动重新启动。")
    }
    if (s.target.isEmpty() && ad == null) {
        Block {
            if (source) {
                Heading("远程接入", if (s.peer == null) "待机" else "已连接")
                Hint(when {
                    s.peer == null -> "模拟端输入本机地址和配对码后，即可远程选择、连接并读写外设。停止监听后本次配对码失效。"
                    s.search.scanning -> "正在根据模拟端的请求扫描附近外设。"
                    else -> "模拟端可随时发起扫描，本机无需确认。"
                })
            } else {
                Heading("中继外设", if (s.peer != null) "已验证" else null)
                Line("应用", ClientSelection(s.client).label)
                Line("系统蓝牙", if (ready) "已接入" else s.module)
                if (!ready) TextButton(onClick = { open(Page.GUIDE) }) { Text("查看模块设置方法") }
                if (s.peer != null) {
                    Button(onClick = { open(Page.REMOTE) }, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
                        Mark(Glyph.Search, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (s.search.picking) "查看扫描列表 · ${s.search.devices.size}" else "扫描监听端附近的设备")
                    }
                    Hint("只将你选中的一台外设接入系统蓝牙。")
                } else Hint("连接成功后可在此发起远程扫描。")
            }
        }
        return
    }
    Block {
        Heading("外设连接", if (s.gattActive) "已连上实物" else if (s.gattPending) "连接中" else null)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Tile(Glyph.Radio)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(ad?.name ?: s.search.name.ifBlank { if (ad != null) "未命名设备" else "等待设备" }, style = MaterialTheme.typography.titleMedium)
                if (s.target.isNotBlank()) Text(s.target, fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
            }
        }
        if (!source && s.physical.isNotEmpty() && s.physical != s.target) Line("实物地址", s.physical)
        if (!source) Line("应用", ClientSelection(s.client).label)
        Line("系统蓝牙", when {
            ready -> "已接入"
            source && s.peer == null -> "等待模拟端"
            source -> "等待模拟端模块"
            else -> s.module
        })
        if (!source && !s.ready) {
            OutlinedButton(onClick = { open(Page.GUIDE) }, modifier = Modifier.fillMaxWidth()) { Text("查看模块设置方法") }
        }
        if (!source && s.peer != null) {
            OutlinedButton(onClick = { open(Page.REMOTE) }, modifier = Modifier.fillMaxWidth()) { Text("更换外设") }
        }
        if (s.client == GattAccess.PROBE && s.physical.isNotEmpty() && s.physical != s.target) {
            Button(onClick = probe, enabled = s.ready && !s.verifying && !s.gattActive && !s.gattPending &&
                now - s.lastAt < 8000, modifier = Modifier.fillMaxWidth()) { Text("打开独立验证") }
        }
    }
    if (s.access > 0) Block {
        Heading("应用数据")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val g = s.stats
            listOf("连接" to g.connections, "读写" to (g.writes + g.reads + g.descriptorWrites),
                "通知" to g.notifications).forEach { (title, value) ->
                Column(Modifier.weight(1f).background(c.surfaceContainer, RoundedCornerShape(13.dp)).padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(value.toString(), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = c.primary)
                    Text(title, style = MaterialTheme.typography.labelMedium, color = c.onSurfaceVariant)
                }
            }
        }
        if (s.gattStatus.isNotBlank()) Line("最新状态", s.gattStatus)
        if (s.lastDataAt > 0) Line("最近收发", ageText(now, s.lastDataAt))
        if (s.stats.failures != 0L) Text("操作失败 ${s.stats.failures} 次，请查看诊断记录。", color = c.error)
        if (!source && s.client.isNotEmpty() && !s.gattActive && !s.gattPending && s.stats.connections > 0)
            Hint("如需再次连接，请等新广播到达后，在目标应用内重连。")
    }
}

@Composable
internal fun TransferPanel(s: Snapshot, now: Long, open: (Page) -> Unit) {
    val source = s.role == Role.A
    val ad = s.sample
    Block {
        Heading("广播传输")
        Line(if (source) "监听端采集" else "模拟端收到", "${s.packets} 帧")
        if (source) Line("模拟端确认", "${s.forwarded} 帧")
        val progress = if (source) s.remote else s.feedback()
        if (progress != null) Line("系统处理", "${progress.accepted} 次")
        if (ad != null && !s.gattActive) Line("最近广播", "${ad.rssi} dBm  ·  ${ageText(now, s.lastAt)}")
        if (s.gattActive) Hint("连接后外设可能停止广播。读写或通知计数增加表示仍在通信。")
        if (s.verifying || s.check.isNotBlank() && s.peer != null) Hint(s.check)
        TextButton(onClick = { open(Page.LOGS) }) { Text("查看诊断记录") }
    }
}

@Composable
fun SearchDialog(onSelect: (DeviceDiscovery.Endpoint) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val nsd = remember { DeviceDiscovery(context.applicationContext) }
    val devices by nsd.devices.collectAsState()
    val error by nsd.error.collectAsState()
    DisposableEffect(Unit) { nsd.search(); onDispose { nsd.close() } }
    AlertDialog(onDismissRequest = onCancel, title = { Text("搜索监听端") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (error.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (devices.isEmpty()) Hint(error.ifEmpty { "正在搜索同一局域网内的监听端。如果长时间未找到，可手动输入监听端显示的地址。" })
                devices.forEach { device ->
                    OutlinedButton(onClick = { onSelect(device) }, modifier = Modifier.fillMaxWidth()) {
                        Text("${device.host}:${device.port}", fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = onCancel) { Text("关闭") } })
}

@Composable
fun LogDialog(state: Snapshot, close: () -> Unit) {
    val lines by RelayLog.lines.collectAsState()
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val report = listOf("BT Relay ${BuildConfig.VERSION_NAME} · Android ${android.os.Build.VERSION.RELEASE}",
        state.describe(), state.message, state.module, state.check)
        .joinToString("\n") { if (BuildConfig.DEBUG) it else Privacy.line(it) }
    AlertDialog(onDismissRequest = close, title = { Text("诊断记录") }, text = {
        SelectionContainer {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Hint(if (BuildConfig.DEBUG) "调试版包含地址和应用标识，分享前请检查。" else
                    "保留最近 400 条事件，常见地址和应用包名已遮挡。此处显示最近 100 条，分享前请检查。")
                Text(report, style = MaterialTheme.typography.bodySmall)
                HorizontalDivider()
                Text(lines.takeLast(100).reversed().joinToString("\n"), style = MaterialTheme.typography.bodySmall)
            }
        }
    }, confirmButton = {
        TextButton(onClick = { clipboard.setText(AnnotatedString(report + "\n" + lines.joinToString("\n"))); copied = true }) {
            Text(if (copied) "已复制" else "复制全部")
        }
        TextButton(onClick = close) { Text("关闭") }
    }, dismissButton = { TextButton(onClick = { RelayLog.clear(); RelayState.last.value = null; SessionHistory(context).clear(); copied = false }) { Text("清空记录和摘要") } })
}
