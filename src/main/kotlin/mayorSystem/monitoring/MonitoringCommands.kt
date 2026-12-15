package mayorSystem.monitoring

import mayorSystem.platform.paper.command.CommandContext
import mayorSystem.monitoring.ui.AdminAuditMenu
import mayorSystem.monitoring.ui.AdminHealthMenu
import mayorSystem.monitoring.ui.AdminMonitoringMenu
import mayorSystem.security.Perms
import org.incendo.cloud.permission.Permission

class MonitoringCommands(private val ctx: CommandContext) {
    fun register() {
        val plugin = ctx.plugin

        DoctorCommands(ctx).register()

        ctx.registerAdminMenu(
            "monitoring",
            permission = Permission.anyOf(
                Permission.of(Perms.ADMIN_AUDIT_VIEW),
                Permission.of(Perms.ADMIN_HEALTH_VIEW)
            )
        ) { AdminMonitoringMenu(plugin) }

        ctx.registerAdminMenu("audit", permission = Permission.of(Perms.ADMIN_AUDIT_VIEW)) { AdminAuditMenu(plugin) }
        ctx.registerAdminMenu("health", permission = Permission.of(Perms.ADMIN_HEALTH_VIEW)) { AdminHealthMenu(plugin) }
    }
}

