package mayorSystem.system.ui

import mayorSystem.MayorPlugin
import mayorSystem.security.Perms
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory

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
        inv.confirmButton(13, enabledItem) { p, _ ->
            if (!requirePerm(p, Perms.ADMIN_SETTINGS_EDIT)) return@confirmButton
            val next = !s.enabled
            saveSettingAndReopen(p, "enabled", next, "admin.settings.enabled_set") {
                AdminSettingsGeneralMenu(plugin)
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
        inv.confirmButton(11, pauseItem) { p, _ ->
            if (!requirePerm(p, Perms.ADMIN_SETTINGS_EDIT)) return@confirmButton
            val next = !s.pauseEnabled
            saveSettingAndReopen(p, "pause.enabled", next, "admin.settings.pause_enabled_set") {
                AdminSettingsGeneralMenu(plugin)
            }
        }

        val publicItem = icon(
            if (s.publicEnabled) Material.LIME_DYE else Material.GRAY_DYE,
            g("menus.admin_settings_general.public_access", mapOf("value" to booleanLabel(s.publicEnabled))),
            listOf(g("menus.admin_settings_general.toggle_player_access_staff_unaffected"))
        )
        inv.confirmButton(15, publicItem) { p, _ ->
            if (!requireAnyPerm(p, listOf(Perms.ADMIN_SETTINGS_EDIT, Perms.ADMIN_SYSTEM_TOGGLE))) return@confirmButton
            if (!s.enabled) {
                plugin.messages.msg(p, "admin.system.master_off")
                return@confirmButton
            }
            val next = !s.publicEnabled
            saveSettingAndReopen(p, "public_enabled", next, "admin.settings.public_enabled_set") {
                AdminSettingsGeneralMenu(plugin)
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
        inv.button(20, pauseOptionsItem) { p, _ ->
            if (!requirePerm(p, Perms.ADMIN_SETTINGS_EDIT)) return@button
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
        inv.button(22, enableOptionsItem) { p, _ ->
            if (!requirePerm(p, Perms.ADMIN_SETTINGS_EDIT)) return@button
            plugin.gui.open(p, AdminSettingsEnableOptionsMenu(plugin))
        }

        inv.link(27, Material.ARROW, g("menus.admin_settings_general.back")) { AdminSettingsMenu(plugin) }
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

