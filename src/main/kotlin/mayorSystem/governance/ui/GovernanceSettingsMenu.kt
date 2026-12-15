package mayorSystem.governance.ui

import mayorSystem.MayorPlugin
import mayorSystem.config.MayorStepdownPolicy
import mayorSystem.config.TiePolicy
import mayorSystem.system.ui.AdminSettingsMenu
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory

class GovernanceSettingsMenu(plugin: MayorPlugin) : Menu(plugin, "governance_settings") {

    override val title: Component get() = gc("menus.governance_settings.title")
    override val rows: Int = 3

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val s = plugin.settings

        val bonus = icon(
            Material.NETHER_STAR,
            g("menus.governance_settings.bonus_terms"),
            listOf(
                g("menus.governance_settings.configure_bonus_term_cadence"),
                g("menus.governance_settings.and_extra_perks")
            )
        )
        inv.link(11, bonus) { AdminBonusTermMenu(plugin) }

        val mayorStepdownLabel = when (s.mayorStepdownPolicy) {
            MayorStepdownPolicy.OFF -> g("menus.governance_settings.label_off")
            MayorStepdownPolicy.NO_MAYOR -> g("menus.governance_settings.no_mayor")
            MayorStepdownPolicy.KEEP_MAYOR -> g("menus.governance_settings.keep_mayor")
        }
        val mayorStepdownItem = icon(
            Material.BELL,
            g("menus.governance_settings.mayor_step_down", mapOf("mayor_stepdown_label" to mayorStepdownLabel)),
            listOf(
                g("menus.governance_settings.allows_the_current_mayor_to_step_down"),
                g("menus.governance_settings.and_immediately_open_elections"),
                "",
                g("menus.governance_settings.off_disabled"),
                g("menus.governance_settings.no_mayor_clear_mayor_perks"),
                g("menus.governance_settings.keep_mayor_keep_until_new_term"),
                "",
                g("menus.governance_settings.click_to_cycle")
            )
        )
        inv.confirmButton(13, mayorStepdownItem) { p, click ->
            if (click != ClickType.LEFT) {
                denyClick()
                return@confirmButton
            }
            val next = s.mayorStepdownPolicy.next()
            saveSettingAndReopen(p, "election.mayor_stepdown", next.name, "admin.settings.mayor_stepdown_set") {
                GovernanceSettingsMenu(plugin)
            }
        }

        val policyLore = listOf(
            g("menus.governance_settings.left_next"),
            g("menus.governance_settings.right_previous"),
            "",
            g("menus.governance_settings.seeded_random_stable_random"),
            g("menus.governance_settings.incumbent_if_tied_incumbent_wins"),
            g("menus.governance_settings.earliest_application_earliest_apply_wins"),
            g("menus.governance_settings.alphabetical_a_z")
        )
        val policyItem = icon(
            Material.TARGET,
            g("menus.governance_settings.tie_policy", mapOf("value" to s.tiePolicy.name)),
            policyLore
        )
        inv.confirmButton(15, policyItem) { p, click ->
            val next: TiePolicy = when (click) {
                ClickType.LEFT -> s.tiePolicy.next()
                ClickType.RIGHT -> s.tiePolicy.prev()
                else -> {
                    denyClick()
                    return@confirmButton
                }
            }
            saveSettingAndReopen(p, "election.tie_policy", next.name, "admin.settings.tie_policy_set") {
                GovernanceSettingsMenu(plugin)
            }
        }

        inv.link(18, Material.ARROW, g("menus.governance_settings.back")) { AdminSettingsMenu(plugin) }
    }
}

