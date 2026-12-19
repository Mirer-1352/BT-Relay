package com.blelay.hook

import android.app.AndroidAppHelper
import android.content.*
import android.os.*
import android.util.Log
import com.blelay.BuildConfig
import com.blelay.protocol.BridgeContract as Wire
import com.blelay.protocol.ScanSample
import com.blelay.protocol.GattAccess
import com.blelay.protocol.GattFrame
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Loaded only into the Bluetooth APK. Metadata fallback is limited to the
 * active discovery result. Optional GATT routing is restricted to one app and address.
 */
class HookEntry : IXposedHookLoadPackage {
    override fun handleLoadPackage(p: XC_LoadPackage.LoadPackageParam) {
        if (p.packageName != Wire.PACKAGE || p.processName != Wire.PACKAGE) return
        if (!started.compareAndSet(false, true)) return
        val main = Handler(Looper.getMainLooper())
        fun register(attempt: Int) {
            try {
                val app = AndroidAppHelper.currentApplication()
                if (app == null && attempt < 40) {
                    main.postDelayed({ register(attempt + 1) }, 250)
                    return
                }
                checkNotNull(app)
                val inbox = SystemInbox(app, p.classLoader, main)
                app.registerReceiver(inbox, IntentFilter(Wire.ACTION), Wire.PERMISSION, main, Context.RECEIVER_EXPORTED)
                Log.i(TAG, "系统扫描接收器已注册 v${Wire.VERSION}")
            } catch (t: Throwable) {
                Log.e(TAG, "无法初始化扫描接收器", t)
            }
        }
        main.post { register(0) }
    }

    companion object {
        private val started = AtomicBoolean()
        const val TAG = "BTRelay-System"
    }
}

