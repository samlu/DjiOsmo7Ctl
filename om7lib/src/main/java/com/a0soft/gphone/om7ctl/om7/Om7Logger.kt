package com.a0soft.gphone.om7ctl.om7

/**
 * UI-independent logger hook used by [Om7Gimbal] and its internal BLE, DUML,
 * control, handle, and telemetry components so the module can be reused across
 * any Android project without depending on an app-specific logger.
 */
fun interface Om7Logger {
    enum class Level { DEBUG, INFO, WARN, ERROR }

    fun log(level: Level, subsystem: String, message: String, throwable: Throwable?)

    fun d(subsystem: String, message: String) = log(Level.DEBUG, subsystem, message, null)
    fun i(subsystem: String, message: String) = log(Level.INFO, subsystem, message, null)
    fun w(subsystem: String, message: String) = log(Level.WARN, subsystem, message, null)
    fun e(subsystem: String, message: String, throwable: Throwable? = null) =
        log(Level.ERROR, subsystem, message, throwable)

    companion object {
        const val SUB_BLE = "BLE"
        const val SUB_DUML = "DUML"
        const val SUB_CONTROL = "CONTROL"
        const val SUB_HANDLE = "HANDLE"
        const val SUB_TELEMETRY = "TELEMETRY"

        val NO_OP: Om7Logger = Om7Logger { _, _, _, _ -> }
    }
}
