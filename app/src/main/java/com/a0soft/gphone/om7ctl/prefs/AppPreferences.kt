package com.a0soft.gphone.om7ctl.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.a0soft.gphone.om7ctl.om7.control.GimbalPose
import com.a0soft.gphone.om7ctl.om7.control.MountState
import com.a0soft.gphone.om7ctl.om7.control.SpeedPreset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.om7DataStore: DataStore<Preferences> by preferencesDataStore(name = "om7ctl_prefs")

/** Persisted user preferences. Runtime-only Experimental & Verbose flags are NOT stored here. */
data class UserSettings(
    val lastDeviceAddress: String? = null,
    val lastDeviceName: String? = null,
    val speedPreset: SpeedPreset = SpeedPreset.MEDIUM,
    val maxSpeedDps: Float = SpeedPreset.MEDIUM.dps,
    val invertYaw: Boolean = false,
    val invertPitch: Boolean = false,
    val invertRoll: Boolean = false,
    val autoReconnect: Boolean = true,
    val keepScreenOn: Boolean = true,
    val volumeDownStop: Boolean = false,
    val askedNotificationPermission: Boolean = false,
    val activeControlTab: String = AppPreferences.DEFAULT_CONTROL_TAB,
    val homePose: GimbalPose? = null,
)

class AppPreferences(private val dataStore: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.om7DataStore)

    val settingsFlow: Flow<UserSettings> = dataStore.data.map { prefs ->
        val presetName = prefs[KEY_SPEED_PRESET] ?: SpeedPreset.MEDIUM.name
        val preset = SpeedPreset.entries.firstOrNull { it.name == presetName } ?: SpeedPreset.MEDIUM
        val homePan = prefs[KEY_HOME_PAN_DEG]
        val homePitch = prefs[KEY_HOME_PITCH_DEG]
        val homeRoll = prefs[KEY_HOME_ROLL_DEG]
        val homePose = if (homePan != null && homePitch != null && homeRoll != null) {
            val mountName = prefs[KEY_HOME_MOUNT_STATE]
            val mount = MountState.entries.firstOrNull { it.name == mountName } ?: MountState.UNKNOWN
            GimbalPose(
                panMotorDeg = homePan,
                pitchDeg = homePitch,
                rollDeg = homeRoll,
                mountState = mount,
            )
        } else {
            null
        }
        UserSettings(
            lastDeviceAddress = prefs[KEY_LAST_MAC],
            lastDeviceName = prefs[KEY_LAST_NAME],
            speedPreset = preset,
            maxSpeedDps = (prefs[KEY_MAX_SPEED_DPS] ?: preset.dps).coerceIn(5f, 120f),
            invertYaw = prefs[KEY_INVERT_YAW] ?: false,
            invertPitch = prefs[KEY_INVERT_PITCH] ?: false,
            invertRoll = prefs[KEY_INVERT_ROLL] ?: false,
            autoReconnect = prefs[KEY_AUTO_RECONNECT] ?: true,
            keepScreenOn = prefs[KEY_KEEP_SCREEN_ON] ?: true,
            volumeDownStop = prefs[KEY_VOLUME_DOWN_STOP] ?: false,
            askedNotificationPermission = prefs[KEY_ASKED_NOTIF_PERM] ?: false,
            activeControlTab = prefs[KEY_ACTIVE_TAB] ?: DEFAULT_CONTROL_TAB,
            homePose = homePose,
        )
    }

    suspend fun saveLastDevice(address: String?, name: String?) {
        dataStore.edit { prefs ->
            if (address == null) {
                prefs.remove(KEY_LAST_MAC)
                prefs.remove(KEY_LAST_NAME)
            } else {
                prefs[KEY_LAST_MAC] = address
                if (name != null) prefs[KEY_LAST_NAME] = name else prefs.remove(KEY_LAST_NAME)
            }
        }
    }

    suspend fun setSpeedPreset(preset: SpeedPreset) {
        dataStore.edit { prefs ->
            prefs[KEY_SPEED_PRESET] = preset.name
            prefs[KEY_MAX_SPEED_DPS] = preset.dps
        }
    }

    suspend fun setMaxSpeedDps(dps: Float) {
        dataStore.edit { prefs ->
            prefs[KEY_MAX_SPEED_DPS] = dps.coerceIn(5f, 120f)
        }
    }

    suspend fun setInvertYaw(invert: Boolean) {
        dataStore.edit { it[KEY_INVERT_YAW] = invert }
    }

    suspend fun setInvertPitch(invert: Boolean) {
        dataStore.edit { it[KEY_INVERT_PITCH] = invert }
    }

    suspend fun setInvertRoll(invert: Boolean) {
        dataStore.edit { it[KEY_INVERT_ROLL] = invert }
    }

    suspend fun setAutoReconnect(enabled: Boolean) {
        dataStore.edit { it[KEY_AUTO_RECONNECT] = enabled }
    }

    suspend fun setKeepScreenOn(enabled: Boolean) {
        dataStore.edit { it[KEY_KEEP_SCREEN_ON] = enabled }
    }

    suspend fun setVolumeDownStop(enabled: Boolean) {
        dataStore.edit { it[KEY_VOLUME_DOWN_STOP] = enabled }
    }

    suspend fun setAskedNotificationPermission(asked: Boolean) {
        dataStore.edit { it[KEY_ASKED_NOTIF_PERM] = asked }
    }

    suspend fun setActiveControlTab(tabName: String) {
        dataStore.edit { it[KEY_ACTIVE_TAB] = tabName }
    }

    suspend fun saveHomePose(pose: GimbalPose) {
        dataStore.edit { prefs ->
            prefs[KEY_HOME_PAN_DEG] = pose.panMotorDeg
            prefs[KEY_HOME_PITCH_DEG] = pose.pitchDeg
            prefs[KEY_HOME_ROLL_DEG] = pose.rollDeg
            prefs[KEY_HOME_MOUNT_STATE] = pose.mountState.name
        }
    }

    suspend fun clearHomePose() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_HOME_PAN_DEG)
            prefs.remove(KEY_HOME_PITCH_DEG)
            prefs.remove(KEY_HOME_ROLL_DEG)
            prefs.remove(KEY_HOME_MOUNT_STATE)
        }
    }

    companion object {
        const val DEFAULT_CONTROL_TAB = "BUTTONS"

        val KEY_LAST_MAC = stringPreferencesKey("last_device_mac")
        val KEY_LAST_NAME = stringPreferencesKey("last_device_name")
        val KEY_SPEED_PRESET = stringPreferencesKey("speed_preset")
        val KEY_MAX_SPEED_DPS = floatPreferencesKey("max_speed_dps")
        val KEY_INVERT_YAW = booleanPreferencesKey("invert_yaw")
        val KEY_INVERT_PITCH = booleanPreferencesKey("invert_pitch")
        val KEY_INVERT_ROLL = booleanPreferencesKey("invert_roll")
        val KEY_AUTO_RECONNECT = booleanPreferencesKey("auto_reconnect")
        val KEY_KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        val KEY_VOLUME_DOWN_STOP = booleanPreferencesKey("volume_down_stop")
        val KEY_ASKED_NOTIF_PERM = booleanPreferencesKey("asked_notification_permission")
        val KEY_ACTIVE_TAB = stringPreferencesKey("active_control_tab")
        val KEY_HOME_PAN_DEG = floatPreferencesKey("home_pan_deg")
        val KEY_HOME_PITCH_DEG = floatPreferencesKey("home_pitch_deg")
        val KEY_HOME_ROLL_DEG = floatPreferencesKey("home_roll_deg")
        val KEY_HOME_MOUNT_STATE = stringPreferencesKey("home_mount_state")
    }
}
