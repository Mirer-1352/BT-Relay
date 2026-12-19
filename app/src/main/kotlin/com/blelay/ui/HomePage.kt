package com.blelay.ui

import android.os.SystemClock
import android.os.PowerManager
import android.content.Intent
import android.provider.Settings
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.blelay.diagnostics.*
import com.blelay.protocol.*
import kotlinx.coroutines.delay

@Composable
internal fun HomePage(
    form: Form, live: Snapshot, last: SessionReport?, saving: Boolean, issue: String,
    code: String, onCode: (String) -> Unit, onRole: (Role) -> Unit, onAddress: (String) -> Unit,
    onPick: (Endpoint) -> Unit, open: (Page) -> Unit, onPrimary: () -> Unit,
    openProbe: () -> Unit, onIssue: () -> Unit
) {
    val c = MaterialTheme.colorScheme
    val context = LocalContext.current
    val source = live.role?.let { it == Role.A } ?: form.source
    val running = live.running
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var ips by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(running) {
        while (running) {
            now = SystemClock.elapsedRealtime()
            delay(1000)
        }
    }
    LaunchedEffect(source, running) {
        while (source) {
            ips = runCatching { DeviceDiscovery.addresses(context) }.getOrDefault(emptyList())
            delay(5000)
        }
    }
    val info = if (!running && !source && form.configured && !form.client.active)
        HomeStatus(Stage.SETUP, "选择应用", "选定使用蓝牙的应用，再填配对码。")
    else homeStatus(live, source, form.configured, now)
    val heroLabel = when {
        running -> "${live.role?.title}  ·  ${period(now - live.startedAt)}"
        source -> "监听端  ·  本机"
        else -> "模拟端  ·  本机"
    }
    val meta = if (running && live.peer != null) {
        listOfNotNull(live.peer, live.latency?.let { "往返 $it ms" }).joinToString("   ·   ")
    } else null
    val first: @Composable () -> Unit = {
        if (!running) Options(listOf("监听端", "模拟端"), if (source) 0 else 1) {
            if (!saving) onRole(if (it == 0) Role.A else Role.B)
        }
        StatusHero(info, heroLabel, meta)
    }
    val actions: @Composable () -> Unit = {
        when {
            running -> LivePanel(live, source, now, open, openProbe)
            source -> ListenerSetup(code, onCode)
            else -> ControllerBlock(form, code, onCode, onAddress, onPick, open)
        }
    }
    val support: @Composable () -> Unit = {
        if (source) {
            AddressBlock(ips, form.port)
            BackgroundBlock()
        }
        if (running) {
            if (live.target.isNotBlank() || live.sample != null) TransferPanel(live, now, open)
        } else {
            if (!source && form.recent.isEmpty()) Block {
                Heading("首次接入")
                Hint("在模拟端用 LSPosed 启用 BT Relay，作用域只选系统蓝牙。监听端无需模块。")
                TextButton(onClick = { open(Page.GUIDE) }) { Text("查看设置方法") }
            }
            if (last != null) Receipt(last)
        }
    }
    val label = when {
        running && source -> "停止监听"
        running -> "断开连接"
        !form.configured -> "搜索监听端"
        source -> "开始监听"
        !form.client.active -> "选择目标应用"
        else -> "连接监听端"
    }
    BoxWithConstraints(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        val wide = maxWidth >= 760.dp && maxWidth.value / LocalDensity.current.fontScale >= 548f
        val space = if (wide) 22.dp else 16.dp
        val gap = Arrangement.spacedBy(if (wide) 16.dp else 12.dp)
        val scroll = rememberScrollState()
        val right = rememberScrollState()
        LaunchedEffect(source, running) { scroll.scrollTo(0); right.scrollTo(0) }
        Column(Modifier.widthIn(max = if (wide) 1110.dp else 610.dp).fillMaxSize().padding(horizontal = space)) {
            Header({ open(Page.GUIDE) }, { open(Page.TOOLS) })
            Spacer(Modifier.height(if (wide) 12.dp else 6.dp))
            if (wide) {
                Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(space)) {
                    Column(Modifier.weight(1f).verticalScroll(scroll).padding(bottom = 14.dp), verticalArrangement = gap) {
                        first()
                        support()
                    }
                    Column(Modifier.weight(1.12f).verticalScroll(right).padding(bottom = 14.dp), verticalArrangement = gap) { actions() }
                }
            } else {
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).padding(bottom = 14.dp), verticalArrangement = gap) {
                    first()
                    actions()
                    support()
                }
            }
            if (issue.isNotEmpty()) {
                val actionable = issue.contains("权限") || issue.contains("允许") || issue.contains("定位开关")
                Row(Modifier.fillMaxWidth().background(c.errorContainer, RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(issue, Modifier.weight(1f), color = c.onErrorContainer, style = MaterialTheme.typography.bodySmall,
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                    if (actionable) TextButton(onClick = onIssue) { Text("去设置") }
                }
            }
            Box(Modifier.fillMaxWidth().padding(top = 9.dp, bottom = 12.dp),
                contentAlignment = if (wide) Alignment.CenterEnd else Alignment.Center) {
                Button(enabled = !saving, onClick = onPrimary,
                    modifier = Modifier.fillMaxWidth(if (wide) .52f else 1f).heightIn(min = 55.dp),
                    shape = RoundedCornerShape(17.dp),
                    colors = if (running) ButtonDefaults.buttonColors(containerColor = c.errorContainer,
                        contentColor = c.onErrorContainer) else ButtonDefaults.buttonColors()) {
                    if (saving) CircularProgressIndicator(Modifier.size(19.dp), strokeWidth = 2.dp)
                    else Mark(when { running -> Glyph.Stop; !form.configured -> Glyph.Search; !source && !form.client.active -> Glyph.Phone; else -> Glyph.Run })
                    Spacer(Modifier.width(9.dp))
                    Text(if (saving) "请稍候" else label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun CodeField(code: String, change: (String) -> Unit, source: Boolean) {
    var revealed by remember(source) { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    OutlinedTextField(
        value = code, onValueChange = { if (it.length <= Pairing.MAX && it.all(Pairing::accepted)) change(it) },
        modifier = Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(if (source) "设置配对码" else "配对码") },
        placeholder = { Text(if (source) "8–32 位，支持字母和数字" else "输入监听端设置的配对码") },
        visualTransformation = if (revealed) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { keyboard?.hide() }),
        shape = RoundedCornerShape(14.dp),
        trailingIcon = {
            TextButton(onClick = { revealed = !revealed }) { Text(if (revealed) "隐藏" else "显示") }
        }
    )
    if (source) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Hint("8–32 位数字、字母或半角符号", Modifier.weight(1f))
        TextButton(onClick = { change(Pairing.random()); revealed = true }) {
            Mark(Glyph.Refresh, Modifier.size(17.dp))
            Spacer(Modifier.width(5.dp))
            Text("随机生成")
        }
    }
}

@Composable
private fun ListenerSetup(code: String, change: (String) -> Unit) {
    Block {
        Heading("远程接入")
        CodeField(code, change, true)
        Hint("请记下配对码。持码的模拟端可以扫描、选择并读写附近的蓝牙外设，无需本机再次确认。")
    }
}

@Composable
private fun BackgroundBlock() {
    val context = LocalContext.current
    val focused = LocalWindowInfo.current.isWindowFocused
    val ignored = remember(focused) {
        runCatching { context.getSystemService(PowerManager::class.java)
            .isIgnoringBatteryOptimizations(context.packageName) }.getOrDefault(false)
    }
    Block {
        Heading("后台运行", if (ignored) "已允许后台用电" else "按需唤醒")
        Hint("空闲时只等待网络连接。系统深度休眠可能暂停联网，长期使用建议为 BT Relay 允许后台运行并接通电源。")
        TextButton(onClick = {
            runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                .onFailure { context.toast("请在应用详情的电量设置中允许后台运行") }
        }) { Text("打开电池优化设置") }
    }
}

@Composable
private fun ControllerBlock(form: Form, code: String, onCode: (String) -> Unit, change: (String) -> Unit, pick: (Endpoint) -> Unit, open: (Page) -> Unit) {
    val c = MaterialTheme.colorScheme
    Block {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("连接地址", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { open(Page.SEARCH) }) {
                Mark(Glyph.Search, Modifier.size(17.dp))
                Spacer(Modifier.width(6.dp))
                Text("局域网搜索")
            }
        }
        OutlinedTextField(form.address, change, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("IPv4 地址") }, placeholder = { Text("局域网或 Tailscale 地址") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
            shape = RoundedCornerShape(14.dp),
            trailingIcon = if (form.address.isNotEmpty()) { { Tool(Glyph.Cross, "清空地址") { change("") } } } else null)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Hint("可粘贴地址和端口", Modifier.weight(1f))
            TextButton(onClick = { open(Page.PORT) }) { Text("端口 ${Endpoint.parse(form.address, form.port)?.port ?: form.port}") }
        }
        CodeField(code, onCode, false)
        val others = form.recent - listOfNotNull(Endpoint.parse(form.address, form.port)).toSet()
        if (others.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            others.forEach { item ->
                AssistChip(onClick = { pick(item) }, label = { Text(item.text) }, leadingIcon = { Mark(Glyph.History, Modifier.size(16.dp)) })
            }
        }
    }
    Block {
        Heading("使用蓝牙的应用")
        Surface(onClick = { open(Page.CLIENT) }, shape = RoundedCornerShape(16.dp), color = c.surfaceContainer) {
            Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile(Glyph.Phone)
                Text(form.client.label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Text(if (form.client.active) "更换" else "选择", color = c.primary, style = MaterialTheme.typography.labelLarge)
            }
        }
        Hint(when (form.client.name) {
            "" -> "仅所选应用可通过中继连接外设。"
            GattAccess.PROBE -> "只向独立验证应用提供连接，使用临时地址。"
            else -> "仅该应用与所选外设的连接会经监听端转发。"
        })
    }
}

@Composable
private fun AddressBlock(ips: List<String>, port: Int) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    Block {
        Heading("本机地址", "端口 $port")
        if (ips.isEmpty()) Hint("连接 Wi-Fi 或 Tailscale 后，将在这里显示可用地址。")
        ips.forEach { ip ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Mark(Glyph.Network, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    Text(ip, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyLarge)
                    Text(if (ip.startsWith("100.")) "共享地址 · 请核对 VPN" else "局域网",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Tool(Glyph.Copy, "复制 $ip 和端口") {
                    clipboard.setText(AnnotatedString("$ip:$port"))
                    context.toast("已复制地址和端口")
                }
            }
        }
    }
}

@Composable
private fun Receipt(value: SessionReport) {
    Block {
        Heading("上次中继", period(value.durationMs))
        val s = value.stats
        if (s.connections > 0) {
            Hint("连接 ${s.connections} 次  ·  读写 ${s.reads + s.writes + s.descriptorWrites} 次  ·  收到 ${s.notifications} 条通知")
        } else Hint("${value.role.title}处理 ${value.frames} 帧广播，未建立远程蓝牙连接。")
        if (s.failures > 0) Text("${s.failures} 次操作失败", color = MaterialTheme.colorScheme.error)
    }
}
