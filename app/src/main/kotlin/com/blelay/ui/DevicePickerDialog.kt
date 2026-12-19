package com.blelay.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.blelay.protocol.RemoteSession

/** Remote results arrive over the paired socket. Opening the picker never
 * starts a local Android BLE scan on the simulator. */
@Composable
internal fun DevicePickerDialog(
    search: RemoteSession, choose: (String) -> Unit, pause: () -> Unit,
    refresh: () -> Unit, onClose: () -> Unit
) {
    val c = MaterialTheme.colorScheme
    var filter by rememberSaveable { mutableStateOf("") }
    val matches = remember(search.devices, filter) { search.devices.filter { it.matches(filter) } }
    val selecting = search.choosing.isNotEmpty()
    val scroll = rememberLazyListState()
    LaunchedEffect(filter, search.round) { scroll.scrollToItem(0) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 584.dp).fillMaxWidth(.94f).fillMaxHeight(.9f),
            shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("远程扫描", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold)
                    Tool(Glyph.Cross, "关闭列表", onClose)
                }
                Hint(when {
                    selecting -> "正在切换到所选设备…"
                    search.waiting -> "等待系统允许扫描 · 稍后自动继续"
                    search.scanning -> "正在扫描监听端附近的设备 · 已发现 ${search.devices.size} 台"
                    else -> "监听端附近 · 共 ${search.devices.size} 台，点选一台开始中继"
                })
                if (search.scanning || selecting) LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedTextField(filter, { filter = it.take(100) }, Modifier.fillMaxWidth(),
                    placeholder = { Text("名称、MAC 或服务 UUID") }, singleLine = true,
                    leadingIcon = { Mark(Glyph.Search, Modifier.size(20.dp)) },
                    trailingIcon = if (filter.isNotEmpty()) { { Tool(Glyph.Cross, "清空筛选") { filter = "" } } } else null,
                    shape = MaterialTheme.shapes.medium)
                if (search.issue.isNotBlank()) Text(search.issue, color = c.error, style = MaterialTheme.typography.bodyMedium)
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll, verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    if (matches.isEmpty()) item {
                        Hint(when {
                            search.waiting -> "监听端近期扫描较频繁，等待时间不计入扫描时长。"
                            filter.isNotBlank() -> "没有符合条件的外设，请检查筛选内容。"
                            search.scanning -> "请确保外设在监听端附近，并处于广播状态。"
                            else -> "未收到外设广播。请检查监听端蓝牙与定位权限，或重新扫描。"
                        })
                    }
                    items(matches, key = { it.mac }) { device ->
                        Surface(onClick = { choose(device.mac) }, enabled = !selecting,
                            modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
                            color = if (device.mac == search.choosing) c.primaryContainer else c.surfaceContainer) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(device.name.ifEmpty { "未命名外设" }, Modifier.weight(1f).padding(end = 6.dp),
                                        style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text("${device.rssi} dBm", style = MaterialTheme.typography.labelMedium, color = c.primary)
                                }
                                Text(device.mac, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
                                if (device.services.isNotEmpty()) Text(device.services.joinToString(" · "),
                                    color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (!device.connectable) Hint("尚未收到可连接广播")
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onClose) { Text("返回") }
                    FilledTonalButton(onClick = if (search.scanning) pause else refresh, enabled = !selecting) {
                        Text(if (search.scanning) "暂停扫描" else "重新扫描")
                    }
                }
            }
        }
    }
}
