package com.a0soft.gphone.om7ctl.om7.fakes

import com.a0soft.gphone.om7ctl.om7.ble.BleTransport
import com.a0soft.gphone.om7ctl.om7.control.ConnectionInfo
import com.a0soft.gphone.om7ctl.om7.control.ConnectionState
import com.a0soft.gphone.om7ctl.om7.control.ScannedDevice
import com.a0soft.gphone.om7ctl.om7.protocol.DumlCodec
import com.a0soft.gphone.om7ctl.om7.protocol.DumlFrame
import com.a0soft.gphone.om7ctl.om7.protocol.DumlParser
import com.a0soft.gphone.om7ctl.om7.protocol.GimbalCommands
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sin

/**
 * Deterministic fake [BleTransport] simulating a DJI OM7 gimbal for JVM unit tests.
 */
class FakeGimbal : BleTransport {
    private val _connectionInfo = MutableStateFlow(ConnectionInfo())
    override val connectionInfo: StateFlow<ConnectionInfo> = _connectionInfo.asStateFlow()

    private val _scannedDevices = MutableStateFlow<List<ScannedDevice>>(emptyList())
    override val scannedDevices: StateFlow<List<ScannedDevice>> = _scannedDevices.asStateFlow()

    private val _incomingBytes = MutableSharedFlow<ByteArray>(extraBufferCapacity = 256)
    override val incomingBytes: Flow<ByteArray> = _incomingBytes.asSharedFlow()

    val sentFrames = mutableListOf<ByteArray>()
    val sentParsedFrames = mutableListOf<DumlFrame>()
    val emergencyStopFrames = mutableListOf<ByteArray>()
    val coalesceKeys = mutableListOf<String?>()

    var pauseQuietCalls = 0
    var resumeQuietCalls = 0
    var disconnectCalls = 0
    var disconnectSyncCalls = 0
    var lastDisconnectForget = false
    var autoReconnectEnabled = true

    var replyToVersionPing: Boolean = true
    var versionString: String = "GB98W"
    var replyToOrientation: Boolean = true
    var autoAckReplyBytes: ByteArray = byteArrayOf(0x00)

    private val parser = DumlParser()

    override val txFrameCount: Long get() = sentFrames.size.toLong()
    override val writeFailureCount: Long = 0L

    fun setConnection(info: ConnectionInfo) {
        _connectionInfo.value = info
    }

    fun setConnected(address: String = "AA:BB:CC:11:22:33", name: String = "OM7-FAKE", mtu: Int = 247) {
        _connectionInfo.value = ConnectionInfo(
            state = ConnectionState.CONNECTED,
            address = address,
            name = name,
            mtu = mtu,
        )
    }

    fun setScannedDevices(devices: List<ScannedDevice>) {
        _scannedDevices.value = devices
    }

    fun emitIncomingBytes(bytes: ByteArray) {
        _incomingBytes.tryEmit(bytes)
    }

    fun emitAttitudeQuat(
        yawDeg: Float,
        pitchDeg: Float,
        rollDeg: Float,
        panMotorDeg: Float = yawDeg,
        limitFlags: Int = 0,
        seq: Int = 1,
    ) {
        val q = eulerDegToQuat(yawDeg, pitchDeg, rollDeg)
        val payload = ByteArray(49)
        putInt16Le(payload, 8, (panMotorDeg * 10f).toInt())
        payload[10] = limitFlags.toByte()
        putFloat32Le(payload, 24, q[0])
        putFloat32Le(payload, 28, q[1])
        putFloat32Le(payload, 32, q[2])
        putFloat32Le(payload, 36, q[3])
        val frame = DumlCodec.build(
            cmdSet = GimbalCommands.CMD_SET_GIMBAL,
            cmdId = GimbalCommands.CMD_PUSH_ATTITUDE,
            payload = payload,
            seq = seq,
            sender = DumlCodec.GIMBAL_ADDR,
            receiver = DumlCodec.APP_ADDR,
        )
        emitIncomingBytes(frame)
    }

    fun emitMountState(payload: ByteArray, seq: Int = 2) {
        val frame = DumlCodec.build(
            cmdSet = GimbalCommands.CMD_SET_GIMBAL,
            cmdId = GimbalCommands.CMD_MOUNT_STATE,
            payload = payload,
            seq = seq,
            sender = DumlCodec.GIMBAL_ADDR,
            receiver = DumlCodec.APP_ADDR,
        )
        emitIncomingBytes(frame)
    }

    fun emitHandleStick(joyX: Int, joyY: Int, b4: Int = 0x01, b5: Int = 0x00, b6: Int = 0x00, seq: Int = 3) {
        val payload = ByteArray(8)
        putInt16Le(payload, 0, joyX)
        putInt16Le(payload, 2, joyY)
        payload[4] = b4.toByte()
        payload[5] = b5.toByte()
        payload[6] = b6.toByte()
        val frame = DumlCodec.build(
            cmdSet = GimbalCommands.CMD_SET_GIMBAL,
            cmdId = GimbalCommands.CMD_HANDLE_STATE,
            payload = payload,
            seq = seq,
            sender = DumlCodec.HANDLE_ADDR,
            receiver = DumlCodec.APP_ADDR,
        )
        emitIncomingBytes(frame)
    }

