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

class AdminSettingsEnableOptionsMenu(plugin: MayorPlugin) : Menu(plugin, "admin_settings_enable_options") {

    override val title: Component get() = gc("menus.admin_settings_enable_options.title")
    override val rows: Int = 4

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        inv.setItem(
            4,
            icon(
                Material.LEVER,
                g("menus.admin_settings_enable_options.enable_options"),
                listOf(g("menus.admin_settings_enable_options.choose_what_the_disable_toggle_affects"))
            )
        )

        val options = SystemGateOption.values()
        val slots = intArrayOf(10, 11, 12, 13, 14)
        for (i in options.indices) {
            if (i >= slots.size) break
            val opt = options[i]
            val enabled = plugin.settings.enableOptions.contains(opt)
            val label = g("menus.common.options.${opt.name.lowercase()}.label")
            val status = if (enabled) g("menus.admin_settings_enable_options.included") else g("menus.admin_settings_enable_options.excluded")
            val item = icon(
                materialFor(opt, enabled),
                if (enabled) "<green>$label</green>" else "<gray>$label</gray>",
                listOf(
                    "<gray>${g("menus.common.options.${opt.name.lowercase()}.description")}</gray>",
                    "",
                    g("menus.admin_settings_enable_options.when_disabled", mapOf("status" to status)),
                    g("menus.admin_settings_enable_options.click_to_toggle")
                )
            )
            inv.setItem(slots[i], item)
            setConfirm(slots[i], item) { p, _ ->
                if (!requirePerm(p, Perms.ADMIN_SETTINGS_EDIT)) return@setConfirm
                val next = plugin.settings.enableOptions.toMutableSet()
                if (next.contains(opt)) next.remove(opt) else next.add(opt)
                val list = next.map { it.name }.sorted()
                val state = if (next.contains(opt)) "ENABLED" else "DISABLED"
                plugin.scope.launch(plugin.mainDispatcher) {
                    val result = plugin.adminUseCases.settings.updateSettingsConfig(
                        p,
                        "enable_options",
                        list,
                        "admin.settings.enable_options_set",
                        mapOf("option" to opt.name, "state" to state)
                    )
                    dispatchResult(p, result, denyOnNonSuccess = true)
                    if (result.isSuccess) {
                        plugin.gui.open(p, AdminSettingsEnableOptionsMenu(plugin))
                    }
                }
            }
        }

        val back = icon(Material.ARROW, g("menus.admin_settings_enable_options.back"))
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

