package mayorSystem.system.ui

import mayorSystem.MayorPlugin
import mayorSystem.config.SystemGateOption
import mayorSystem.security.Perms
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import kotlinx.coroutines.launch

class AdminSettingsPauseOptionsMenu(plugin: MayorPlugin) : Menu(plugin, "admin_settings_pause_options") {

    override val title: Component get() = gc("menus.admin_settings_pause_options.title")
    override val rows: Int = 4

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        inv.setItem(
            4,
            icon(
                Material.CLOCK,
                g("menus.admin_settings_pause_options.pause_options"),
                listOf(g("menus.admin_settings_pause_options.choose_what_the_pause_toggle_affects"))
            )
        )

        val options = SystemGateOption.values()
        val slots = intArrayOf(10, 11, 12, 13, 14)
        for (i in options.indices) {
            if (i >= slots.size) break
            val opt = options[i]
            val enabled = plugin.settings.pauseOptions.contains(opt)
            val label = g("menus.common.options.${opt.name.lowercase()}.label")
            val status = if (enabled) g("menus.admin_settings_pause_options.included") else g("menus.admin_settings_pause_options.excluded")
            val item = icon(
                materialFor(opt, enabled),
                if (enabled) "<green>$label</green>" else "<gray>$label</gray>",
                listOf(
                    "<gray>${g("menus.common.options.${opt.name.lowercase()}.description")}</gray>",
                    "",
                    g("menus.admin_settings_pause_options.when_paused", mapOf("status" to status)),
                    g("menus.admin_settings_pause_options.click_to_toggle")
                )
            )
            inv.setItem(slots[i], item)
            setConfirm(slots[i], item) { p, _ ->
                if (!requirePerm(p, Perms.ADMIN_SETTINGS_EDIT)) return@setConfirm
                val next = plugin.settings.pauseOptions.toMutableSet()
                if (next.contains(opt)) next.remove(opt) else next.add(opt)
                val list = next.map { it.name }.sorted()
                val state = if (next.contains(opt)) "ENABLED" else "DISABLED"
                plugin.scope.launch(plugin.mainDispatcher) {
                    dispatchResult(
                        p,
                        plugin.adminUseCases.settings.updateSettingsConfig(
                            p,
                            "pause.options",
                            list,
                            "admin.settings.pause_options_set",
                            mapOf("option" to opt.name, "state" to state)
                        ),
                        denyOnNonSuccess = true
                    )
                    plugin.gui.open(p, AdminSettingsPauseOptionsMenu(plugin))
                }
            }
        }

        val back = icon(Material.ARROW, g("menus.admin_settings_pause_options.back"))
        inv.setItem(27, back)
        set(27, back) { p -> plugin.gui.open(p, AdminSettingsGeneralMenu(plugin)) }
    }

    private fun materialFor(option: SystemGateOption, enabled: Boolean): Material {
        val base = when (option) {
            SystemGateOption.SCHEDULE -> Material.CLOCK
            SystemGateOption.ACTIONS -> Material.IRON_SWORD
            SystemGateOption.PERKS -> Material.POTION
            SystemGateOption.MAYOR_NPC -> Material.ARMOR_STAND
            SystemGateOption.BROADCASTS -> Material.NOTE_BLOCK
        }
        return if (enabled) base else Material.GRAY_DYE
    }
}

