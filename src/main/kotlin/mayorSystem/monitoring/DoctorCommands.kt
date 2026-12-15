package mayorSystem.monitoring

import kotlinx.coroutines.launch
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
    private val doctor = PlayerEligibilityDoctor(ctx.plugin)

    fun register() {
        ctx.cm.command(
            ctx.adminCommand("doctor", permission = Permission.of(Perms.ADMIN_HEALTH_VIEW))
                .required("player", stringParser(), SuggestionProvider.blockingStrings<Source> { command, _ ->
                    Bukkit.getOnlinePlayers().filter { visible(command.sender().source(), it) }
                        .map { it.name }.sortedBy { it.lowercase() }
                })
                .handler { command -> report(command.sender().source(), command.get("player")) }
        )
    }

    private fun visible(sender: CommandSender, target: Player) =
        target.isOnline && (sender !is Player || sender.canSee(target))

    private fun report(sender: CommandSender, targetName: String) {
        if (!sender.hasPermission(Perms.ADMIN_HEALTH_VIEW)) {
            ctx.msg(sender, "errors.no_permission")
            return
        }
        if (!ctx.requireReady(sender)) return
        val target = ctx.findOnlinePlayer(targetName)?.takeIf { visible(sender, it) }
        if (target == null) {
            ctx.msg(sender, "admin.doctor.player_offline")
            return
        }

        ctx.plugin.scope.launch(ctx.plugin.mainDispatcher) {
            val lines = try {
                doctor.inspect(sender, target)
            } catch (_: StoreUnavailable) {
                null
            }
            when {
                sender is Player && !sender.isOnline -> return@launch
                !sender.hasPermission(Perms.ADMIN_HEALTH_VIEW) -> ctx.msg(sender, "errors.no_permission")
                !visible(sender, target) -> ctx.msg(sender, "admin.doctor.player_offline")
                lines == null -> ctx.msg(sender, "public.loading")
                else -> for (line in lines) ctx.msg(sender, "admin.doctor.${line.key}", line.placeholders)
            }
        }
    }
}
