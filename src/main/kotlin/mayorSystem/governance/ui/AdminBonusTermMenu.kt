package mayorSystem.governance.ui

import mayorSystem.MayorPlugin
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory

/**
 * Bonus term configuration UI.
 *
 * Config keys:
 * term.bonus_term.enabled
 * term.bonus_term.every_x_terms
 * term.bonus_term.perks_per_bonus_term
 */
class AdminBonusTermMenu(plugin: MayorPlugin) : Menu(plugin, "admin_bonus_term") {

    override val title: Component get() = gc("menus.admin_bonus_term.title")
    override val rows: Int = 3

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val enabled = plugin.config.getBoolean("term.bonus_term.enabled", false)
        val everyX = plugin.config.getInt("term.bonus_term.every_x_terms", 4).coerceAtLeast(1)
        val perksPerBonus = plugin.config.getInt("term.bonus_term.perks_per_bonus_term", plugin.settings.perksPerTerm).coerceAtLeast(1)
        val normalPerks = plugin.config.getInt("term.perks_per_term", 2).coerceAtLeast(1)

        inv.setItem(
            4,
            icon(
                Material.NETHER_STAR,
                g("menus.admin_bonus_term.bonus_term_rules"),
                listOf(
                    g(
                        "menus.admin_bonus_term.enabled",
                        mapOf("state" to if (enabled) g("menus.admin_bonus_term.label_true") else g("menus.admin_bonus_term.label_false"))
                    ),
                    g("menus.admin_bonus_term.every_x_terms", mapOf("every_x" to everyX.toString())),
                    g("menus.admin_bonus_term.perks_on_bonus_term", mapOf("perks_per_bonus" to perksPerBonus.toString())),
                    g("menus.admin_bonus_term.normal_perks", mapOf("normal_perks" to normalPerks.toString())),
                    "",
                    g("menus.admin_bonus_term.click_the_buttons_below_to_change_values")
                )
            )
        )

        val toggleItem = icon(
            if (enabled) Material.LIME_DYE else Material.GRAY_DYE,
            g("menus.admin_bonus_term.toggle_bonus_terms"),
            listOf(g("menus.admin_bonus_term.click_to_toggle"))
        )
        inv.confirmButton(11, toggleItem) { p, _ ->
            val next = !enabled
            saveSettingAndReopen(p, "term.bonus_term.enabled", next, "admin.settings.bonus_enabled_set") {
                AdminBonusTermMenu(plugin)
            }
        }

        val everyItem = icon(
            Material.CLOCK,
            g("menus.admin_bonus_term.every_x_terms_2", mapOf("every_x" to everyX.toString())),
            listOf(
                g("menus.admin_bonus_term.left_click_1"),
                g("menus.admin_bonus_term.right_click_1"),
                g("menus.admin_bonus_term.shift_left_5"),
                g("menus.admin_bonus_term.shift_right_5")
            )
        )
        inv.confirmButton(13, everyItem) { p, click ->
            val delta = when (click) {
                ClickType.SHIFT_LEFT -> 5
                ClickType.SHIFT_RIGHT -> -5
                ClickType.RIGHT -> -1
                else -> 1
            }
            val next = (everyX + delta).coerceAtLeast(1)
            saveSettingAndReopen(p, "term.bonus_term.every_x_terms", next, "admin.settings.bonus_every_set") {
                AdminBonusTermMenu(plugin)
            }
        }

        val perksItem = icon(
            Material.DIAMOND,
            g("menus.admin_bonus_term.bonus_perks", mapOf("perks_per_bonus" to perksPerBonus.toString())),
            listOf(
                g("menus.admin_bonus_term.left_click_1"),
                g("menus.admin_bonus_term.right_click_1"),
                g("menus.admin_bonus_term.shift_left_5"),
                g("menus.admin_bonus_term.shift_right_5"),
                "",
                g("menus.admin_bonus_term.normal_perks_per_term", mapOf("normal_perks" to normalPerks.toString()))
            )
        )
        inv.confirmButton(15, perksItem) { p, click ->
            val delta = when (click) {
                ClickType.SHIFT_LEFT -> 5
                ClickType.SHIFT_RIGHT -> -5
                ClickType.RIGHT -> -1
                else -> 1
            }
            val next = (perksPerBonus + delta).coerceAtLeast(1)
            saveSettingAndReopen(p, "term.bonus_term.perks_per_bonus_term", next, "admin.settings.bonus_perks_set") {
                AdminBonusTermMenu(plugin)
            }
        }

        inv.setItem(18, icon(Material.ARROW, g("menus.admin_bonus_term.back")))
        set(18, inv.getItem(18)!!) { p, _ -> plugin.gui.open(p, GovernanceSettingsMenu(plugin)) }
    }
}

