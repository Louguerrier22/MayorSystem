package mayorSystem.elections

import mayorSystem.data.CandidateStatus
import mayorSystem.platform.paper.command.CommandContext
import mayorSystem.security.Perms
import mayorSystem.ui.menus.CandidateComparisonMenu
import org.bukkit.entity.Player
import org.incendo.cloud.parser.standard.StringParser.quotedStringParser
import org.incendo.cloud.permission.Permission
import java.time.Duration

internal class ElectionPlayerCommands(private val ctx: CommandContext) {
    private val plugin = ctx.plugin

    fun register() {
        ElectionHistoryCommands(ctx).register()
        registerComparison()
        registerReminders()
    }

    private fun registerComparison() {
        ctx.cm.command(
            ctx.rootCommandBuilder().literal("compare")
                .permission(Permission.of(Perms.USE))
                .required("first", quotedStringParser())
                .required("second", quotedStringParser())
                .handler { command ->
                    ctx.withPlayer(command.sender().source()) { player ->
                        if (!ctx.checkPublicAccess(player)) return@withPlayer
                        if (ctx.checkCooldown(player, "compareCandidates", Duration.ofSeconds(2))) return@withPlayer
                        compare(player, command.get("first"), command.get("second"))
                    }
                }
        )
    }

    private fun compare(player: Player, first: String, second: String) {
        if (first.equals(second, ignoreCase = true)) {
            ctx.msg(player, "election_comparison.distinct")
            return
        }
        val now = java.time.Instant.now()
        val term = plugin.voteAccess.currentElectionTerm(now)
        if (!plugin.voteAccess.isElectionOpen(now, term)) {
            ctx.msg(player, "public.vote_closed")
            return
        }
        val candidates = plugin.voteAccess.roundCandidates(term)
            .filter { it.status == CandidateStatus.ACTIVE }
        val left = candidates.singleOrNull { it.lastKnownName.equals(first, ignoreCase = true) }
        val right = candidates.singleOrNull { it.lastKnownName.equals(second, ignoreCase = true) }
        if (left == null || right == null) {
            ctx.msg(player, "election_comparison.unavailable")
            return
        }
        plugin.gui.open(player, CandidateComparisonMenu(plugin, term, left.uuid, right.uuid))
    }

    private fun registerReminders() {
        val command = ctx.rootCommandBuilder().literal("reminders")
        ctx.cm.command(command.permission(Permission.of(Perms.USE)).handler { context ->
            ctx.withPlayer(context.sender().source()) { player ->
                val key = if (plugin.voteReminders.isEnabled(player)) "enabled" else "disabled"
                ctx.msg(player, "election_reminder.$key")
            }
        })
        ctx.cm.command(command.literal("on").permission(Permission.of(Perms.VOTE)).handler { context ->
            ctx.withPlayer(context.sender().source()) { player ->
                if (!ctx.checkPublicAccess(player)) return@withPlayer
                plugin.voteReminders.setEnabled(player, true)
                ctx.msg(player, "election_reminder.enabled")
            }
        })
        ctx.cm.command(command.literal("off").permission(Permission.of(Perms.USE)).handler { context ->
            ctx.withPlayer(context.sender().source()) { player ->
                plugin.voteReminders.setEnabled(player, false)
                ctx.msg(player, "election_reminder.disabled")
            }
        })
    }
}
