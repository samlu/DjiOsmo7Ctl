package com.a0soft.gphone.om7ctl.log

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

enum class LogLevel(val shortLabel: String) {
    DEBUG("D"),
    INFO("I"),
    WARN("W"),
    ERROR("E"),
}

enum class LogSubsystem(val tag: String) {
    APP("APP"),
    BLE("BLE"),
    DUML("DUML"),
    CONTROL("CONTROL"),
    HANDLE("HANDLE"),
    TELEMETRY("TELEMETRY");

    companion object {
        fun fromTag(tag: String): LogSubsystem {
            val upper = tag.uppercase(Locale.US)
            return entries.firstOrNull { upper == it.tag || upper.startsWith(it.tag) } ?: APP
        }
    }
}

data class LogEntry(
    val timestampMs: Long,
    val elapsedMs: Long,
    val level: LogLevel,
    val tag: String,
    val threadName: String,
    val message: String,
    val id: Long = nextId(),
    val preformattedLine: String? = null,
) {
    val subsystem: LogSubsystem get() = LogSubsystem.fromTag(tag)

    private val cachedFormattedLine: String by lazy(LazyThreadSafetyMode.NONE) {
        preformattedLine ?: run {
            val ts = formatTimestamp(timestampMs)
            "[$ts +${elapsedMs}ms] [${level.name}] [$tag] {$threadName} $message"
        }
    }

    fun formatLine(): String = cachedFormattedLine

    companion object {
        private val idGen = AtomicLong(0L)

        private val formatter = ThreadLocal.withInitial {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        }

        fun nextId(): Long = idGen.incrementAndGet()

        fun formatTimestamp(ms: Long): String = formatter.get()!!.format(Date(ms))
    }
}
