package mayorSystem.monitoring.ui

import mayorSystem.MayorPlugin
import mayorSystem.security.Perms
import mayorSystem.system.ui.AdminMenu
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory

class AdminMonitoringMenu(plugin: MayorPlugin) : Menu(plugin, "admin_monitoring") {

    override val title: Component get() = gc("menus.admin_monitoring.title")
    override val rows: Int = 3

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val canAudit = player.hasPermission(Perms.ADMIN_AUDIT_VIEW)
        val canHealth = player.hasPermission(Perms.ADMIN_HEALTH_VIEW)

        if (!canAudit && !canHealth) {
            inv.setItem(
                13,
                icon(
                    Material.BARRIER,
                    g("menus.admin_monitoring.no_permission"),
                    listOf(g("menus.admin_monitoring.you_do_not_have_access_to_monitoring"))
                )
            )
            val back = icon(Material.ARROW, g("menus.admin_monitoring.back"))
            inv.setItem(18, back)
            set(18, back) { p -> plugin.gui.open(p, AdminMenu(plugin)) }
            return
        }

        if (canAudit) {
            val audit = icon(
                Material.PAPER,
                g("menus.admin_monitoring.audit_log"),
                listOf(g("menus.admin_monitoring.review_and_export_admin_actions"))
            )
            inv.setItem(11, audit)
            set(11, audit) { p -> plugin.gui.open(p, AdminAuditMenu(plugin)) }
        }

        if (canHealth) {
            val health = icon(
                Material.SPYGLASS,
                g("menus.admin_monitoring.health_check"),
                listOf(g("menus.admin_monitoring.run_diagnostics_and_export_reports"))
            )
            inv.setItem(15, health)
            set(15, health) { p -> plugin.gui.open(p, AdminHealthMenu(plugin)) }
        }

        val back = icon(Material.ARROW, g("menus.admin_monitoring.back"))
        inv.setItem(18, back)
        set(18, back) { p -> plugin.gui.open(p, AdminMenu(plugin)) }
    }
}

