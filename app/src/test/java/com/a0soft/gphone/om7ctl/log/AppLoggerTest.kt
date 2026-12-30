package com.a0soft.gphone.om7ctl.log

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppLoggerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun formatsEntriesRespectsVerbosityAndWritesCrashLog() = runBlocking {
        val dir = tempFolder.newFolder("logs")
        AppLogger.initInDir(dir, appVersion = "0.0.1", versionCode = 199, installCrashHandler = false)

        // Default INFO discards DEBUG calls.
        AppLogger.d("BLE", "hidden-debug-line")
        AppLogger.i("BLE", "visible-info-line")
        AppLogger.flush()

        val text = File(dir, AppLogger.ACTIVE_LOG_NAME).readText()
        assertTrue(text.contains("SESSION START"))
        assertTrue(text.contains("visible-info-line"))
        assertFalse(text.contains("hidden-debug-line"))

        // Verbose enables DEBUG.
        AppLogger.setVerbose(true, autoResetMs = 0L)
        AppLogger.d("CONTROL", "visible-debug-line")
        AppLogger.flush()
        assertTrue(File(dir, AppLogger.ACTIVE_LOG_NAME).readText().contains("visible-debug-line"))
        AppLogger.setVerbose(false)

        // Lock-free crash writer & 256 KB trim cap.
        val crashFile = File(dir, AppLogger.CRASH_LOG_NAME)
        AppLogger.writeCrashRecordSync(crashFile, "main", IllegalStateException("boom"))
        assertTrue(crashFile.readText().contains("IllegalStateException: boom"))

        // Oversized crash log trimmed to newest 128 KB.
        crashFile.writeBytes(ByteArray(300 * 1024) { 'X'.code.toByte() })
        AppLogger.trimCrashLogIfNeeded(crashFile)
        assertEquals(AppLogger.CRASH_LOG_KEEP_BYTES.toLong(), crashFile.length())
    }

    @Test
    fun subsystemMappingPreloadNoDoubleHeadersCleanShutdownAndClearWork() = runBlocking {
        assertEquals(LogSubsystem.BLE, LogSubsystem.fromTag("ble"))
        assertEquals(LogSubsystem.DUML, LogSubsystem.fromTag("DUML_TX"))
        assertEquals(LogSubsystem.CONTROL, LogSubsystem.fromTag("CONTROL"))
        assertEquals(LogSubsystem.HANDLE, LogSubsystem.fromTag("HANDLE"))
        assertEquals(LogSubsystem.TELEMETRY, LogSubsystem.fromTag("TELEMETRY"))
        assertEquals(LogSubsystem.APP, LogSubsystem.fromTag("UNKNOWN_TAG"))

        val entry = LogEntry(
            timestampMs = 1_700_000_000_000L,
            elapsedMs = 42L,
            level = LogLevel.WARN,
            tag = "BLE",
            threadName = "main",
            message = "hello",
        )
        val formatted = entry.formatLine()
        assertTrue(formatted.contains("+42ms] [WARN] [BLE] {main} hello"))

        // Unclean restart (no SESSION END marker) logs a WARN banner; preloaded line has no double header.
        val dir = tempFolder.newFolder("logs_restart")
        AppLogger.initInDir(dir, installCrashHandler = false)
        AppLogger.i("BLE", "first-session-line")
        AppLogger.flush()

        AppLogger.initInDir(dir, installCrashHandler = false)
        AppLogger.flush()
        val activeAfterUnclean = File(dir, AppLogger.ACTIVE_LOG_NAME).readText()
        assertTrue(activeAfterUnclean.contains("Previous session ended without shutdown marker"))
        val preloadedEntry = AppLogger.logsFlow.value.firstOrNull { it.message.contains("first-session-line") }
        assertTrue(preloadedEntry != null)
        assertFalse("Preloaded line must not double-wrap {prev} header", preloadedEntry!!.formatLine().contains("{prev}"))

        // Clean shutdown marker suppresses the unclean-restart warning on the next session.
        AppLogger.markCleanShutdownSync("test-clean")
        val beforeCleanStart = File(dir, AppLogger.ACTIVE_LOG_NAME).readText().split("Previous session ended without shutdown marker").size
        AppLogger.initInDir(dir, installCrashHandler = false)
        AppLogger.flush()
        val afterCleanStart = File(dir, AppLogger.ACTIVE_LOG_NAME).readText().split("Previous session ended without shutdown marker").size
        assertEquals("Clean shutdown must not emit another unclean warning", beforeCleanStart, afterCleanStart)

        // Verbose auto-reset timer resets back to INFO.
        AppLogger.setVerbose(true, autoResetMs = 80L)
        assertTrue(AppLogger.verboseEnabled.value)
        kotlinx.coroutines.delay(200L)
        assertFalse(AppLogger.verboseEnabled.value)
        assertEquals(LogLevel.INFO, AppLogger.minLevel)

        // clearLogs empties RAM ring and deletes log files.
        AppLogger.clearLogs()
        assertTrue(AppLogger.logsFlow.value.isEmpty())
        assertTrue(AppLogger.getLogFiles().isEmpty())
    }
}
