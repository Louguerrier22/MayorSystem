package mayorSystem.elections.ui

import mayorSystem.MayorPlugin
import mayorSystem.system.ui.AdminSettingsMenu
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import kotlinx.coroutines.launch

class AdminElectionSettingsMenu(plugin: MayorPlugin) : Menu(plugin, "admin_election_settings") {

    override val title: Component get() = gc("menus.admin_election_settings.title")
    override val rows: Int = 3

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val s = plugin.settings

        val voteChangeItem = icon(
            if (s.allowVoteChange) Material.LIME_DYE else Material.RED_DYE,
            g("menus.admin_election_settings.allow_vote_changes", mapOf("value" to booleanLabel(s.allowVoteChange))),
            listOf(
                g("menus.admin_election_settings.if_enabled_players_can_change_their_vote"),
                g("menus.admin_election_settings.any_time_until_the_election_closes"),
                "",
                g("menus.admin_election_settings.click_to_toggle")
            )
        )
        inv.setItem(11, voteChangeItem)
        setConfirm(11, voteChangeItem) { p, _ ->
            plugin.scope.launch(plugin.mainDispatcher) {
                dispatchResult(
                    p,
                    plugin.adminUseCases.settings.toggleAllowVoteChange(p),
                    denyOnNonSuccess = true
                )
                plugin.gui.open(p, AdminElectionSettingsMenu(plugin))
            }
        }

        val reapplyItem = icon(
            if (s.stepdownAllowReapply) Material.LIME_DYE else Material.RED_DYE,
            g("menus.admin_election_settings.re_apply_after_step_down", mapOf("value" to booleanLabel(s.stepdownAllowReapply))),
            listOf(
                g("menus.admin_election_settings.if_enabled_players_who_step_down"),
                g("menus.admin_election_settings.can_re_apply_in_the_same_term"),
                "",
                g("menus.admin_election_settings.click_to_toggle")
            )
        )
        inv.setItem(15, reapplyItem)
        setConfirm(15, reapplyItem) { p, _ ->
            plugin.scope.launch(plugin.mainDispatcher) {
                dispatchResult(
                    p,
                    plugin.adminUseCases.settings.toggleStepdownAllowReapply(p),
                    denyOnNonSuccess = true
                )
                plugin.gui.open(p, AdminElectionSettingsMenu(plugin))
            }
        }

        val back = icon(Material.ARROW, g("menus.admin_election_settings.back"))
        inv.setItem(18, back)
        set(18, back) { p, _ -> plugin.gui.open(p, AdminSettingsMenu(plugin)) }
    }
}

