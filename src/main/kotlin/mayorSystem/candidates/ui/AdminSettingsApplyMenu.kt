package mayorSystem.candidates.ui

import mayorSystem.MayorPlugin
import mayorSystem.system.ui.AdminSettingsMenu
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory
import kotlinx.coroutines.launch

class AdminSettingsApplyMenu(plugin: MayorPlugin) : Menu(plugin, "admin_settings_apply") {

    override val title: Component get() = gc("menus.admin_settings_apply.title")
    override val rows: Int = 3

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val s = plugin.settings

        val playtimeItem = icon(
            Material.CLOCK,
            g("menus.admin_settings_apply.min_playtime_minutes", mapOf("value" to s.applyPlaytimeMinutes.toString())),
            listOf(g("menus.admin_settings_apply.left_right_60"), g("menus.admin_settings_apply.shift_300"))
        )
        inv.setItem(11, playtimeItem)
        setConfirm(11, playtimeItem) { p, click ->
            val delta = playtimeDelta(click)
            if (delta == 0) {
                denyClick()
                return@setConfirm
            }
            val next = (s.applyPlaytimeMinutes + delta).coerceAtLeast(0)
            plugin.scope.launch(plugin.mainDispatcher) {
                dispatchResult(
                    p,
                    plugin.adminUseCases.settings.updateSettingsConfig(
                        p,
                        "apply.playtime_minutes",
                        next,
                        "admin.settings.playtime_set",
                        mapOf("value" to next.toString())
                    ),
                    denyOnNonSuccess = true
                )
                plugin.gui.open(p, AdminSettingsApplyMenu(plugin))
            }
        }

        val costItem = icon(
            Material.EMERALD,
            g("menus.admin_settings_apply.apply_cost", mapOf("value" to s.applyCost.toString())),
            listOf(g("menus.admin_settings_apply.left_right_100"), g("menus.admin_settings_apply.shift_1000"))
        )
        inv.setItem(15, costItem)
        setConfirm(15, costItem) { p, click ->
            val delta = costDelta(click)
            if (delta == 0.0) {
                denyClick()
                return@setConfirm
            }
            val next = (s.applyCost + delta).coerceAtLeast(0.0)
            plugin.scope.launch(plugin.mainDispatcher) {
                dispatchResult(
                    p,
                    plugin.adminUseCases.settings.updateSettingsConfig(
                        p,
                        "apply.cost",
                        next,
                        "admin.settings.apply_cost_set",
                        mapOf("value" to next.toString())
                    ),
                    denyOnNonSuccess = true
                )
                plugin.gui.open(p, AdminSettingsApplyMenu(plugin))
            }
        }

        val back = icon(Material.ARROW, g("menus.admin_settings_apply.back"))
        inv.setItem(18, back)
        set(18, back) { p -> plugin.gui.open(p, AdminSettingsMenu(plugin)) }
    }

    private fun playtimeDelta(click: ClickType): Int = when (click) {
        ClickType.LEFT -> 60
        ClickType.RIGHT -> -60
        ClickType.SHIFT_LEFT -> 300
        ClickType.SHIFT_RIGHT -> -300
        else -> 0
    }

    private fun costDelta(click: ClickType): Double = when (click) {
        ClickType.LEFT -> 100.0
        ClickType.RIGHT -> -100.0
        ClickType.SHIFT_LEFT -> 1000.0
        ClickType.SHIFT_RIGHT -> -1000.0
        else -> 0.0
    }
}

