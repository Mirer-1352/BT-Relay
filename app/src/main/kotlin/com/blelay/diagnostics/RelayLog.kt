package com.blelay.diagnostics

import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.io.File
import android.content.Context
import com.blelay.BuildConfig
import android.util.Log
import java.util.concurrent.Executors

/** Bounded diagnostic history; contains events and UUIDs, not BLE value contents. */
object RelayLog {
    val lines = MutableStateFlow<List<String>>(emptyList())
    private var file: File? = null
    private val disk = Executors.newSingleThreadExecutor { task -> Thread(task, "BleRelay-log").apply { isDaemon = true } }
    private val fileLock = Any()
    fun initialize(context: Context) {
        file = File(context.filesDir, "events-v1.log")
        lines.value = runCatching { file!!.readLines().takeLast(400) }.getOrDefault(emptyList())
        i("启动", "BT Relay ${com.blelay.BuildConfig.VERSION_NAME} · Android ${android.os.Build.VERSION.RELEASE}")
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            synchronized(fileLock) { runCatching { file?.appendText(if (BuildConfig.DEBUG) "崩溃 ${thread.name}: ${error.stackTraceToString()}\n" else "崩溃 · ${error.javaClass.simpleName}\n") } }
            previous?.uncaughtException(thread, error)
        }
    }
    @Synchronized private fun record(level: String, tag: String, message: String, error: Throwable? = null): Int {
        val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT).format(Date())
        val suffix = error?.let { " (${it.javaClass.simpleName}: ${it.message})" }.orEmpty()
        val text = if (BuildConfig.DEBUG) message + suffix else Privacy.line(message + suffix)
        val line = "$time $level/$tag: $text"
        lines.value = (lines.value + line).takeLast(400)
        disk.execute {
            synchronized(fileLock) { runCatching {
                file?.let { output ->
                    if (output.length() > 262144) output.writeText(lines.value.joinToString("\n", postfix = "\n"))
                    else output.appendText(line + "\n")
                }
            } }
        }
        val priority = when (level) {
            "E" -> Log.ERROR
            "W" -> Log.WARN
            "D" -> Log.DEBUG
            else -> Log.INFO
        }
        return if (BuildConfig.DEBUG || priority >= Log.WARN) Log.println(priority, tag, line) else 0
    }
    fun i(tag: String, message: String) = record("I", tag, message)
    fun d(tag: String, message: String) = record("D", tag, message)
    fun w(tag: String, message: String, error: Throwable? = null) = record("W", tag, message, error)
    fun e(tag: String, message: String, error: Throwable? = null) = record("E", tag, message, error)
    fun clear() { lines.value = emptyList(); disk.execute { synchronized(fileLock) { runCatching { file?.writeText("") } } } }
}
