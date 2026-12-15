package mayorSystem.maintenance

import mayorSystem.platform.paper.command.CommandContext
import mayorSystem.maintenance.ui.AdminDebugMenu
import mayorSystem.security.Perms
import org.bukkit.entity.Player
import org.incendo.cloud.permission.Permission

class MaintenanceCommands(private val ctx: CommandContext) {
    fun register() {
        val plugin = ctx.plugin
        val cm = ctx.cm

        val menuPermission = Permission.anyOf(
            Permission.of(Perms.ADMIN_MAINTENANCE_RELOAD),
            Permission.of(Perms.ADMIN_MAINTENANCE_DEBUG),
            Permission.of(Perms.ADMIN_SETTINGS_RELOAD)
        )
        ctx.registerAdminMenu("maintenance", permission = menuPermission) { AdminDebugMenu(plugin) }

        // Legacy debug menu
        ctx.registerAdminMenu("debug", permission = menuPermission) { AdminDebugMenu(plugin) }

        val reloadPermission = Permission.anyOf(
            Permission.of(Perms.ADMIN_MAINTENANCE_RELOAD),
            Permission.of(Perms.ADMIN_SETTINGS_RELOAD)
        )
        for (route in listOf(arrayOf("settings", "reload"), arrayOf("reload"))) {
            cm.command(
                ctx.adminCommand(*route, permission = reloadPermission).handler { command ->
                    val sender = command.sender().source()
                    ctx.launchAction(sender) {
                        plugin.adminUseCases.settings.reload(sender as? Player)
                    }
                }
            )
        }
        cm.command(
            ctx.adminCommand("validate", permission = reloadPermission).handler { command ->
                val sender = command.sender().source()
                ctx.launchAction(sender) {
                    plugin.validateConfiguration {
                        sender.hasPermission(Perms.ADMIN_MAINTENANCE_RELOAD) ||
                            sender.hasPermission(Perms.ADMIN_SETTINGS_RELOAD)
                    }
                }
            }
        )
    }
}

