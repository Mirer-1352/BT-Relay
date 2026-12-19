package com.blelay.protocol

import com.blelay.BuildConfig

/** Both the host APK and the module must agree on this version. */
object BridgeContract {
    const val PACKAGE = "com.android.bluetooth"
    const val ACTION = BuildConfig.APPLICATION_ID + ".SCAN_LINK"
    const val PERMISSION = BuildConfig.APPLICATION_ID + ".permission.SCAN_LINK"
    const val VERSION = 7
    const val HELLO = 1
    const val SAMPLE = 2
    const val SCANNED = 3
    const val DISCOVERED = 4
    const val FAILURE = 5
    const val CLOSE = 6
    const val PING = 7
    const val PONG = 8
    const val DISCOVERY_ERROR = 9
    const val CLEAR = 10
    const val GATT_REQUEST = 11
    const val GATT_RESULT = 12
    const val GATT_STATUS = 13
    const val CLIENT = "localPackage"
    const val ACCESS = "access"
    const val ROUTE = "routeId"
    const val START_NS = "startNs"
    const val END_NS = "endNs"
    const val TOKEN = "session"
    const val BODY = "sample"
    const val REPLY = "receiver"
    const val DETAIL = "detail"
    const val SENT_AT = "elapsed"
    const val MAX_AGE_MS = 2500L
}
