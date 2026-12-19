package com.blelay.ui

import com.blelay.diagnostics.*
import com.blelay.protocol.GattAccess
import java.util.Locale

enum class Stage { SETUP, WAITING, ACTION, SCANNING, CONNECTED, ERROR }
data class HomeStatus(val stage: Stage, val title: String, val detail: String)

internal fun period(ms: Long): String {
    val sec = ms.coerceAtLeast(0) / 1000L
    return if (sec >= 3600) String.format(Locale.ROOT, "%02d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60)
    else String.format(Locale.ROOT, "%02d:%02d", sec / 60, sec % 60)
}

internal fun ageText(now: Long, time: Long): String {
    if (time <= 0) return "尚无数据"
    val seconds = ((now - time) / 1000).coerceAtLeast(0)
    return when {
        seconds <= 1 -> "刚刚"
        seconds < 60 -> "$seconds 秒前"
        seconds < 3600 -> "${seconds / 60} 分钟前"
        else -> "${seconds / 3600} 小时前"
    }
}

internal fun homeStatus(s: Snapshot, source: Boolean, configured: Boolean, now: Long): HomeStatus {
    fun status(stage: Stage, title: String, detail: String) = HomeStatus(stage, title, detail)
    if (!s.running) return when {
        source -> status(Stage.SETUP, "准备监听", "把本机放在蓝牙外设旁，设置配对码后开始监听。")
        configured -> status(Stage.SETUP, "准备连接", "填入配对码，连接后选择外设。")
        else -> status(Stage.SETUP, "连接监听端", "搜索局域网或输入监听端地址。")
    }
    val ready = if (source) s.remote?.ready == true else s.ready
    val elapsed = (now - s.startedAt).coerceAtLeast(0L)
    return when {
        source && s.bluetoothOff -> status(Stage.ACTION, "蓝牙已关闭", "仍在监听网络。打开系统蓝牙后即可继续使用。")
        s.peer == null && source && !s.registered -> status(Stage.WAITING, "正在启动", s.message)
        s.peer == null && source -> status(Stage.WAITING, "正在监听", "等待模拟端接入，当前未扫描外设。")
        s.peer == null -> status(Stage.WAITING, "正在连接", s.message)
        s.gattActive -> status(Stage.CONNECTED, "外设已连接",
            if (s.lastDataAt > 0) "最近收发 · ${ageText(now, s.lastDataAt)}" else "等待应用收发数据")
        s.gattPending -> status(Stage.WAITING, "正在连接外设", "等待监听端建立实际蓝牙连接。")
        s.search.issue.isNotEmpty() -> status(Stage.ACTION, "需要检查扫描", s.search.issue)
        s.waitingForSlot || s.search.waiting -> status(Stage.WAITING, "等待系统允许扫描", "近期扫描次数较多，稍后自动继续。")
        s.search.choosing.isNotBlank() -> status(Stage.WAITING, "正在选择外设", "请等待监听端确认。")
        s.search.scanning -> status(Stage.SCANNING, "正在扫描", "已发现 ${if (source) s.found else s.search.devices.size} 台外设")
        s.search.picking -> status(Stage.ACTION, if (source) "扫描已暂停" else "选择中继外设",
            if (source) "等待模拟端选择设备。" else "可从扫描列表中选择，或重新扫描。")
        s.target.isEmpty() && s.sample == null -> if (source) status(Stage.CONNECTED, "模拟端已接入", "等待模拟端发起扫描。")
            else status(Stage.CONNECTED, "配对成功", "现在可扫描监听端附近的设备。")
        s.verifying -> status(Stage.WAITING, "正在核对广播", s.check)
        !ready && elapsed < 5500 -> status(Stage.WAITING, "正在接入系统蓝牙", "网络已连接，正在确认模拟端模块。")
        !ready -> status(Stage.ACTION, "蓝牙模块未就绪", "请检查模拟端的系统蓝牙作用域。")
        s.sample == null -> status(Stage.WAITING, "等待外设广播", "确认外设在监听端附近，且没有被其他设备占用。")
        now - s.lastAt >= 8000 -> status(Stage.ACTION, "广播暂时中断", "上次广播在${ageText(now, s.lastAt)}，正在等待新数据。")
        !source && s.gattStatus.startsWith("GATT 不可用") -> status(Stage.ERROR, "连接功能不可用", s.gattStatus)
        !source && s.sample.eventType and 1 == 0 -> status(Stage.ACTION, "外设暂不可连接", "请等待可连接广播。")
        !source && s.gattStatus.contains("失败") -> status(Stage.ACTION, "未连上外设", s.gattStatus)
        source -> status(Stage.SCANNING, "正在中继广播", "等待模拟端应用发起蓝牙连接。")
        s.client == GattAccess.PROBE -> status(Stage.SCANNING, "临时地址已就绪", "可打开独立验证应用进行连接测试。")
        else -> status(Stage.SCANNING, "可以连接外设", "请到所选应用中搜索并连接下方设备。")
    }
}
