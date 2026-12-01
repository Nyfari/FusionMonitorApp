package br.com.nyfari.fusionmonitorapp.storage

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import br.com.nyfari.fusionmonitorapp.protocol.ProtocolConstants

/**
 * Preferências não sensíveis de interface e comportamento do app (tela ligada, modo ambiente,
 * nome padrão do dispositivo e intervalo preferido em bateria).
 */
class AppPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var keepScreenOn: Boolean
        get() = prefs.getBoolean(KEY_KEEP_SCREEN_ON, true)
        set(value) = prefs.edit().putBoolean(KEY_KEEP_SCREEN_ON, value).apply()

    var ambientModeEnabled: Boolean
        get() = prefs.getBoolean(KEY_AMBIENT_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_AMBIENT_ENABLED, value).apply()

    var burnInProtectionEnabled: Boolean
        get() = prefs.getBoolean(KEY_BURNIN_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_BURNIN_ENABLED, value).apply()

    var batterySaverInterval: Boolean
        get() = prefs.getBoolean(KEY_BATTERY_SAVER, false)
        set(value) = prefs.edit().putBoolean(KEY_BATTERY_SAVER, value).apply()

    var preferredIntervalMs: Int
        get() = prefs.getInt(KEY_PREFERRED_INTERVAL_MS, ProtocolConstants.DEFAULT_INTERVAL_MS)
        set(value) = prefs.edit().putInt(KEY_PREFERRED_INTERVAL_MS, value).apply()

    var deviceName: String
        get() = prefs.getString(KEY_DEVICE_NAME, defaultDeviceModel())
            ?.takeIf { it.isNotBlank() } ?: defaultDeviceModel()
        set(value) = prefs.edit().putString(KEY_DEVICE_NAME, value.trim()).apply()

    private fun defaultDeviceModel(): String {
        val model = Build.MODEL?.trim().orEmpty()
        return if (model.isNotEmpty()) model.take(ProtocolConstants.MAX_DEVICE_NAME_LENGTH)
        else ProtocolConstants.DEFAULT_DEVICE_NAME
    }

    companion object {
        private const val PREFS_NAME = "nyfusion_ui_prefs"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_AMBIENT_ENABLED = "ambient_enabled"
        private const val KEY_BURNIN_ENABLED = "burnin_enabled"
        private const val KEY_BATTERY_SAVER = "battery_saver"
        private const val KEY_PREFERRED_INTERVAL_MS = "preferred_interval_ms"
        private const val KEY_DEVICE_NAME = "device_name"
    }
}
