package com.blelay

/** Synthetic test inputs. No local interfaces or installed apps are queried. */
internal object Fixtures {
    const val exampleApp = "org.example.client"
    fun ipv4(a: Int, b: Int, c: Int, d: Int) = listOf(a, b, c, d).joinToString(".")
    fun local(index: Int = 1) = ipv4(10, 254, 253, index)
    fun shared(index: Int = 1) = ipv4(100, 64, 0, index)
    // RFC 5737 TEST-NET-1, for display only.
    fun display(index: Int = 1) = ipv4(192, 0, 2, index)
    fun mac(n: Int): String {
        require(n in 0..65535)
        return "C6:00:00:00:%02X:%02X".format(java.util.Locale.ROOT, n / 256, n % 256)
    }
}
