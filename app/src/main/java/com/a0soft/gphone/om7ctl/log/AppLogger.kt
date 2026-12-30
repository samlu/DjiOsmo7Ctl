package com.a0soft.gphone.om7ctl.log

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.core.content.FileProvider
import com.a0soft.gphone.om7ctl.BuildConfig
import com.a0soft.gphone.om7ctl.om7.Om7Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.io.RandomAccessFile
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Rolling file-backed diagnostics logger for Om7Ctl.
 *
 * Uses a single FIFO actor coroutine (`writerLoop`) over a bounded `Channel<LogCmd>`
 * so writes, flushes, clears, and test re-initializations are strictly ordered with
 * zero race conditions.
 */
object AppLogger {
    private const val TAG = "APP"

    const val ACTIVE_LOG_NAME = "om7ctl.log"
    const val CRASH_LOG_NAME = "crash.log"
    const val DEVICE_INFO_NAME = "device_info.txt"
    const val EXPORT_DIR_NAME = "export"

    const val MAX_FILE_SIZE_BYTES = 4L * 1024L * 1024L
    const val MAX_BACKUP_FILES = 5
    const val MAX_MEMORY_ENTRIES = 1_000
    const val QUEUE_CAPACITY = 4_096
    const val FLUSH_BATCH = 32
    const val FLUSH_IDLE_MS = 1_000L
    const val UI_PUBLISH_INTERVAL_MS = 250L

    const val CRASH_LOG_MAX_BYTES = 256L * 1024L
    const val CRASH_LOG_KEEP_BYTES = 128 * 1024
    const val EXPORT_ZIP_MAX_BYTES = 20L * 1024L * 1024L
    const val VERBOSE_AUTO_RESET_MS = 30L * 60L * 1_000L

    private const val SESSION_END_MARKER = "=== SESSION END"

    private val MAC_REGEX = Regex("""\b([0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}):[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}\b""")
    private val TAG_REGEX = Regex("""\[(APP|BLE|DUML|CONTROL|HANDLE|TELEMETRY)\]""")

