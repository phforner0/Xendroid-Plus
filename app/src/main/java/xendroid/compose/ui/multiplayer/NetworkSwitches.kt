package xendroid.compose.ui.multiplayer

import xendroid.compose.settings.Setting
import xendroid.compose.settings.SettingsSchema
import xendroid.compose.settings.SettingsViewModel

/**
 * Turns Xbox Live on in the global config and writes it at once: networking on, netplay mode = 2,
 * and System Link off so both transports never conflict in split-brain.
 */
fun enableXboxLive(settingsVm: SettingsViewModel) {
    (SettingsSchema.byKey["Kernel|network_enabled"] as? Setting.Bool)?.let { settingsVm.onBoolChanged(it, true) }
    (SettingsSchema.byKey["Live|network_mode"] as? Setting.ListChoice)?.let { settingsVm.onListChanged(it, "2") }
    (SettingsSchema.byKey["Network|systemlink"] as? Setting.Bool)?.let { settingsVm.onBoolChanged(it, false) }
    settingsVm.flush()
}

/**
 * Turns System Link on in the global config and forces `Live|network_mode` to `1` (LAN) so Xbox
 * Live (`2`) is never left active alongside System Link.
 */
fun enableSystemLink(settingsVm: SettingsViewModel, mode: String? = null, flush: Boolean = true) {
    (SettingsSchema.byKey["Kernel|network_enabled"] as? Setting.Bool)?.let { settingsVm.onBoolChanged(it, true) }
    (SettingsSchema.byKey["Network|systemlink"] as? Setting.Bool)?.let { settingsVm.onBoolChanged(it, true) }
    (SettingsSchema.byKey["Live|network_mode"] as? Setting.ListChoice)?.let { settingsVm.onListChanged(it, "1") }
    if (mode != null) {
        (SettingsSchema.byKey["Network|systemlink_mode"] as? Setting.ListChoice)?.let {
            settingsVm.onListChanged(it, mode)
        }
    }
    if (flush) settingsVm.flush()
}
