package mayorSystem.monitoring

import kotlinx.coroutines.launch
import mayorSystem.MayorPlugin
import mayorSystem.data.StoreUnavailable
import mayorSystem.platform.paper.command.CommandContext
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.incendo.cloud.paper.util.sender.Source
import org.incendo.cloud.suggestion.SuggestionProvider
import mayorSystem.security.Perms
import org.bukkit.command.CommandSender
import org.incendo.cloud.parser.standard.StringParser.stringParser
import org.incendo.cloud.permission.Permission

internal class DoctorCommands(private val ctx: CommandContext) {
    fun register() {
        ctx.cm.command(
            ctx.adminCommand("doctor", permission = Permission.of(Perms.ADMIN_HEALTH_VIEW))
                .required("player", stringParser(), SuggestionProvider.blockingStrings<Source> { command, _ ->
                    Bukkit.getOnlinePlayers().filter { visible(command.sender().source(), it) }
                        .map { it.name }.sortedBy { it.lowercase() }
                })
                .handler { command -> showEligibility(ctx.plugin, command.sender().source(), command.get("player")) }
        )
    }
}

private fun visible(sender: CommandSender, target: Player) =
    target.isOnline && (sender !is Player || sender.canSee(target))

internal fun showEligibility(plugin: MayorPlugin, sender: CommandSender, targetName: String) {
    if (!sender.hasPermission(Perms.ADMIN_HEALTH_VIEW)) {
        plugin.messages.msg(sender, "errors.no_permission")
        return
    }
    if (!plugin.isReady()) {
        plugin.messages.msg(sender, "public.loading")
        return
    }
    val target = (Bukkit.getPlayerExact(targetName)
        ?: Bukkit.getOnlinePlayers().firstOrNull { it.name.equals(targetName, ignoreCase = true) })
        ?.takeIf { visible(sender, it) }
    if (target == null) {
        plugin.messages.msg(sender, "admin.doctor.player_offline")
        return
    }

    plugin.scope.launch(plugin.mainDispatcher) {
        val lines = try {
            PlayerEligibilityDoctor(plugin).inspect(sender, target)
        } catch (_: StoreUnavailable) {
            null
        }
        when {
            sender is Player && !sender.isOnline -> return@launch
            !sender.hasPermission(Perms.ADMIN_HEALTH_VIEW) -> plugin.messages.msg(sender, "errors.no_permission")
            !visible(sender, target) -> plugin.messages.msg(sender, "admin.doctor.player_offline")
            lines == null -> plugin.messages.msg(sender, "public.loading")
            else -> for (line in lines) plugin.messages.msg(sender, "admin.doctor.${line.key}", line.placeholders)
        }
    }
}