    fun emitBattery(percent: Int, cellMv: Int = 4100, charging: Boolean = false, seq: Int = 4) {
        val payload = ByteArray(40)
        payload[0] = percent.toByte()
        putInt16Le(payload, 16, cellMv)
        payload[39] = if (charging) 1 else 0
        val frame = DumlCodec.build(
            cmdSet = GimbalCommands.CMD_SET_BATTERY,
            cmdId = GimbalCommands.CMD_BATTERY,
            payload = payload,
            seq = seq,
            sender = DumlCodec.HANDLE_ADDR,
            receiver = DumlCodec.APP_ADDR,
        )
        emitIncomingBytes(frame)
    }

    override fun startScan(durationMs: Long) {
        _connectionInfo.value = _connectionInfo.value.copy(state = ConnectionState.SCANNING)
    }

    override fun stopScan() {
        if (_connectionInfo.value.state == ConnectionState.SCANNING) {
            _connectionInfo.value = _connectionInfo.value.copy(state = ConnectionState.IDLE)
        }
    }

    override fun connect(address: String, displayName: String?) {
        setConnected(address = address, name = displayName ?: "OM7-FAKE")
    }

    override fun disconnect(forget: Boolean) {
        disconnectCalls++
        lastDisconnectForget = forget
        _connectionInfo.value = ConnectionInfo(
            state = ConnectionState.DISCONNECTED,
            address = if (forget) null else _connectionInfo.value.address,
            name = if (forget) null else _connectionInfo.value.name,
        )
    }

    override fun disconnectSync(forget: Boolean, timeoutMs: Long) {
        disconnectSyncCalls++
        disconnect(forget)
    }

    override fun setAutoReconnect(enabled: Boolean) {
        autoReconnectEnabled = enabled
    }

    override fun pauseQuiet() {
        pauseQuietCalls++
    }

    override fun resumeQuiet() {
        resumeQuietCalls++
    }

    override fun onBluetoothStateChanged(enabled: Boolean) {
        _connectionInfo.value = if (!enabled) {
            _connectionInfo.value.copy(state = ConnectionState.DISCONNECTED, bluetoothOff = true)
        } else {
            _connectionInfo.value.copy(bluetoothOff = false)
        }
    }

    override fun onPermissionsRevoked() {
        _connectionInfo.value = _connectionInfo.value.copy(state = ConnectionState.ERROR, message = "Permission revoked")
    }

    override fun enqueueFrame(frame: ByteArray, coalesceKey: String?): Boolean {
        if (!_connectionInfo.value.isConnected) return false
        sentFrames.add(frame.copyOf())
        coalesceKeys.add(coalesceKey)
        val parsed = parser.feed(frame)
        sentParsedFrames.addAll(parsed)

        for (p in parsed) {
            if (p.cmdSet == GimbalCommands.CMD_SET_GENERAL &&
                p.cmdId == GimbalCommands.CMD_VERSION &&
                replyToVersionPing
            ) {
                val reply = DumlCodec.build(
                    cmdSet = GimbalCommands.CMD_SET_GENERAL,
                    cmdId = GimbalCommands.CMD_VERSION,
                    payload = versionString.toByteArray(Charsets.US_ASCII),
                    seq = p.seq,
                    flags = DumlCodec.FLAG_REPLY,
                    sender = DumlCodec.GIMBAL_ADDR,
                    receiver = DumlCodec.APP_ADDR,
                )
                emitIncomingBytes(reply)
            } else if (p.cmdSet == GimbalCommands.CMD_SET_GIMBAL &&
                p.cmdId == GimbalCommands.CMD_ORIENTATION &&
                replyToOrientation
            ) {
                val reply = DumlCodec.build(
                    cmdSet = GimbalCommands.CMD_SET_GIMBAL,
                    cmdId = GimbalCommands.CMD_ORIENTATION,
                    payload = autoAckReplyBytes,
                    seq = p.seq,
                    flags = DumlCodec.FLAG_REPLY,
                    sender = DumlCodec.GIMBAL_ADDR,
                    receiver = DumlCodec.APP_ADDR,
                )
                emitIncomingBytes(reply)
            }
        }
        return true
    }

    override fun enqueueEmergencyStop(stopFrame: ByteArray) {
        emergencyStopFrames.add(stopFrame.copyOf())
        sentFrames.add(stopFrame.copyOf())
        sentParsedFrames.addAll(parser.feed(stopFrame))
    }

    override fun close() = Unit

    companion object {
        fun eulerDegToQuat(yawDeg: Float, pitchDeg: Float, rollDeg: Float): FloatArray {
            val cy = cos(Math.toRadians(yawDeg.toDouble()) * 0.5)
            val sy = sin(Math.toRadians(yawDeg.toDouble()) * 0.5)
            val cp = cos(Math.toRadians(pitchDeg.toDouble()) * 0.5)
            val sp = sin(Math.toRadians(pitchDeg.toDouble()) * 0.5)
            val cr = cos(Math.toRadians(rollDeg.toDouble()) * 0.5)
            val sr = sin(Math.toRadians(rollDeg.toDouble()) * 0.5)
            val w = cr * cp * cy + sr * sp * sy
            val x = sr * cp * cy - cr * sp * sy
            val y = cr * sp * cy + sr * cp * sy
            val z = cr * cp * sy - sr * sp * cy
            return floatArrayOf(w.toFloat(), x.toFloat(), y.toFloat(), z.toFloat())
        }

        private fun putInt16Le(out: ByteArray, offset: Int, v: Int) {
            out[offset] = (v and 0xFF).toByte()
            out[offset + 1] = ((v ushr 8) and 0xFF).toByte()
        }

        private fun putFloat32Le(out: ByteArray, offset: Int, v: Float) {
            ByteBuffer.wrap(out, offset, 4).order(ByteOrder.LITTLE_ENDIAN).putFloat(v)
        }
    }
}
