package com.a0soft.gphone.om7ctl.om7.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import com.a0soft.gphone.om7ctl.om7.Om7Logger
import com.a0soft.gphone.om7ctl.om7.control.ConnectionInfo
import com.a0soft.gphone.om7ctl.om7.control.ConnectionState
import com.a0soft.gphone.om7ctl.om7.control.ScannedDevice
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Android BLE GATT transport for DJI OM7 (vendor service FFF0, notify FFF4, write FFF5).
 *
 * Key invariants:
 * - All GATT calls serialized on dedicated `HandlerThread("om7-ble")`.
 * - `WRITE_TYPE_NO_RESPONSE` on FFF5 with 250 ms in-flight watchdog & whole-frame coalescing.
 * - Unbonded GATT connection; warns if bonded or if another app (DJI Mimo) holds the MAC.
 * - Monotonic `connectEpoch` + single `discoverServices()` guard per connection.
 * - Background pause waits a 5 s grace period (so quick switches/choosers stay live),
 *   then cleanly disconnects GATT and clears the notification while keeping the saved
 *   MAC for fast (~180 ms) auto-reconnect on foreground return.
 */
@SuppressLint("MissingPermission")
class Om7BleClient(
    context: Context,
    private val logger: Om7Logger = Om7Logger.NO_OP,
) : BleTransport {

    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(BluetoothManager::class.java)
    private val adapter: BluetoothAdapter? get() = manager?.adapter

    private val thread = HandlerThread("om7-ble").apply { start() }
    private val handler = Handler(thread.looper)

    private val sessionGuard = BleSessionGuard()
    private val reconnectPolicy = ReconnectPolicy()
    private val selfDisconnectTracker = SelfDisconnectTracker()

    private val _connectionInfo = MutableStateFlow(ConnectionInfo())
    override val connectionInfo: StateFlow<ConnectionInfo> = _connectionInfo.asStateFlow()

    private val _scannedDevices = MutableStateFlow<List<ScannedDevice>>(emptyList())
    override val scannedDevices: StateFlow<List<ScannedDevice>> = _scannedDevices.asStateFlow()

    private val _incomingBytes = MutableSharedFlow<ByteArray>(
        replay = 0,
        extraBufferCapacity = 128,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val incomingBytes: Flow<ByteArray> = _incomingBytes.asSharedFlow()

    private val writeQueue = BleWriteQueue(
        dispatchChunk = ::writeChunkToGatt,
        scheduleAt = { delayMs, action -> handler.postDelayed(action, delayMs) },
        nowMs = { SystemClock.elapsedRealtime() },
    )

    override val txFrameCount: Long get() = writeQueue.txFrames
    override val writeFailureCount: Long get() = writeQueue.writeFailures

    private var gatt: BluetoothGatt? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    @Volatile private var writeChar: BluetoothGattCharacteristic? = null

    private var targetAddress: String? = null
    private var targetName: String? = null
    private var autoReconnect = true
    private var userDisconnected = false
    private var scanning = false
    private var quietPaused = false
    private var currentMtu = BleWriteQueue.DEFAULT_MTU

    // ------------------------------------------------------------------ scanning

    override fun startScan(durationMs: Long) {
        handler.post {
            if (!BlePermissionHelper.hasRequiredPermissions(appContext)) {
                val missing = BlePermissionHelper.missingPermissions(appContext)
                logger.w(TAG, "Cannot scan: missing permissions $missing")
                updateState(ConnectionState.ERROR, "Missing Bluetooth permissions")
                return@post
            }
            val a = adapter
            val scanner = try {
                a?.bluetoothLeScanner
            } catch (e: SecurityException) {
                logger.e(TAG, "SecurityException getting BLE scanner", e)
                null
            }
            if (a == null || !a.isEnabled || scanner == null) {
                _connectionInfo.update { it.copy(bluetoothOff = true, state = ConnectionState.ERROR, message = "Bluetooth is off") }
                logger.w(TAG, "Scan skipped: Bluetooth adapter unavailable or disabled")
                return@post
            }
            if (scanning) return@post

            val now = SystemClock.elapsedRealtime()
            if (!reconnectPolicy.canStartScanNow(now)) {
                logger.w(TAG, "Scan throttled by cooldown guard")
                _connectionInfo.update { it.copy(message = "Scan cooling down — retry in a few seconds") }
                return@post
            }

            _scannedDevices.value = emptyList()
            try {
                val settings = ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build()
                scanner.startScan(null, settings, scanCallback)
                scanning = true
                reconnectPolicy.recordScanStart(now)
                if (!_connectionInfo.value.isConnected) {
                    _connectionInfo.update { it.copy(state = ConnectionState.SCANNING, bluetoothOff = false, message = null) }
                }
                handler.removeCallbacks(stopScanRunnable)
                handler.postDelayed(stopScanRunnable, durationMs)
                logger.i(TAG, "BLE scan started (timeout=${durationMs}ms)")
            } catch (e: SecurityException) {
                logger.e(TAG, "BLE scan SecurityException", e)
                updateState(ConnectionState.ERROR, "Bluetooth permission denied")
            } catch (e: Exception) {
                logger.e(TAG, "BLE scan failed", e)
                updateState(ConnectionState.ERROR, "Scan failed: ${e.message}")
            }
        }
    }

    override fun stopScan() {
        handler.post { stopScanInternal() }
    }

    private val stopScanRunnable = Runnable { stopScanInternal() }

    private fun stopScanInternal() {
        handler.removeCallbacks(stopScanRunnable)
        if (!scanning) return
        try {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (e: SecurityException) {
            logger.w(TAG, "stopScan SecurityException: ${e.message}")
        } catch (_: Exception) {
        }
        scanning = false
        if (_connectionInfo.value.state == ConnectionState.SCANNING) {
            updateState(ConnectionState.IDLE, null)
        }
        logger.i(TAG, "BLE scan stopped (${_scannedDevices.value.size} devices)")
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handler.post {
                if (!scanning) return@post
                val device = result.device
                val name = safeDeviceName(device) ?: result.scanRecord?.deviceName ?: ""
                val hasSvc = result.scanRecord?.serviceUuids?.any { it.uuid == SERVICE_UUID } == true
                val likely = BlePermissionHelper.isLikelyGimbal(name, hasSvc)
                val entry = ScannedDevice(
                    address = device.address,
                    name = name,
                    rssi = result.rssi,
                    hasGimbalService = hasSvc,
                    likelyGimbal = likely,
                )
                _scannedDevices.update { current ->
                    BlePermissionHelper.rankScanResults(current + entry)
                }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            handler.post {
                handler.removeCallbacks(stopScanRunnable)
                scanning = false
                logger.w(TAG, "BLE scan failed with code=$errorCode")
                updateState(ConnectionState.ERROR, "Scan failed ($errorCode)")
            }
        }
    }

    // ------------------------------------------------------------------ connect / disconnect

    override fun connect(address: String, displayName: String?) {
        handler.post {
            if (!BlePermissionHelper.hasRequiredPermissions(appContext)) {
                logger.w(TAG, "Cannot connect: missing Bluetooth permissions")
                updateState(ConnectionState.ERROR, "Missing Bluetooth permissions")
                return@post
            }
            val currentState = _connectionInfo.value.state
            if (address == targetAddress && gatt != null &&
                (currentState == ConnectionState.CONNECTED ||
                    currentState == ConnectionState.CONNECTING ||
                    currentState == ConnectionState.SETTING_UP)
            ) {
                logger.d(TAG, "Already $currentState to $address")
                return@post
            }
            stopScanInternal()
            handler.removeCallbacks(pauseRunnable)
            targetAddress = address
            if (!displayName.isNullOrBlank()) targetName = displayName
            userDisconnected = false
            quietPaused = false
            reconnectPolicy.reset()
            handler.removeCallbacks(reconnectRunnable)
            connectInternal(address)
        }
    }

    override fun disconnect(forget: Boolean) {
        handler.post {
            disconnectInternal(forget)
        }
    }

    override fun disconnectSync(forget: Boolean, timeoutMs: Long) {
        if (Looper.myLooper() == handler.looper || !thread.isAlive) {
            disconnectInternal(forget)
            return
        }
        val latch = CountDownLatch(1)
        val posted = handler.post {
            try {
                disconnectInternal(forget)
            } finally {
                latch.countDown()
            }
        }
        if (!posted) {
            logger.w(TAG, "disconnectSync: handler rejected post (thread quitting)")
            return
        }
        try {
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                logger.w(TAG, "disconnectSync timed out after ${timeoutMs}ms (forget=$forget)")
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            logger.w(TAG, "disconnectSync interrupted (forget=$forget)")
        }
    }

    private fun disconnectInternal(forget: Boolean) {
        logger.i(TAG, "Disconnect requested (forget=$forget)")
        userDisconnected = true
        quietPaused = false
        handler.removeCallbacks(pauseRunnable)
        handler.removeCallbacks(reconnectRunnable)
        handler.removeCallbacks(connectTimeoutRunnable)
        handler.removeCallbacks(mtuTimeoutRunnable)
        stopScanInternal()
        sessionGuard.nextEpoch()
        writeQueue.clear()
        closeGattInternal(recordSelfDisconnect = !forget)
        reconnectPolicy.reset()
        if (forget) {
            selfDisconnectTracker.clear()
            targetAddress = null
            targetName = null
        }
        _connectionInfo.value = ConnectionInfo(
            state = ConnectionState.DISCONNECTED,
            address = if (forget) null else targetAddress,
            name = if (forget) null else targetName,
            bluetoothOff = adapter?.isEnabled == false,
        )
    }

    override fun setAutoReconnect(enabled: Boolean) {
        handler.post {
            autoReconnect = enabled
            if (!enabled) handler.removeCallbacks(reconnectRunnable)
            logger.i(TAG, "Auto-reconnect set to $enabled")
        }
    }

    private fun connectInternal(address: String) {
        val a = adapter
        if (a == null) {
            updateState(ConnectionState.ERROR, "No Bluetooth adapter")
            return
        }
        if (!a.isEnabled) {
            _connectionInfo.update {
                it.copy(
                    state = ConnectionState.DISCONNECTED,
                    address = address,
                    name = targetName ?: it.name,
                    bluetoothOff = true,
                    message = "Bluetooth off",
                )
            }
            logger.w(TAG, "Connect deferred: Bluetooth is off")
            return
        }

        val device = try {
            a.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            logger.e(TAG, "Invalid MAC address: $address", e)
            updateState(ConnectionState.ERROR, "Invalid Bluetooth address")
            return
        }

        closeGattInternal(recordSelfDisconnect = true)
        writeQueue.clear()
        val epoch = sessionGuard.nextEpoch()

        val nowElapsed = SystemClock.elapsedRealtime()
        val rawShared = try {
            manager?.getConnectedDevices(BluetoothProfile.GATT)
                ?.any { it.address.equals(address, ignoreCase = true) } == true
        } catch (e: SecurityException) {
            logger.w(TAG, "SecurityException checking connected GATT devices: ${e.message}")
            false
        } catch (_: Exception) {
            false
        }
        val shared = selfDisconnectTracker.isSharedWithOtherApp(
            address = address,
            rawShared = rawShared,
            nowElapsedMs = nowElapsed,
        )
        if (rawShared && !shared) {
            logger.d(TAG, "Ignoring lingering GATT entry for $address during self-disconnect grace window")
        }

        val bonded = try {
            device.bondState == BluetoothDevice.BOND_BONDED
        } catch (e: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }

        val resolvedName = safeDeviceName(device) ?: targetName
        targetName = resolvedName

        if (shared) {
            logger.w(TAG, "Another app (likely DJI Mimo) already holds GATT connection to $address")
        }
        if (bonded) {
            logger.w(TAG, "Device $address is OS-bonded; unpairing is recommended if commands are ignored")
        }

        _connectionInfo.update {
            it.copy(
                state = ConnectionState.CONNECTING,
                address = address,
                name = resolvedName,
                mtu = BleWriteQueue.DEFAULT_MTU,
                bonded = bonded,
                sharedWithOtherApp = shared,
                bluetoothOff = false,
                quietPaused = false,
                message = when {
                    shared -> "Another app (DJI Mimo?) is connected — force-stop Mimo"
                    else -> null
                },
            )
        }

        logger.i(TAG, "Connecting to $address (epoch=$epoch, bonded=$bonded, shared=$shared)")
        try {
            @Suppress("DEPRECATION")
            val created = device.connectGatt(
                appContext,
                false,
                createGattCallback(epoch),
                BluetoothDevice.TRANSPORT_LE,
                BluetoothDevice.PHY_LE_1M_MASK,
                handler,
            )
            if (created == null) {
                logger.e(TAG, "connectGatt returned null for $address")
                sessionGuard.nextEpoch()
                scheduleReconnect("connectGatt returned null")
                return
            }
            gatt = created
            handler.removeCallbacks(connectTimeoutRunnable)
            handler.postDelayed(connectTimeoutRunnable, BleSessionGuard.CONNECT_TIMEOUT_MS)
        } catch (e: SecurityException) {
            logger.e(TAG, "connectGatt SecurityException", e)
            sessionGuard.nextEpoch()
            updateState(ConnectionState.ERROR, "Bluetooth permission denied")
        } catch (e: Exception) {
            logger.e(TAG, "connectGatt failed", e)
            sessionGuard.nextEpoch()
            scheduleReconnect("Connect failed: ${e.message}")
        }
    }

    private val connectTimeoutRunnable = Runnable {
        val state = _connectionInfo.value.state
        if (state == ConnectionState.CONNECTING || state == ConnectionState.SETTING_UP) {
            logger.w(TAG, "Connect timeout (${BleSessionGuard.CONNECT_TIMEOUT_MS}ms)")
            sessionGuard.nextEpoch()
            closeGattInternal(recordSelfDisconnect = true)
            scheduleReconnect("Connect timeout")
        }
    }

    private val mtuTimeoutRunnable = Runnable {
        val epoch = sessionGuard.currentEpoch()
        val g = gatt ?: return@Runnable
        if (sessionGuard.claimServiceDiscovery(epoch)) {
            logger.w(TAG, "MTU request timed out after ${BleSessionGuard.MTU_TIMEOUT_MS}ms; falling back to MTU=23")
            currentMtu = BleWriteQueue.DEFAULT_MTU
            writeQueue.setMtu(currentMtu)
            _connectionInfo.update { it.copy(mtu = currentMtu) }
            startServiceDiscovery(g)
        }
    }

    private val reconnectRunnable = Runnable {
        if (userDisconnected || quietPaused || !autoReconnect) return@Runnable
        val addr = targetAddress ?: return@Runnable
        if (adapter?.isEnabled != true) return@Runnable
        connectInternal(addr)
    }

    private fun scheduleReconnect(reason: String) {
        if (userDisconnected || quietPaused || !autoReconnect || targetAddress == null) {
            _connectionInfo.update {
                it.copy(state = ConnectionState.DISCONNECTED, message = reason)
            }
            return
        }
        val decision = reconnectPolicy.nextAttempt(SystemClock.elapsedRealtime())
        if (!decision.shouldRetry) {
            logger.e(TAG, "Auto-reconnect reached 10 min cap — stopping")
            _connectionInfo.update {
                it.copy(
                    state = ConnectionState.ERROR,
                    refusingConnections = true,
                    message = "Unable to reconnect after 10 min. Tap Retry.",
                )
            }
            return
        }
        logger.w(
            TAG,
            "Reconnect attempt #${decision.attempt} in ${decision.delayMs}ms (useScan=${decision.useScan}, reason=$reason)",
        )
        _connectionInfo.update {
            it.copy(
                state = ConnectionState.DISCONNECTED,
                reconnectAttempt = decision.attempt,
                refusingConnections = decision.refusingLikely,
                message = if (decision.refusingLikely) {
                    "Gimbal may be refusing connections — retrying"
                } else {
                    reason
                },
            )
        }
        handler.removeCallbacks(reconnectRunnable)
        handler.postDelayed(reconnectRunnable, decision.delayMs)
    }

    // ------------------------------------------------------------------ quiet pause / resume

    override fun pauseQuiet() {
        handler.removeCallbacks(pauseRunnable)
        handler.postDelayed(pauseRunnable, QUIET_PAUSE_GRACE_MS)
        logger.d(TAG, "Scheduled quiet-link pause in ${QUIET_PAUSE_GRACE_MS}ms")
    }

    override fun resumeQuiet() {
        handler.removeCallbacks(pauseRunnable)
        handler.post {
            if (!quietPaused) return@post
            quietPaused = false
            reconnectPolicy.reset()
            val g = gatt
            if (g == null) {
                if (!userDisconnected && autoReconnect) {
                    targetAddress?.let {
                        logger.i(TAG, "Foreground resume: reconnecting to $it")
                        connectInternal(it)
                    }
                }
                return@post
            }
            logger.i(TAG, "Foreground resume: re-enabling FFF4 notifications")
            _connectionInfo.update { it.copy(quietPaused = false, state = ConnectionState.SETTING_UP) }
            try {
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
            } catch (_: SecurityException) {
            } catch (_: Exception) {
            }
            enableNotifications(g)
        }
    }

    private val pauseRunnable = Runnable {
        val hadGatt = gatt != null
        quietPaused = true
        stopScanInternal()
        handler.removeCallbacks(reconnectRunnable)
        handler.removeCallbacks(connectTimeoutRunnable)
        handler.removeCallbacks(mtuTimeoutRunnable)
        sessionGuard.nextEpoch()
        writeQueue.clear()
        closeGattInternal(recordSelfDisconnect = true)
        reconnectPolicy.reset()
        _connectionInfo.value = ConnectionInfo(
            state = ConnectionState.DISCONNECTED,
            address = targetAddress,
            name = targetName,
            bluetoothOff = adapter?.isEnabled == false,
            quietPaused = true,
        )
        if (hadGatt) {
            logger.i(TAG, "Background grace elapsed (${QUIET_PAUSE_GRACE_MS}ms) — disconnected BLE (saved MAC retained)")
        } else {
            logger.i(TAG, "Background pause: no active GATT to close")
        }
    }

    override fun onBluetoothStateChanged(enabled: Boolean) {
        handler.post {
            logger.i(TAG, "Bluetooth adapter state changed: enabled=$enabled")
            if (!enabled) {
                sessionGuard.nextEpoch()
                stopScanInternal()
                handler.removeCallbacks(pauseRunnable)
                handler.removeCallbacks(reconnectRunnable)
                handler.removeCallbacks(connectTimeoutRunnable)
                handler.removeCallbacks(mtuTimeoutRunnable)
                writeQueue.clear()
                closeGattInternal(recordSelfDisconnect = false)
                selfDisconnectTracker.clear()
                _connectionInfo.update {
                    it.copy(
                        state = ConnectionState.DISCONNECTED,
                        bluetoothOff = true,
                        quietPaused = false,
                        message = "Bluetooth off",
                    )
                }
            } else {
                _connectionInfo.update { it.copy(bluetoothOff = false) }
                if (!userDisconnected && !quietPaused && autoReconnect && targetAddress != null) {
                    reconnectPolicy.reset()
                    connectInternal(targetAddress!!)
                }
            }
        }
    }

    override fun onPermissionsRevoked() {
        handler.post {
            logger.w(TAG, "BLE permissions revoked — treating as link loss")
            sessionGuard.nextEpoch()
            stopScanInternal()
            handler.removeCallbacks(pauseRunnable)
            handler.removeCallbacks(reconnectRunnable)
            handler.removeCallbacks(connectTimeoutRunnable)
            handler.removeCallbacks(mtuTimeoutRunnable)
            writeQueue.clear()
            closeGattInternal(recordSelfDisconnect = false)
            selfDisconnectTracker.clear()
            _connectionInfo.update {
                it.copy(state = ConnectionState.ERROR, message = "Bluetooth permission revoked")
            }
        }
    }

    // ------------------------------------------------------------------ writes

    override fun enqueueFrame(frame: ByteArray, coalesceKey: String?): Boolean {
        if (!_connectionInfo.value.isConnected || writeChar == null) return false
        val copy = frame.copyOf()
        handler.post {
            if (_connectionInfo.value.isConnected && writeChar != null) {
                writeQueue.enqueue(copy, coalesceKey)
            }
        }
        return true
    }

    override fun enqueueEmergencyStop(stopFrame: ByteArray) {
        val copy = stopFrame.copyOf()
        handler.post {
            if (gatt == null || writeChar == null) {
                writeQueue.clear()
                return@post
            }
            writeQueue.enqueueEmergencyStop(copy)
        }
    }

    private fun writeChunkToGatt(chunk: ByteArray): Boolean {
        val g = gatt ?: return false
        val ch = writeChar ?: return false
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val res = g.writeCharacteristic(ch, chunk, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
                res == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                @Suppress("DEPRECATION")
                ch.value = chunk
                @Suppress("DEPRECATION")
                g.writeCharacteristic(ch)
            }
        } catch (e: SecurityException) {
            logger.e(TAG, "writeCharacteristic SecurityException", e)
            false
        } catch (e: Exception) {
            logger.e(TAG, "writeCharacteristic error", e)
            false
        }
    }

    override fun close() {
        handler.post {
            userDisconnected = true
            stopScanInternal()
            sessionGuard.nextEpoch()
            writeQueue.clear()
            closeGattInternal(recordSelfDisconnect = false)
            selfDisconnectTracker.clear()
            handler.removeCallbacksAndMessages(null)
            thread.quitSafely()
        }
    }

    // ------------------------------------------------------------------ GATT callbacks

    private fun createGattCallback(epoch: Long): BluetoothGattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (!sessionGuard.isCurrent(epoch)) {
                logger.d(TAG, "Ignoring stale onConnectionStateChange (epoch=$epoch, status=$status)")
                return
            }
            logger.i(TAG, "GATT state change status=$status newState=$newState (epoch=$epoch)")
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    // Keep connectTimeoutRunnable active until onDescriptorWrite transitions to CONNECTED.
                    reconnectPolicy.reset()
                    _connectionInfo.update {
                        it.copy(
                            state = ConnectionState.SETTING_UP,
                            reconnectAttempt = 0,
                            refusingConnections = false,
                            message = null,
                        )
                    }
                    try {
                        gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                        val requested = gatt.requestMtu(TARGET_MTU)
                        handler.removeCallbacks(mtuTimeoutRunnable)
                        if (requested) {
                            handler.postDelayed(mtuTimeoutRunnable, BleSessionGuard.MTU_TIMEOUT_MS)
                        } else {
                            handler.post(mtuTimeoutRunnable)
                        }
                    } catch (e: SecurityException) {
                        logger.e(TAG, "Post-connect setup SecurityException", e)
                        failSessionAndReconnect("Bluetooth permission denied")
                    }
                }

                BluetoothProfile.STATE_DISCONNECTED -> {
                    handler.removeCallbacks(connectTimeoutRunnable)
                    handler.removeCallbacks(mtuTimeoutRunnable)
                    sessionGuard.nextEpoch()
                    writeQueue.clear()
                    closeGattInternal(recordSelfDisconnect = false)
                    if (!userDisconnected && !quietPaused) {
                        scheduleReconnect("Link lost (status=$status)")
                    } else {
                        updateState(ConnectionState.DISCONNECTED, null)
                    }
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (!sessionGuard.isCurrent(epoch)) return
            handler.removeCallbacks(mtuTimeoutRunnable)
            currentMtu = if (status == BluetoothGatt.GATT_SUCCESS && mtu >= BleWriteQueue.DEFAULT_MTU) {
                mtu
            } else {
                BleWriteQueue.DEFAULT_MTU
            }
            writeQueue.setMtu(currentMtu)
            _connectionInfo.update { it.copy(mtu = currentMtu) }
            logger.i(TAG, "MTU negotiated: $currentMtu (status=$status)")

            if (sessionGuard.claimServiceDiscovery(epoch)) {
                startServiceDiscovery(gatt)
            } else {
                logger.d(TAG, "Duplicate onMtuChanged ignored for service discovery (epoch=$epoch)")
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (!sessionGuard.isCurrent(epoch)) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                logger.e(TAG, "Service discovery failed status=$status")
                failSessionAndReconnect("Service discovery failed ($status)")
                return
            }
            val service = gatt.getService(SERVICE_UUID)
            val nc = service?.getCharacteristic(NOTIFY_UUID)
            val wc = service?.getCharacteristic(WRITE_UUID)
            if (service == null || nc == null || wc == null) {
                logger.e(TAG, "Required OM7 GATT characteristics (FFF0/FFF4/FFF5) not found")
                handler.removeCallbacks(connectTimeoutRunnable)
                handler.removeCallbacks(mtuTimeoutRunnable)
                sessionGuard.nextEpoch()
                writeQueue.clear()
                closeGattInternal(recordSelfDisconnect = true)
                updateState(ConnectionState.ERROR, "Device does not expose OM7 FFF0 service")
                return
            }
            notifyChar = nc
            writeChar = wc
            logger.i(TAG, "Discovered FFF0/FFF4/FFF5; subscribing to FFF4")
            enableNotifications(gatt)
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (!sessionGuard.isCurrent(epoch)) return
            handler.removeCallbacks(connectTimeoutRunnable)
            if (status == BluetoothGatt.GATT_SUCCESS) {
                logger.i(TAG, "FFF4 notifications enabled — OM7 READY (MTU=$currentMtu)")
                _connectionInfo.update {
                    it.copy(
                        state = ConnectionState.CONNECTED,
                        mtu = currentMtu,
                        quietPaused = false,
                        reconnectAttempt = 0,
                        refusingConnections = false,
                        message = null,
                    )
                }
            } else {
                logger.e(TAG, "CCCD write failed status=$status")
                failSessionAndReconnect("Failed to subscribe notifications ($status)")
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (!sessionGuard.isCurrent(epoch)) return
            writeQueue.onWriteComplete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (!sessionGuard.isCurrent(epoch)) return
            if (characteristic.uuid == NOTIFY_UUID && value.isNotEmpty()) {
                _incomingBytes.tryEmit(value.copyOf())
            }
        }

        @Deprecated("Legacy API 28–32 callback")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            if (!sessionGuard.isCurrent(epoch)) return
            val value = characteristic.value ?: return
            if (characteristic.uuid == NOTIFY_UUID && value.isNotEmpty()) {
                _incomingBytes.tryEmit(value.copyOf())
            }
        }
    }

    private fun failSessionAndReconnect(reason: String) {
        handler.removeCallbacks(connectTimeoutRunnable)
        handler.removeCallbacks(mtuTimeoutRunnable)
        sessionGuard.nextEpoch()
        writeQueue.clear()
        closeGattInternal(recordSelfDisconnect = true)
        scheduleReconnect(reason)
    }

    private fun startServiceDiscovery(g: BluetoothGatt) {
        try {
            val started = g.discoverServices()
            if (!started) {
                logger.e(TAG, "discoverServices() returned false")
                failSessionAndReconnect("discoverServices failed")
            }
        } catch (e: SecurityException) {
            logger.e(TAG, "discoverServices SecurityException", e)
            failSessionAndReconnect("Bluetooth permission denied")
        }
    }

    private fun enableNotifications(g: BluetoothGatt) {
        val nc = notifyChar ?: return
        try {
            g.setCharacteristicNotification(nc, true)
            val cccd = nc.getDescriptor(CCCD_UUID)
            if (cccd == null) {
                logger.e(TAG, "FFF4 CCCD (0x2902) missing")
                failSessionAndReconnect("Missing CCCD descriptor")
                return
            }
            val ok = writeDescriptorCompat(g, cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            if (!ok) {
                logger.w(TAG, "writeDescriptor(ENABLE_NOTIFICATION_VALUE) returned false")
                failSessionAndReconnect("Notification subscribe failed")
            }
        } catch (e: SecurityException) {
            logger.e(TAG, "enableNotifications SecurityException", e)
            failSessionAndReconnect("Bluetooth permission denied")
        }
    }

    private fun writeDescriptorCompat(
        g: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        value: ByteArray,
    ): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = value
            @Suppress("DEPRECATION")
            g.writeDescriptor(descriptor)
        }
    } catch (e: SecurityException) {
        logger.e(TAG, "writeDescriptor SecurityException", e)
        false
    } catch (e: Exception) {
        logger.e(TAG, "writeDescriptor error", e)
        false
    }

    private fun closeGattInternal(recordSelfDisconnect: Boolean = false) {
        val g = gatt
        if (g != null && recordSelfDisconnect) {
            val prevInfo = _connectionInfo.value
            val closingAddr = prevInfo.address ?: targetAddress
            val hadActiveOsLink = prevInfo.isConnected || prevInfo.state == ConnectionState.SETTING_UP
            selfDisconnectTracker.recordSelfDisconnect(
                address = closingAddr,
                hadActiveOsLink = hadActiveOsLink,
                wasSharedWithOtherApp = prevInfo.sharedWithOtherApp,
                nowElapsedMs = SystemClock.elapsedRealtime(),
            )
        }
        gatt = null
        notifyChar = null
        writeChar = null
        if (g != null) {
            try {
                g.disconnect()
            } catch (_: Exception) {
            }
            try {
                g.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun safeDeviceName(device: BluetoothDevice): String? = try {
        device.name
    } catch (_: SecurityException) {
        null
    }

    private fun updateState(state: ConnectionState, message: String?) {
        _connectionInfo.update { it.copy(state = state, message = message) }
    }

    companion object {
        private const val TAG = Om7Logger.SUB_BLE
        private const val TARGET_MTU = 247
        private const val QUIET_PAUSE_GRACE_MS = 5_000L

        val SERVICE_UUID: UUID = uuid16(0xFFF0)
        val NOTIFY_UUID: UUID = uuid16(0xFFF4)
        val WRITE_UUID: UUID = uuid16(0xFFF5)
        val CCCD_UUID: UUID = uuid16(0x2902)

        fun uuid16(value: Int): UUID =
            UUID.fromString(String.format(Locale.US, "%08X-0000-1000-8000-00805F9B34FB", value))
    }
}
