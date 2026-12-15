package mayorSystem.system.ui

import mayorSystem.MayorPlugin
import mayorSystem.candidates.ui.AdminCandidatesMenu
import mayorSystem.elections.ui.AdminElectionMenu
import mayorSystem.maintenance.ui.AdminDebugMenu
import mayorSystem.monitoring.ui.AdminMonitoringMenu
import mayorSystem.perks.ui.AdminPerksMenu
import mayorSystem.security.Perms
import mayorSystem.ui.Menu
import mayorSystem.ui.menus.MainMenu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory

class AdminMenu(plugin: MayorPlugin) : Menu(plugin, "admin") {
    override val title: Component get() = gc("menus.admin.title")
    override val rows: Int = 5

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val canSettings = Perms.hasAny(player, Perms.ADMIN_SETTINGS_MENU_PERMS)
        val canElections = player.hasPermission(Perms.ADMIN_ELECTION_START)
                || player.hasPermission(Perms.ADMIN_ELECTION_END)
                || player.hasPermission(Perms.ADMIN_ELECTION_CLEAR)
                || player.hasPermission(Perms.ADMIN_ELECTION_ELECT)
                || player.hasPermission(Perms.ADMIN_ELECTION_FAKE_VOTES)
        val canCandidates = player.hasPermission(Perms.ADMIN_CANDIDATES_REMOVE)
                || player.hasPermission(Perms.ADMIN_CANDIDATES_RESTORE)
                || player.hasPermission(Perms.ADMIN_CANDIDATES_PROCESS)
                || player.hasPermission(Perms.ADMIN_CANDIDATES_APPLYBAN)
        val canPerks = player.hasPermission(Perms.ADMIN_PERKS_REFRESH)
                || player.hasPermission(Perms.ADMIN_PERKS_REQUESTS)
                || player.hasPermission(Perms.ADMIN_PERKS_CATALOG)
        val canMonitoring = player.hasPermission(Perms.ADMIN_AUDIT_VIEW)
                || player.hasPermission(Perms.ADMIN_HEALTH_VIEW)
        val canMaintenance = player.hasPermission(Perms.ADMIN_MAINTENANCE_RELOAD)
                || player.hasPermission(Perms.ADMIN_MAINTENANCE_DEBUG)
                || player.hasPermission(Perms.ADMIN_SETTINGS_RELOAD)

        if (canSettings) {
            inv.link(10, Material.REDSTONE_TORCH,
                g("menus.admin.settings"),
                g("menus.admin.system_and_configuration")
            ) { AdminSettingsMenu(plugin) }
        }

        if (canElections) {
            inv.link(12, Material.COMPARATOR,
                g("menus.admin.elections"),
                g("menus.admin.force_start_end_settings_and_overrides")
            ) { AdminElectionMenu(plugin) }
        }

        if (canCandidates) {
            inv.link(14, Material.NAME_TAG,
                g("menus.admin.candidates"),
                g("menus.admin.manage_candidate_status_and_bans")
            ) { AdminCandidatesMenu(plugin) }
        }

        if (canPerks) {
            inv.link(16, Material.BOOK, g("menus.admin.perks"), g("menus.admin.catalog_requests_and_refresh")) {
                AdminPerksMenu(plugin)
            }
        }

        if (canMonitoring) {
            inv.link(28, Material.SPYGLASS,
                g("menus.admin.monitoring"),
                g("menus.admin.audit_logs_and_health_checks")
            ) { AdminMonitoringMenu(plugin) }
        }

        if (canMaintenance) {
            inv.link(30, Material.ANVIL, g("menus.admin.maintenance"), g("menus.admin.reloads_and_admin_utilities")) {
                AdminDebugMenu(plugin)
            }
        }

        inv.setItem(40, icon(Material.ARROW, g("menus.admin.back")))
        set(40, inv.getItem(40)!!) { p -> plugin.gui.open(p, MainMenu(plugin)) }
    }
}

