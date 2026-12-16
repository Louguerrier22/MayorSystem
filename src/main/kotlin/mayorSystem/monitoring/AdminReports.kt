package mayorSystem.monitoring

import mayorSystem.MayorPlugin
import mayorSystem.data.StoreUnavailable
import mayorSystem.platform.paper.command.CommandContext
import mayorSystem.security.Perms
import mayorSystem.service.ActionResult
import org.incendo.cloud.permission.Permission

internal class AdminReports(private val ctx: CommandContext) {
    private val reports = ElectionReports(ctx.plugin)

    fun register() {
        report("simulate", Perms.ADMIN_ELECTION_ELECT, reports::simulate)
        report("performance", Perms.ADMIN_HEALTH_VIEW, reports::performance)
    }

    private fun report(name: String, permission: String, read: suspend () -> ActionResult) {
        ctx.cm.command(
            ctx.adminCommand(name, permission = Permission.of(permission)).handler { command ->
                val sender = command.sender().source()
                ctx.launchAction(sender) {
                    val denied = ActionResult.Rejected("errors.no_permission")
                    if (!sender.hasPermission(permission)) return@launchAction denied
                    val result = read()
                    if (sender.hasPermission(permission)) result else denied
                }
            }
        )
    }
}

internal class ElectionReports(private val plugin: MayorPlugin) {
    suspend fun simulate(): ActionResult {
        val unavailable = ActionResult.Rejected("public.loading")
        if (!plugin.isReady()) return unavailable
        val preview = try {
            plugin.termService.previewElection() ?: return unavailable
        } catch (_: StoreUnavailable) {
            return unavailable
        }
        val key = when {
            preview.runoffOpen -> "runoff_open"
            preview.finalists.isNotEmpty() -> "runoff"
            preview.winner == null -> "empty"
            preview.forced -> "forced"
            else -> "winner"
        }
        val placeholders = if (key == "runoff") mapOf("finalists" to preview.finalists.size.toString())
            else mapOf("winner" to preview.winner?.lastKnownName.orEmpty())
        return ActionResult.Success("admin.reports.$key", placeholders + ("term" to (preview.term + 1).toString()))
    }

    fun performance(): ActionResult {
        if (!plugin.hasStore()) return ActionResult.Rejected("public.loading")
        val store = plugin.store
        val stats = store.writeStats()
        return ActionResult.Success(
            "admin.reports.performance",
            mapOf(
                "backend" to store.backendId,
                "pending" to stats.pending.toString(),
                "completed" to stats.completed.toString(),
                "retries" to stats.retries.toString(),
                "failures" to stats.failures.toString(),
                "last_us" to stats.lastMicros.toString(),
                "max_us" to stats.maxMicros.toString()
            )
        )
    }
}