/** The signature permission, Android-reported sender UID and a session token are all required. */
private class SystemInbox(
    private val app: Context, private val loader: ClassLoader, private val main: Handler
) : BroadcastReceiver() {
    private var session: Session? = null
    private val runtime by lazy { ScanRuntime(loader) }
    private var connector: GattRuntime? = null
    private fun gatt() = connector ?: GattRuntime(app, loader, main,
        { frame -> session?.request(frame) },
        { text, connected -> session?.connection(text, connected) }
    ).also { connector = it }
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Wire.ACTION) return
        try {
            val uid = app.packageManager.getPackageUid(BuildConfig.APPLICATION_ID, 0)
            if (sentFromUid != uid || sentFromPackage != BuildConfig.APPLICATION_ID) {
                Log.w(HookEntry.TAG, "拒绝未验证的扫描请求")
                return
            }
            val destination = intent.getParcelableExtra(Wire.REPLY, Messenger::class.java) ?: return
            val token = intent.getStringExtra(Wire.TOKEN)?.takeIf { it.length == 36 } ?: return
            val current = session
            if (current != null && current.token == token && current.destination.binder == destination.binder) {
                current.hello()
                return
            }
            session?.finish()
            session = Session(uid, destination, token).also { it.watch() }
            session?.hello()
        } catch (t: Throwable) { Log.e(HookEntry.TAG, "系统握手失败", t) }
    }

    private inner class Session(
        val uid: Int, val destination: Messenger, val token: String
    ) {
        @Volatile var active = true
        @Volatile private var generation = 0
        private var lastFrame = 0L
        private var routeId = 0
        private var unavailable = false
        private var lastDiscovery = 0L
        private var lastSequence = 0
        private val died = IBinder.DeathRecipient { main.post { finish() } }
        private val inbox = Messenger(Handler(main.looper) { message ->
            if (message.sendingUid != uid || !active) return@Handler true
            try {
                if (message.data.getString(Wire.TOKEN) != token) return@Handler true
                when (message.what) {
                    Wire.CLOSE -> finish()
                    Wire.PING -> send(Wire.PONG)
                    Wire.CLEAR -> {
                        generation++
                        lastDiscovery = 0
                        connector?.clear()
                        routeId = 0
                        unavailable = false
                        runtime.clearDiscovery()
                    }
                    Wire.GATT_RESULT -> if (routeId != 0 && message.data.getInt(Wire.ROUTE) == routeId) {
                        val payload = message.data.getByteArray(Wire.BODY) ?: return@Handler true
                        connector?.result(GattFrame.decode(payload, false))
                    }
                    Wire.SAMPLE -> inject(message)
                }
            } catch (t: Throwable) { fault(t) }
            true
        })

        fun request(frame: GattFrame) {
            send(Wire.GATT_REQUEST, body = frame.encode(true))
        }
        fun connection(text: String, connected: Boolean) {
            send(Wire.GATT_STATUS, text, if (connected) 1 else 0)
        }
        fun watch() { destination.binder.linkToDeath(died, 0) }

        fun hello() {
            try {
                runtime.checkReady()
                send(Wire.HELLO, "Android ${Build.VERSION.RELEASE} · ScanController", Wire.VERSION)
            } catch (t: Throwable) { fault(t) }
        }

        fun finish() {
            active = false
            runCatching { destination.binder.unlinkToDeath(died, 0) }
            if (session === this) {
                connector?.clear()
                session = null
                runCatching { runtime.clearDiscovery() }
            }
        }

        private fun inject(msg: Message) {
            val now = SystemClock.elapsedRealtime()
            val sent = msg.data.getLong(Wire.SENT_AT)
            val sequence = msg.arg1
            if (now - sent !in 0..Wire.MAX_AGE_MS || sequence <= lastSequence || now - lastFrame < 60) return
            val sample = ScanSample.decode(msg.data.getByteArray(Wire.BODY) ?: return)
            lastFrame = now
            lastSequence = sequence
            val epoch = generation
            val access = msg.data.getInt(Wire.ACCESS)
            if (access in GattAccess.READ..GattAccess.WRITE && !sample.demo && !unavailable) {
                val client = msg.data.getString(Wire.CLIENT).orEmpty()
                if (GattAccess.client(client)) try {
                    routeId = msg.data.getInt(Wire.ROUTE)
                    require(routeId != 0)
                    gatt().activate(sample, client, access)
                } catch (error: Throwable) {
                    connector?.clear()
                    unavailable = true
                    val cause = error.cause ?: error
                    val detail = "GATT 不可用 · ${cause.javaClass.simpleName} · ${cause.message.orEmpty().take(110)}"
                    Log.w(HookEntry.TAG, detail)
                    connection(detail, false)
                }
            }
            runtime.onScannerThread(sample, { active && generation == epoch && SystemClock.elapsedRealtime() - sent in 0..Wire.MAX_AGE_MS }) { error, start, end ->
                if (error == null) send(Wire.SCANNED, sequence = sequence, start = start, end = end) else fault(error)
            }
            // Classic discovery and BLE scanning are distinct OS channels. Only
            // report while a user or client is already performing discovery.
            if (now - lastDiscovery >= 1800) {
                try {
                    if (runtime.offerToDiscovery(app, sample)) {
                        lastDiscovery = now
                        send(Wire.DISCOVERED, sequence = sequence)
                    }
                } catch (error: Throwable) {
                    runtime.clearDiscovery()
                    // A vendor discovery integration failure must not lose BLE scans.
                    lastDiscovery = now
                    val cause = error.cause ?: error
                    val text = "${cause.javaClass.simpleName} · ${cause.message.orEmpty().take(180)}"
                    Log.w(HookEntry.TAG, "发现页 · $text")
                    send(Wire.DISCOVERY_ERROR, text)
                }
            }
        }

        private fun fault(error: Throwable) {
            val cause = error.cause ?: error
            val text = "${cause.javaClass.simpleName} · ${cause.message.orEmpty().take(180)}"
            Log.w(HookEntry.TAG, text)
            send(Wire.FAILURE, text)
        }

        private fun send(type: Int, detail: String = "", sequence: Int = 0, start: Long = 0, end: Long = 0, body: ByteArray? = null) {
            if (!active) return
            try {
                destination.send(Message.obtain(null, type, sequence, 0).apply {
                    replyTo = inbox
                    data = Bundle().apply {
                        putString(Wire.TOKEN, token)
                        putString(Wire.DETAIL, detail)
                        putInt(Wire.ROUTE, routeId)
                        if (body != null) putByteArray(Wire.BODY, body)
                        putLong(Wire.START_NS, start)
                        putLong(Wire.END_NS, end)
                    }
                })
            } catch (_: Throwable) { main.post { finish() } }
        }
    }
}
