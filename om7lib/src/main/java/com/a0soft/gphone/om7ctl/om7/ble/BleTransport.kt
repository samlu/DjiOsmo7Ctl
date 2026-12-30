package com.a0soft.gphone.om7ctl.om7.ble

import com.a0soft.gphone.om7ctl.om7.control.ConnectionInfo
import com.a0soft.gphone.om7ctl.om7.control.ScannedDevice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Abstraction over Android BLE GATT so [com.a0soft.gphone.om7ctl.om7.control.GimbalController]
 * and [com.a0soft.gphone.om7ctl.om7.Om7Gimbal] can be deterministically unit-tested on the JVM.
 */
interface BleTransport {
    val connectionInfo: StateFlow<ConnectionInfo>
    val scannedDevices: StateFlow<List<ScannedDevice>>
    val incomingBytes: Flow<ByteArray>

    val txFrameCount: Long
    val writeFailureCount: Long

    fun startScan(durationMs: Long = DEFAULT_SCAN_DURATION_MS)
    fun stopScan()
    fun connect(address: String, displayName: String? = null)
    fun disconnect(forget: Boolean = false)

    /**
     * Synchronous disconnect for process teardown paths (`onDestroy` / `onTaskRemoved`).
     * Implementations with a dedicated worker thread block up to [timeoutMs] so GATT close
     * completes before the process exits.
     */
    fun disconnectSync(forget: Boolean = false, timeoutMs: Long = 500L) = disconnect(forget)

    fun setAutoReconnect(enabled: Boolean)
    fun pauseQuiet()
    fun resumeQuiet()

    fun onBluetoothStateChanged(enabled: Boolean)
    fun onPermissionsRevoked()

    /**
     * Queues a complete DUML frame for chunked WRITE_TYPE_NO_RESPONSE delivery on FFF5.
     * If [coalesceKey] is non-null, any *unstarted* queued frame with the same key is
     * replaced (latest-wins) strictly at the whole-frame boundary before chunking.
     */
    fun enqueueFrame(frame: ByteArray, coalesceKey: String? = null): Boolean

    /**
     * Emergency STOP dispatch: clears pending queued frames, preempts any stalled
     * in-flight write after 200 ms, writes [stopFrame] immediately, and schedules a
     * second [stopFrame] 40 ms later (neither coalesced).
     */
    fun enqueueEmergencyStop(stopFrame: ByteArray)

    fun close()

    companion object {
        const val DEFAULT_SCAN_DURATION_MS = 12_000L
        const val COALESCE_SPEED = "speed_04_0C"
    }
}
