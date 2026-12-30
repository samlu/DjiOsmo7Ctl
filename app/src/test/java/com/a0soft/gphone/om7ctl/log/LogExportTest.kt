package com.a0soft.gphone.om7ctl.log

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

class LogExportTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun exportPrunesStaleZipsMasksMacConsistentlyAndIncludesCrashLog() = runBlocking {
        val dir = tempFolder.newFolder("logs")
        AppLogger.initInDir(dir, installCrashHandler = false)
        AppLogger.i("BLE", "Connecting to AA:BB:CC:DD:EE:FF")
        AppLogger.flush()
        AppLogger.writeCrashRecordSync(File(dir, AppLogger.CRASH_LOG_NAME), "t1", RuntimeException("test-crash"))

        // Create stale export file — must be pruned before creating the new ZIP.
        val exportDir = File(dir, AppLogger.EXPORT_DIR_NAME).apply { mkdirs() }
        val stale = File(exportDir, "old.zip").apply { writeText("stale") }

        val zipMasked = AppLogger.exportLogZip(
            deviceInfoText = "MAC Address: AA:BB:CC:DD:EE:FF\n",
            includeFullMac = false,
            timestampForName = "masked",
        )
        assertNotNull(zipMasked)
        assertFalse("Stale ZIP must be pruned", stale.exists())
        assertTrue("New ZIP must remain intact", zipMasked!!.exists())

        ZipFile(zipMasked).use { zf ->
            val info = zf.getInputStream(zf.getEntry(AppLogger.DEVICE_INFO_NAME)).bufferedReader().readText()
            val log = zf.getInputStream(zf.getEntry(AppLogger.ACTIVE_LOG_NAME)).bufferedReader().readText()
            val crash = zf.getInputStream(zf.getEntry(AppLogger.CRASH_LOG_NAME)).bufferedReader().readText()
            assertTrue(info.contains("AA:BB:CC:**:**:**"))
            assertFalse(info.contains("AA:BB:CC:DD:EE:FF"))
            assertTrue(log.contains("AA:BB:CC:**:**:**"))
            assertFalse(log.contains("AA:BB:CC:DD:EE:FF"))
            assertTrue(crash.contains("test-crash"))
        }

        // With includeFullMac = true, full MAC is preserved.
        val zipFull = AppLogger.exportLogZip(
            deviceInfoText = "MAC Address: AA:BB:CC:DD:EE:FF\n",
            includeFullMac = true,
            timestampForName = "full",
        )!!
        assertFalse("Previous export must be pruned", zipMasked.exists())
        ZipFile(zipFull).use { zf ->
            val info = zf.getInputStream(zf.getEntry(AppLogger.DEVICE_INFO_NAME)).bufferedReader().readText()
            assertTrue(info.contains("AA:BB:CC:DD:EE:FF"))
        }
    }

    @Test
    fun exportEnforcesZipSizeCapWithTruncationNoteAndBuildsEmailIntentSpec() = runBlocking {
        val dir = tempFolder.newFolder("logs_cap")
        AppLogger.initInDir(dir, installCrashHandler = false)

        // Write high-entropy lines across active & rotated sibling so compressed ZIP exceeds 6 KB cap.
        val rnd = java.util.Random(12345L)
        val active = File(dir, AppLogger.ACTIVE_LOG_NAME)
        val rotated1 = File(dir, "om7ctl.1.log")
        val sb1 = StringBuilder()
        val sb2 = StringBuilder()
        repeat(250) { i ->
            val hex = (1..48).joinToString("") { "%02x".format(rnd.nextInt(256)) }
            sb1.append("line-$i AA:BB:CC:11:22:33 $hex\n")
            sb2.append("rot-$i 11:22:33:44:55:66 $hex\n")
        }
        active.appendText(sb1.toString())
        rotated1.writeText(sb2.toString())

        val capBytes = 6 * 1024L
        val zip = AppLogger.exportLogZip(
            deviceInfoText = "=== App ===\nName: Om7Ctl\n",
            includeFullMac = false,
            timestampForName = "capped",
            maxZipBytes = capBytes,
        )
        assertNotNull(zip)
        ZipFile(zip!!).use { zf ->
            val info = zf.getInputStream(zf.getEntry(AppLogger.DEVICE_INFO_NAME)).bufferedReader().readText()
            assertTrue("Expected truncation note in device_info.txt, got: $info", info.contains("Note: export truncated"))
        }

        val mailtoSpec = AppLogger.buildEmailIntentSpec("subj", "body", hasMailtoHandler = true)
        assertTrue(mailtoSpec.useMailtoSelector)
        assertTrue(mailtoSpec.mimeType == "application/zip")

        val chooserSpec = AppLogger.buildEmailIntentSpec("subj", "body", hasMailtoHandler = false)
        assertFalse(chooserSpec.useMailtoSelector)
    }
}
