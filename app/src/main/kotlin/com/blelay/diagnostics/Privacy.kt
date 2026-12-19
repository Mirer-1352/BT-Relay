package com.blelay.diagnostics

/** Used before writing release diagnostics, including diagnostics from callbacks. */
object Privacy {
    private val address = Regex("(?i)(?:[a-f0-9]{2}:){5}[a-f0-9]{2}")
    private val ipv4 = Regex("""(?<!\d)(?:\d{1,3}\.){3}\d{1,3}(?!\d)""")
    private val pkg = Regex("""(?<![\w.])(?:[a-zA-Z][\w]*\.)+[a-zA-Z][\w]*(?![\w.])""")
    private val control = Regex("""[\p{Cc}\u202A-\u202E\u2066-\u2069]""")
    fun line(raw: String): String {
        val sanitized = control.replace(raw.take(1500), " ")
        val withoutMac = address.replace(sanitized, "蓝牙地址")
        val withoutHost = ipv4.replace(withoutMac, "网络地址")
        return pkg.replace(withoutHost) { "指定应用" }
    }
}
