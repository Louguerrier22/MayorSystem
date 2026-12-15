package mayorSystem.maintenance.ui

import mayorSystem.MayorPlugin
import mayorSystem.security.Perms
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import kotlinx.coroutines.launch

class AdminResetElectionConfirmMenu(plugin: MayorPlugin) : Menu(plugin, "admin_reset_election_confirm") {

    override val title: Component get() = gc("menus.admin_reset_election_confirm.title")
    override val rows: Int = 3

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val canReset = player.hasPermission(Perms.ADMIN_MAINTENANCE_DEBUG)
        if (!canReset) {
            inv.setItem(
                13,
                icon(
                    Material.BARRIER,
                    g("menus.admin_reset_election_confirm.no_permission"),
                    listOf(g("menus.admin_reset_election_confirm.you_do_not_have_permission_to_reset"))
                )
            )
            val back = icon(Material.ARROW, g("menus.admin_reset_election_confirm.back"))
            inv.setItem(18, back)
            set(18, back) { p, _ -> plugin.gui.open(p, AdminDebugMenu(plugin)) }
            return
        }

        val info = icon(
            Material.BARRIER,
            g("menus.admin_reset_election_confirm.reset_elections"),
            listOf(
                g("menus.admin_reset_election_confirm.this_will_wipe_all_term_data"),
                g("menus.admin_reset_election_confirm.no_mayor_will_be_active")
            )
        )
        inv.setItem(13, info)

        // Cancel (left) / Confirm (right) — consistent confirmation layout
        val cancel = icon(Material.GRAY_DYE, g("menus.admin_reset_election_confirm.cancel"), listOf(g("menus.admin_reset_election_confirm.go_back")))
        inv.setItem(11, cancel)
        setDeny(11, cancel) { p, _ ->
            plugin.gui.open(p, AdminDebugMenu(plugin))
        }

        val confirm = icon(
            Material.LIME_DYE,
            g("menus.common.confirm.name"),
            listOf(g("menus.admin_reset_election_confirm.reset_term_data_now"))
        )
        inv.setItem(15, confirm)
        setConfirm(15, confirm) { p, _ ->
            p.closeInventory()
            // resetElectionTerms keeps database work on Dispatchers.IO internally; UI/config state stays on main.
            plugin.scope.launch(plugin.mainDispatcher) {
                val result = plugin.adminUseCases.elections.resetElectionTerms(p)
                dispatchResult(p, result, denyOnNonSuccess = true)
                if (result.isSuccess && p.isOnline) {
                    plugin.gui.open(p, AdminDebugMenu(plugin))
                }
            }
        }
    }
}

