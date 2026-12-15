package mayorSystem.system.ui

import mayorSystem.MayorPlugin
import mayorSystem.security.Perms
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import kotlinx.coroutines.launch

class AdminSettingsGeneralMenu(plugin: MayorPlugin) : Menu(plugin, "admin_settings_general") {

    override val title: Component get() = gc("menus.admin_settings_general.title")
    override val rows: Int = 4

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val s = plugin.settings
        val enabledItem = icon(
            if (s.enabled) Material.LIME_DYE else Material.RED_DYE,
            g("menus.admin_settings_general.plugin_enabled", mapOf("value" to booleanLabel(s.enabled))),
            listOf(g("menus.admin_settings_general.toggle_the_entire_system")) +
                optionsLore(
                    title = g("menus.admin_settings_general.disable_affects"),
                    options = s.enableOptions,
                    command = g("menus.admin_settings_general.admin_settings_enable_options")
                )
        )
        inv.setItem(13, enabledItem)
        setConfirm(13, enabledItem) { p, _ ->
            if (!requirePerm(p, Perms.ADMIN_SETTINGS_EDIT)) return@setConfirm
            val next = !s.enabled
            plugin.scope.launch(plugin.mainDispatcher) {
                dispatchResult(
                    p,
                    plugin.adminUseCases.settings.updateSettingsConfig(
                        p,
                        "enabled",
                        next,
                        "admin.settings.enabled_set",
                        mapOf("value" to next.toString())
                    ),
                    denyOnNonSuccess = true
                )
                plugin.gui.open(p, AdminSettingsGeneralMenu(plugin))
            }
        }

        val pauseItem = icon(
            if (s.pauseEnabled) Material.YELLOW_DYE else Material.GRAY_DYE,
            g("menus.admin_settings_general.pause_schedule", mapOf("value" to booleanLabel(s.pauseEnabled))),
            listOf(g("menus.admin_settings_general.freeze_elections_term_timers")) +
                optionsLore(
                    title = g("menus.admin_settings_general.pause_affects"),
                    options = s.pauseOptions,
                    command = g("menus.admin_settings_general.admin_settings_pause_options")
                )
        )
        inv.setItem(11, pauseItem)
        setConfirm(11, pauseItem) { p, _ ->
            if (!requirePerm(p, Perms.ADMIN_SETTINGS_EDIT)) return@setConfirm
            val next = !s.pauseEnabled
            plugin.scope.launch(plugin.mainDispatcher) {
                dispatchResult(
                    p,
                    plugin.adminUseCases.settings.updateSettingsConfig(
                        p,
                        "pause.enabled",
                        next,
                        "admin.settings.pause_enabled_set",
                        mapOf("value" to next.toString())
                    ),
                    denyOnNonSuccess = true
                )
                plugin.gui.open(p, AdminSettingsGeneralMenu(plugin))
            }
        }

        val publicItem = icon(
            if (s.publicEnabled) Material.LIME_DYE else Material.GRAY_DYE,
            g("menus.admin_settings_general.public_access", mapOf("value" to booleanLabel(s.publicEnabled))),
            listOf(g("menus.admin_settings_general.toggle_player_access_staff_unaffected"))
        )
        inv.setItem(15, publicItem)
        setConfirm(15, publicItem) { p, _ ->
            if (!requireAnyPerm(p, listOf(Perms.ADMIN_SETTINGS_EDIT, Perms.ADMIN_SYSTEM_TOGGLE))) return@setConfirm
            if (!s.enabled) {
                plugin.messages.msg(p, "admin.system.master_off")
                return@setConfirm
            }
            val next = !s.publicEnabled
            plugin.scope.launch(plugin.mainDispatcher) {
                dispatchResult(
                    p,
                    plugin.adminUseCases.settings.updateSettingsConfig(
                        p,
                        "public_enabled",
                        next,
                        "admin.settings.public_enabled_set",
                        mapOf("value" to next.toString())
                    ),
                    denyOnNonSuccess = true
                )
                plugin.gui.open(p, AdminSettingsGeneralMenu(plugin))
            }
        }

        val pauseOptionsItem = icon(
            Material.COMPARATOR,
            g("menus.admin_settings_general.pause_options"),
            listOf(g("menus.admin_settings_general.configure_what_pause_affects")) +
                optionsLore(
                    title = g("menus.admin_settings_general.current"),
                    options = s.pauseOptions,
                    command = g("menus.admin_settings_general.click_to_edit")
                )
        )
        inv.setItem(20, pauseOptionsItem)
        set(20, pauseOptionsItem) { p, _ ->
            if (!requirePerm(p, Perms.ADMIN_SETTINGS_EDIT)) return@set
            plugin.gui.open(p, AdminSettingsPauseOptionsMenu(plugin))
        }

        val enableOptionsItem = icon(
            Material.COMPARATOR,
            g("menus.admin_settings_general.enable_options"),
            listOf(g("menus.admin_settings_general.configure_what_disable_affects")) +
                optionsLore(
                    title = g("menus.admin_settings_general.current"),
                    options = s.enableOptions,
                    command = g("menus.admin_settings_general.click_to_edit")
                )
        )
        inv.setItem(22, enableOptionsItem)
        set(22, enableOptionsItem) { p, _ ->
            if (!requirePerm(p, Perms.ADMIN_SETTINGS_EDIT)) return@set
            plugin.gui.open(p, AdminSettingsEnableOptionsMenu(plugin))
        }

        val back = icon(Material.ARROW, g("menus.admin_settings_general.back"))
        inv.setItem(27, back)
        set(27, back) { p -> plugin.gui.open(p, AdminSettingsMenu(plugin)) }
    }

    private fun optionsLore(
        title: String,
        options: Set<mayorSystem.config.SystemGateOption>,
        command: String
    ): List<String> {
        val lines = mutableListOf<String>()
        lines += ""
        lines += "<gray>$title</gray>"
        if (options.isEmpty()) {
            lines += g("menus.admin_settings_general.label_none")
        } else {
            options.sortedBy { it.name }.forEach { opt ->
                lines += "<dark_gray>-</dark_gray> <white>${opt.name}</white> <gray>${g("menus.common.options.${opt.name.lowercase()}.description")}</gray>"
            }
        }
        lines += "<dark_gray>$command</dark_gray>"
        return lines
    }
}