    private class CountingOutputStream(out: OutputStream) : FilterOutputStream(out) {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            bytesWritten++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            bytesWritten += len
        }
    }

    private sealed class LogCmd {
        data class Write(val entry: LogEntry) : LogCmd()
        data class Flush(val ack: CompletableDeferred<Unit>) : LogCmd()
        data class Clear(val ack: CompletableDeferred<Unit>) : LogCmd()
        data class Reinit(val dir: File, val ack: CompletableDeferred<Unit>) : LogCmd()
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val channel = Channel<LogCmd>(QUEUE_CAPACITY)

    private val uiBuffer = ArrayDeque<LogEntry>(MAX_MEMORY_ENTRIES + 1)
    private val _logsFlow = MutableStateFlow<List<LogEntry>>(emptyList())
    val logsFlow: StateFlow<List<LogEntry>> = _logsFlow.asStateFlow()

    private val _verboseEnabled = MutableStateFlow(false)
    val verboseEnabled: StateFlow<Boolean> = _verboseEnabled.asStateFlow()

    private val droppedCount = AtomicLong(0L)
    private val processStartElapsed = safeElapsedMs()

    @Volatile private var logsDir: File? = null
    @Volatile private var activeLogFile: File? = null
    @Volatile private var crashLogFile: File? = null
    private var writer: BufferedWriter? = null
    private var pendingLines = 0
    private var lastFlushAtMs = 0L
    private var lastUiPublishAtMs = 0L
    @Volatile private var uiDirty = false
    private var verboseResetJob: Job? = null
    private var writerJob: Job? = null

    private val initialized = AtomicBoolean(false)

    @Volatile
    var minLevel: LogLevel = LogLevel.INFO
        private set

    fun init(context: Context) {
        if (!initialized.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        val dir = File(appContext.filesDir, "logs")
        initInDir(
            dir = dir,
            appVersion = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE,
            installCrashHandler = true,
        )
    }

    /** Internal initializer usable by pure JVM unit tests with a temp directory. */
    internal fun initInDir(
        dir: File,
        appVersion: String = "1.0.0",
        versionCode: Int = 100_000_099,
        installCrashHandler: Boolean = false,
    ) {
        if (!dir.exists()) dir.mkdirs()

        if (writerJob?.isActive == true) {
            val ack = CompletableDeferred<Unit>()
            runBlocking {
                channel.send(LogCmd.Reinit(dir, ack))
                ack.await()
            }
        } else {
            logsDir = dir
            activeLogFile = File(dir, ACTIVE_LOG_NAME)
            crashLogFile = File(dir, CRASH_LOG_NAME)
            writerJob = scope.launch { writerLoop() }
        }

        initialized.set(true)
        minLevel = LogLevel.INFO
        verboseResetJob?.cancel()
        verboseResetJob = null
        _verboseEnabled.value = false

        // Prune stale export ZIPs on startup.
        pruneExportDir(dir)

        // Cap crash.log to newest 128 KB if it exceeded 256 KB during a crash loop.
        val crashFile = File(dir, CRASH_LOG_NAME)
        trimCrashLogIfNeeded(crashFile)

        if (installCrashHandler) {
            installUncaughtExceptionHandler(crashFile)
        }

        val activeFile = File(dir, ACTIVE_LOG_NAME)
        val previousEndedCleanly = previousSessionEndedCleanly(activeFile)
        preloadTailToUiBuffer()

        logInternal(
            level = LogLevel.INFO,
            tag = TAG,
            message = "===== SESSION START pid=${safePid()} app=Om7Ctl v$appVersion ($versionCode) " +
                "api=${safeSdkInt()} device=${safeDeviceSummary()} =====",
            mandatory = true,
        )
        if (!previousEndedCleanly && activeFile.exists() && activeFile.length() > 0L) {
            logInternal(
                level = LogLevel.WARN,
                tag = TAG,
                message = "Previous session ended without shutdown marker (killed, force-stopped, or crashed).",
                mandatory = true,
            )
        }
    }

    // ------------------------------------------------------------------ public logging API

    fun d(tag: String, message: String) {
        // Discard DEBUG at call site when Verbose is OFF (neither written to file nor RAM ring).
        if (minLevel.ordinal > LogLevel.DEBUG.ordinal) return
        logInternal(LogLevel.DEBUG, tag, message)
    }

    fun i(tag: String, message: String) = logInternal(LogLevel.INFO, tag, message)
    fun w(tag: String, message: String) = logInternal(LogLevel.WARN, tag, message)
    fun e(tag: String, message: String, throwable: Throwable? = null) {
        val msg = if (throwable != null) "$message\n${stackTraceString(throwable)}" else message
        logInternal(LogLevel.ERROR, tag, msg)
    }

    fun toOm7Logger(): Om7Logger = Om7Logger { level, subsystem, message, throwable ->
        when (level) {
            Om7Logger.Level.DEBUG -> d(subsystem, message)
            Om7Logger.Level.INFO -> i(subsystem, message)
            Om7Logger.Level.WARN -> w(subsystem, message)
            Om7Logger.Level.ERROR -> e(subsystem, message, throwable)
        }
    }

    fun setVerbose(enabled: Boolean, autoResetMs: Long = VERBOSE_AUTO_RESET_MS) {
        verboseResetJob?.cancel()
        verboseResetJob = null
        _verboseEnabled.value = enabled
        minLevel = if (enabled) LogLevel.DEBUG else LogLevel.INFO
        logInternal(
            LogLevel.INFO,
            TAG,
            if (enabled) "Verbose (DEBUG) logging ENABLED (auto-resets in ${autoResetMs / 60_000} min)"
            else "Verbose (DEBUG) logging disabled (Standard INFO)",
            mandatory = true,
        )
        if (enabled && autoResetMs > 0L) {
            verboseResetJob = scope.launch {
                delay(autoResetMs)
                if (_verboseEnabled.value) {
                    _verboseEnabled.value = false
                    minLevel = LogLevel.INFO
                    logInternal(LogLevel.INFO, TAG, "Verbose (DEBUG) logging auto-reset to Standard (INFO)", mandatory = true)
                }
            }
        }
    }

    fun markCleanShutdown(reason: String) {
        logInternal(LogLevel.INFO, TAG, "$SESSION_END_MARKER ($reason) ===", mandatory = true)
    }

    /** Writes the clean-shutdown marker and flushes synchronously within [timeoutMs] before process teardown. */
    fun markCleanShutdownSync(reason: String, timeoutMs: Long = 300L) {
        markCleanShutdown(reason)
        if (writerJob?.isActive != true) return
        try {
            runBlocking {
                withTimeoutOrNull(timeoutMs) { flush() }
            }
        } catch (_: Exception) {
        }
    }

    fun droppedEntriesCount(): Long = droppedCount.get()

    fun getLogFiles(): List<File> {
        val dir = logsDir ?: return emptyList()
        val active = activeLogFile?.takeIf { it.exists() }
        val rotated = (1..MAX_BACKUP_FILES)
            .map { File(dir, "om7ctl.$it.log") }
            .filter { it.exists() }
        return listOfNotNull(active) + rotated
    }

    fun getCrashLogFile(): File? = crashLogFile?.takeIf { it.exists() && it.length() > 0L }

    suspend fun flush() {
        if (writerJob?.isActive != true) return
        val ack = CompletableDeferred<Unit>()
        channel.send(LogCmd.Flush(ack))
        ack.await()
    }

    suspend fun clearLogs() {
        if (writerJob?.isActive != true) return
        val ack = CompletableDeferred<Unit>()
        channel.send(LogCmd.Clear(ack))
        ack.await()
    }

    /** Masks MAC addresses consistently as `AA:BB:CC:**:**:**`. */
    fun maskMacs(text: String): String =
        MAC_REGEX.replace(text) { m -> "${m.groupValues[1]}:**:**:**" }

    /** Deletes stale export files in `files/logs/export/`. */
    fun pruneExportDir(dir: File? = logsDir) {
        val root = dir ?: return
        val exportDir = File(root, EXPORT_DIR_NAME)
        if (!exportDir.exists()) return
        exportDir.listFiles()?.forEach { f ->
            try {
                f.delete()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Flushes active writer, prunes stale exports FIRST, then packs `crash.log` (if present),
     * `om7ctl.log`, rotated siblings, and `device_info.txt` into a ZIP capped strictly at
     * [maxZipBytes] (default 20 MB, newest files first, accurate truncation note in `device_info.txt`).
     */
    suspend fun exportLogZip(
        deviceInfoText: String,
        includeFullMac: Boolean,
        timestampForName: String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()),
        maxZipBytes: Long = EXPORT_ZIP_MAX_BYTES,
    ): File? = withContext(Dispatchers.IO) {
        val dir = logsDir ?: return@withContext null
        flush()

        // Always prune stale exports BEFORE building the new archive (never after startActivity).
        pruneExportDir(dir)

        val exportDir = File(dir, EXPORT_DIR_NAME).apply { mkdirs() }
        val zipFile = File(exportDir, "om7ctl-logs-$timestampForName.zip")

        val sanitizedDeviceInfo = if (includeFullMac) deviceInfoText else maskMacs(deviceInfoText)
        val candidates = ArrayList<File>()
        getCrashLogFile()?.let { candidates.add(it) }
        candidates.addAll(getLogFiles())

        // Reserve space for device_info.txt + ZIP central directory so the final archive stays <= maxZipBytes.
        val deviceInfoBytes = sanitizedDeviceInfo.toByteArray(Charsets.UTF_8)
        val reserveBytes = (deviceInfoBytes.size.toLong() + 1024L).coerceAtMost(maxZipBytes / 2L)
        val logBudgetBytes = (maxZipBytes - reserveBytes).coerceAtLeast(0L)
        val omittedFiles = ArrayList<String>()

        try {
            val fos = FileOutputStream(zipFile)
            val counting = CountingOutputStream(fos)
            val bos = BufferedOutputStream(counting)
            ZipOutputStream(bos).use { zip ->
                var truncated = false
                for (f in candidates) {
                    bos.flush()
                    if (truncated || counting.bytesWritten >= logBudgetBytes) {
                        truncated = true
                        omittedFiles.add(f.name)
                        continue
                    }
                    zip.putNextEntry(ZipEntry(f.name))
                    val bw = zip.bufferedWriter(Charsets.UTF_8)
                    var linesWritten = 0
                    f.bufferedReader(Charsets.UTF_8).useLines { lines ->
                        for (line in lines) {
                            bw.write(if (includeFullMac) line else maskMacs(line))
                            bw.newLine()
                            linesWritten++
                            if (linesWritten % 128 == 0) {
                                bw.flush()
                                bos.flush()
                                if (counting.bytesWritten >= logBudgetBytes) {
                                    truncated = true
                                    omittedFiles.add("${f.name} (partial)")
                                    break
                                }
                            }
                        }
                    }
                    bw.flush()
                    zip.closeEntry()
                    bos.flush()
                }

                val finalDeviceInfo = buildString {
                    append(sanitizedDeviceInfo.trimEnd())
                    append('\n')
                    if (omittedFiles.isNotEmpty()) {
                        append('\n')
                        append("Note: export truncated to stay under ")
                        append(maxZipBytes / (1024L * 1024L).coerceAtLeast(1L))
                        append(" MB limit (omitted/trimmed: ")
                        append(omittedFiles.joinToString(", "))
                        append(").\n")
                    }
                }
                zip.putNextEntry(ZipEntry(DEVICE_INFO_NAME))
                zip.write(finalDeviceInfo.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                bos.flush()
            }
            zipFile
        } catch (e: Exception) {
            e(TAG, "Failed to create export ZIP", e)
            zipFile.delete()
            null
        }
    }

    internal data class EmailIntentSpec(
        val action: String,
        val mimeType: String,
        val subject: String,
        val body: String,
        val useMailtoSelector: Boolean,
    )

    internal fun buildEmailIntentSpec(
        subject: String,
        bodyText: String,
        hasMailtoHandler: Boolean,
    ): EmailIntentSpec = EmailIntentSpec(
        action = Intent.ACTION_SEND,
        mimeType = "application/zip",
        subject = subject,
        body = bodyText,
        useMailtoSelector = hasMailtoHandler,
    )

    /** Builds an email-targeted share intent with FileProvider URI + ClipData read grant. */
    fun buildEmailShareIntent(
        context: Context,
        zipFile: File,
        subject: String,
        bodyText: String,
    ): Intent {
        val authority = "${context.packageName}.fileprovider"
        val uri: Uri = FileProvider.getUriForFile(context, authority, zipFile)

        val baseSend = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, bodyText)
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri("logs", uri)
        }

        val mailSelector = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
        val withSelector = Intent(baseSend).apply { selector = mailSelector }
        val pm = context.packageManager
        return if (withSelector.resolveActivity(pm) != null) {
            withSelector
        } else {
            Intent.createChooser(baseSend, subject).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newRawUri("logs", uri)
            }
        }
    }

    // ------------------------------------------------------------------ internals

    private fun logInternal(
        level: LogLevel,
        tag: String,
        message: String,
        mandatory: Boolean = false,
    ) {
        if (!mandatory && level.ordinal < minLevel.ordinal) return

        try {
            when (level) {
                LogLevel.DEBUG -> Log.d(tag, message)
                LogLevel.INFO -> Log.i(tag, message)
                LogLevel.WARN -> Log.w(tag, message)
                LogLevel.ERROR -> Log.e(tag, message)
            }
        } catch (_: Throwable) {
            // Pure JVM unit tests without Robolectric
        }

        val entry = LogEntry(
            timestampMs = System.currentTimeMillis(),
            elapsedMs = safeElapsedMs() - processStartElapsed,
            level = level,
            tag = tag,
            threadName = Thread.currentThread().name,
            message = message,
        )

        synchronized(uiBuffer) {
            uiBuffer.addLast(entry)
            while (uiBuffer.size > MAX_MEMORY_ENTRIES) {
                uiBuffer.removeFirst()
            }
            val now = System.currentTimeMillis()
            if (now - lastUiPublishAtMs >= UI_PUBLISH_INTERVAL_MS || level.ordinal >= LogLevel.WARN.ordinal) {
                lastUiPublishAtMs = now
                uiDirty = false
                _logsFlow.value = uiBuffer.toList()
            } else {
                uiDirty = true
            }
        }

        val accepted = channel.trySend(LogCmd.Write(entry)).isSuccess
        if (!accepted) {
            droppedCount.incrementAndGet()
        }
    }

    private suspend fun writerLoop() {
        while (scope.isActive) {
            val needsTimedWake = pendingLines > 0 || uiDirty
            val cmd = if (needsTimedWake) {
                val waitMs = if (uiDirty) UI_PUBLISH_INTERVAL_MS else FLUSH_IDLE_MS
                withTimeoutOrNull(waitMs) { channel.receive() }
            } else {
                channel.receive()
            }
            if (cmd != null) {
                handleCmd(cmd)
            }
            val now = System.currentTimeMillis()
            if (pendingLines >= FLUSH_BATCH || (pendingLines > 0 && now - lastFlushAtMs >= FLUSH_IDLE_MS)) {
                flushLocked(rotateIfNeeded = true)
            }
            if (uiDirty && now - lastUiPublishAtMs >= UI_PUBLISH_INTERVAL_MS) {
                publishUiBufferNow()
            }
        }
    }

    private fun publishUiBufferNow() {
        synchronized(uiBuffer) {
            lastUiPublishAtMs = System.currentTimeMillis()
            uiDirty = false
            _logsFlow.value = uiBuffer.toList()
        }
    }

    private fun handleCmd(cmd: LogCmd) {
        when (cmd) {
            is LogCmd.Write -> writeEntryLocked(cmd.entry)
            is LogCmd.Flush -> {
                flushLocked(rotateIfNeeded = false)
                publishUiBufferNow()
                cmd.ack.complete(Unit)
            }
            is LogCmd.Clear -> {
                closeWriterLocked()
                val dir = logsDir
                if (dir != null && dir.exists()) {
                    dir.listFiles()?.forEach { f ->
                        if (f.name.startsWith("om7ctl") || f.name == CRASH_LOG_NAME) {
                            f.delete()
                        }
                    }
                    pruneExportDir(dir)
                }
                synchronized(uiBuffer) {
                    uiBuffer.clear()
                    uiDirty = false
                    _logsFlow.value = emptyList()
                }
                cmd.ack.complete(Unit)
            }
            is LogCmd.Reinit -> {
                closeWriterLocked()
                logsDir = cmd.dir
                activeLogFile = File(cmd.dir, ACTIVE_LOG_NAME)
                crashLogFile = File(cmd.dir, CRASH_LOG_NAME)
                cmd.ack.complete(Unit)
            }
        }
    }

    private fun writeEntryLocked(entry: LogEntry) {
        val w = ensureWriterLocked() ?: return
        try {
            w.write(entry.formatLine())
            w.newLine()
            pendingLines++
            if (pendingLines >= FLUSH_BATCH) {
                flushLocked(rotateIfNeeded = true)
            }
        } catch (_: Exception) {
            closeWriterLocked()
        }
    }

    private fun ensureWriterLocked(): BufferedWriter? {
        writer?.let { return it }
        val file = activeLogFile ?: return null
        return try {
            file.parentFile?.mkdirs()
            val bw = BufferedWriter(OutputStreamWriter(FileOutputStream(file, true), Charsets.UTF_8))
            writer = bw
            bw
        } catch (_: Exception) {
            null
        }
    }

    private fun flushLocked(rotateIfNeeded: Boolean) {
        try {
            writer?.flush()
            pendingLines = 0
            lastFlushAtMs = System.currentTimeMillis()
            if (rotateIfNeeded) {
                val active = activeLogFile
                if (active != null && active.exists() && active.length() >= MAX_FILE_SIZE_BYTES) {
                    rotateFilesLocked(active)
                }
            }
        } catch (_: Exception) {
            closeWriterLocked()
        }
    }

    private fun rotateFilesLocked(active: File) {
        closeWriterLocked()
        val dir = active.parentFile ?: return
        val oldest = File(dir, "om7ctl.$MAX_BACKUP_FILES.log")
        if (oldest.exists()) oldest.delete()
        for (i in (MAX_BACKUP_FILES - 1) downTo 1) {
            val src = File(dir, "om7ctl.$i.log")
            val dst = File(dir, "om7ctl.${i + 1}.log")
            if (src.exists()) src.renameTo(dst)
        }
        active.renameTo(File(dir, "om7ctl.1.log"))
    }

    private fun closeWriterLocked() {
        try {
            writer?.flush()
        } catch (_: Exception) {
        }
        try {
            writer?.close()
        } catch (_: Exception) {
        }
        writer = null
        pendingLines = 0
    }

    private fun preloadTailToUiBuffer() {
        val loaded = ArrayList<LogEntry>()
        val active = activeLogFile
        if (active != null && active.exists()) {
            val tail = readTailLines(active, 400)
            tail.forEachIndexed { idx, line ->
                loaded.add(
                    LogEntry(
                        timestampMs = active.lastModified(),
                        elapsedMs = idx.toLong(),
                        level = parseLevelFromLine(line),
                        tag = parseTagFromLine(line),
                        threadName = "prev",
                        message = line,
                        preformattedLine = line,
                    ),
                )
            }
        }
        val crash = crashLogFile
        if (crash != null && crash.exists() && crash.length() > 0L) {
            val crashLines = readTailLines(crash, 120)
            crashLines.forEach { line ->
                loaded.add(
                    LogEntry(
                        timestampMs = crash.lastModified(),
                        elapsedMs = 0L,
                        level = LogLevel.ERROR,
                        tag = "APP",
                        threadName = "crash",
                        message = line,
                        preformattedLine = line,
                    ),
                )
            }
        }
        synchronized(uiBuffer) {
            uiBuffer.clear()
            loaded.takeLast(MAX_MEMORY_ENTRIES).forEach { uiBuffer.addLast(it) }
            lastUiPublishAtMs = System.currentTimeMillis()
            uiDirty = false
            _logsFlow.value = uiBuffer.toList()
        }
    }

    private fun readTailLines(file: File, maxLines: Int): List<String> = try {
        val lines = ArrayDeque<String>(maxLines + 1)
        file.bufferedReader(Charsets.UTF_8).useLines { seq ->
            seq.forEach { line ->
                lines.addLast(line)
                if (lines.size > maxLines) lines.removeFirst()
            }
        }
        lines.toList()
    } catch (_: Exception) {
        emptyList()
    }

    private fun parseLevelFromLine(line: String): LogLevel = when {
        "[ERROR]" in line -> LogLevel.ERROR
        "[WARN]" in line -> LogLevel.WARN
        "[DEBUG]" in line -> LogLevel.DEBUG
        else -> LogLevel.INFO
    }

    private fun parseTagFromLine(line: String): String {
        val match = TAG_REGEX.find(line)
        return match?.groupValues?.get(1) ?: TAG
    }

    private fun previousSessionEndedCleanly(file: File): Boolean {
        if (!file.exists() || file.length() == 0L) return true
        val tail = readTailLines(file, 30)
        return tail.any { SESSION_END_MARKER in it }
    }

    /** Caps crash.log at 256 KB by streaming only the newest 128 KB tail via RandomAccessFile. */
    internal fun trimCrashLogIfNeeded(file: File) {
        if (!file.exists() || file.length() <= CRASH_LOG_MAX_BYTES) return
        val tmp = File(file.parentFile, "${file.name}.tmp")
        try {
            val len = file.length()
            val startOffset = (len - CRASH_LOG_KEEP_BYTES).coerceAtLeast(0L)
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(startOffset)
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(8192)
                    while (true) {
                        val read = raf.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                    }
                    out.flush()
                }
            }
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        } catch (_: Exception) {
            tmp.delete()
        }
    }

    /** Lock-free crash writer — never touches the actor channel or Dispatchers.IO. */
    internal fun writeCrashRecordSync(file: File, threadName: String, throwable: Throwable) {
        try {
            file.parentFile?.mkdirs()
            val text = buildString {
                append("=== UNCAUGHT EXCEPTION ")
                append(LogEntry.formatTimestamp(System.currentTimeMillis()))
                append(" thread=")
                append(threadName)
                append(" ===\n")
                append(stackTraceString(throwable))
                append('\n')
            }
            FileOutputStream(file, true).use { fos ->
                fos.write(text.toByteArray(Charsets.UTF_8))
                fos.flush()
                fos.fd.sync()
            }
        } catch (_: Throwable) {
        }
    }

    private fun installUncaughtExceptionHandler(crashFile: File) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            writeCrashRecordSync(crashFile, thread.name, throwable)
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun stackTraceString(t: Throwable): String {
        val sw = StringWriter()
        t.printStackTrace(PrintWriter(sw))
        return sw.toString().trimEnd()
    }

    private fun safeElapsedMs(): Long = try {
        SystemClock.elapsedRealtime()
    } catch (_: Throwable) {
        System.currentTimeMillis()
    }

    private fun safePid(): Int = try {
        Process.myPid()
    } catch (_: Throwable) {
        0
    }

    private fun safeSdkInt(): Int = try {
        Build.VERSION.SDK_INT
    } catch (_: Throwable) {
        0
    }

    private fun safeDeviceSummary(): String = try {
        "${Build.MANUFACTURER}/${Build.MODEL}"
    } catch (_: Throwable) {
        "jvm"
    }
}
