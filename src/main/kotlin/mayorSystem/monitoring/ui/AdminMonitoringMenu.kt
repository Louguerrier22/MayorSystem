package mayorSystem.monitoring.ui

import mayorSystem.MayorPlugin
import mayorSystem.monitoring.ElectionReports
import mayorSystem.monitoring.showEligibility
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
            inv.info(13, Material.BARRIER,
                g("menus.admin_monitoring.no_permission"),
                g("menus.admin_monitoring.you_do_not_have_access_to_monitoring")
            )
            inv.link(18, Material.ARROW, g("menus.admin_monitoring.back")) { AdminMenu(plugin) }
            return
        }

        if (canAudit) {
            inv.link(11, Material.PAPER,
                g("menus.admin_monitoring.audit_log"),
                g("menus.admin_monitoring.review_and_export_admin_actions")
            ) { AdminAuditMenu(plugin) }
        }

        if (canHealth) {
            inv.button(13, iconCfg(Material.PLAYER_HEAD, "menus.admin_monitoring.doctor")) { admin ->
                if (!requirePerm(admin, Perms.ADMIN_HEALTH_VIEW)) return@button
                plugin.gui.openAnvilPrompt(admin, gc("menus.admin_monitoring.player_prompt"), admin.name) { who, name ->
                    if (name.isNullOrBlank()) plugin.gui.open(who, AdminMonitoringMenu(plugin))
                    else showEligibility(plugin, who, name.trim())
                }
            }
            inv.button(22, iconCfg(Material.COMPARATOR, "menus.admin_monitoring.performance")) { admin ->
                if (!requirePerm(admin, Perms.ADMIN_HEALTH_VIEW)) return@button
                admin.closeInventory()
                dispatchResult(admin, ElectionReports(plugin).performance())
            }
            inv.link(15, Material.SPYGLASS,
                g("menus.admin_monitoring.health_check"),
                g("menus.admin_monitoring.run_diagnostics_and_export_reports")
            ) { AdminHealthMenu(plugin) }
        }

        inv.link(18, Material.ARROW, g("menus.admin_monitoring.back")) { AdminMenu(plugin) }
    }
}

