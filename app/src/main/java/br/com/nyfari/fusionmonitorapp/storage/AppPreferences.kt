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

    /**
     * Tela padrão ao abrir o app: [START_MODE_LIST], [START_MODE_SINGLE] ou [START_MODE_MULTI].
     */
    var startScreenMode: String
        get() = prefs.getString(KEY_START_SCREEN_MODE, START_MODE_LIST) ?: START_MODE_LIST
        set(value) = prefs.edit().putString(KEY_START_SCREEN_MODE, value).apply()

    /**
     * Último `serverId` aberto no painel individual (usado quando [startScreenMode] é [START_MODE_SINGLE]).
     */
    var lastSinglePcServerId: String?
        get() = prefs.getString(KEY_LAST_SINGLE_SERVER_ID, null)?.takeIf { it.isNotBlank() }
        set(value) {
            if (value.isNullOrBlank()) {
                prefs.edit().remove(KEY_LAST_SINGLE_SERVER_ID).apply()
            } else {
                prefs.edit().putString(KEY_LAST_SINGLE_SERVER_ID, value.trim()).apply()
            }
        }

    /**
     * Quantidade manual de cartões no monitor Multi-PC (`0` = automático conforme PCs online, ou `1..3`).
     */
    var multiPcVisibleSlots: Int
        get() = prefs.getInt(KEY_MULTI_PC_VISIBLE_SLOTS, 0).coerceIn(0, 3)
        set(value) = prefs.edit().putInt(KEY_MULTI_PC_VISIBLE_SLOTS, value.coerceIn(0, 3)).apply()

    /**
     * Identidades (`serverId`) escolhidas manualmente pelo usuário para exibição no monitor Multi-PC
     * quando há mais de 3 computadores pareados. Lista vazia indica seleção automática (3 primeiros online).
     */
    var multiPcSelectedServerIds: List<String>
        get() {
            val raw = prefs.getString(KEY_MULTI_PC_SELECTED_IDS, null).orEmpty()
            if (raw.isBlank()) return emptyList()
            return raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        }
        set(value) {
            val clean = value.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (clean.isEmpty()) {
                prefs.edit().remove(KEY_MULTI_PC_SELECTED_IDS).apply()
            } else {
                prefs.edit().putString(KEY_MULTI_PC_SELECTED_IDS, clean.joinToString(",")).apply()
            }
        }

    private fun defaultDeviceModel(): String {
        val model = Build.MODEL?.trim().orEmpty()
        return if (model.isNotEmpty()) model.take(ProtocolConstants.MAX_DEVICE_NAME_LENGTH)
        else ProtocolConstants.DEFAULT_DEVICE_NAME
    }

    companion object {
        const val START_MODE_LIST = "list"
        const val START_MODE_SINGLE = "single"
        const val START_MODE_MULTI = "multi"

        private const val PREFS_NAME = "nyfusion_ui_prefs"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_AMBIENT_ENABLED = "ambient_enabled"
        private const val KEY_BURNIN_ENABLED = "burnin_enabled"
        private const val KEY_BATTERY_SAVER = "battery_saver"
        private const val KEY_PREFERRED_INTERVAL_MS = "preferred_interval_ms"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_START_SCREEN_MODE = "start_screen_mode"
        private const val KEY_LAST_SINGLE_SERVER_ID = "last_single_server_id"
        private const val KEY_MULTI_PC_VISIBLE_SLOTS = "multi_pc_visible_slots"
        private const val KEY_MULTI_PC_SELECTED_IDS = "multi_pc_selected_ids"
    }
}
