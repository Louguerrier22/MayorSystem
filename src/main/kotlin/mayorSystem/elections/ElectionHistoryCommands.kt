package mayorSystem.elections

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import mayorSystem.data.StoreUnavailable
import mayorSystem.data.store.PastElection
import mayorSystem.platform.paper.command.CommandContext
import mayorSystem.security.Perms
import org.bukkit.entity.Player
import org.incendo.cloud.parser.standard.IntegerParser.integerParser
import org.incendo.cloud.permission.Permission
import java.time.Duration
import java.time.Instant
import java.util.UUID

internal class ElectionHistoryCommands(private val ctx: CommandContext) {
    private val plugin = ctx.plugin
    private val readSlot = Semaphore(1)

    private data class Line(val key: String, val values: Map<String, String> = emptyMap())

    private data class HallEntry(val winner: PastElection.Winner, val latestTerm: Int, val wins: Int)

    fun register() {
        registerView("history", ::historyPage)
        registerView("halloffame", ::hallPage)
    }

    private fun registerView(literal: String, buildPage: (Int, List<PastElection>) -> List<Line>) {
        ctx.cm.command(
            ctx.rootCommandBuilder().literal(literal)
                .permission(Permission.of(Perms.USE))
                .optional("page", integerParser(1))
                .handler { command ->
                    ctx.withPlayer(command.sender().source()) { player ->
                        if (!ctx.checkPublicAccess(player)) return@withPlayer
                        if (ctx.checkCooldown(player, "electionHistory", Duration.ofSeconds(2))) return@withPlayer
                        readHistory(player, command.getOrDefault("page", 1), buildPage)
                    }
                }
        )
    }

    private fun readHistory(player: Player, page: Int, buildPage: (Int, List<PastElection>) -> List<Line>) {
        plugin.scope.launch(plugin.mainDispatcher) {
            if (!player.isOnline || !player.hasPermission(Perms.USE) || !ctx.checkPublicAccess(player)) return@launch
            if (!readSlot.tryAcquire()) {
                ctx.msg(player, "election_history.retry")
                return@launch
            }
            try {
                val store = plugin.store
                val settings = plugin.settings
                val currentTerm = plugin.termService.previewTimeline(Instant.now(), store.highestWinnerTermOrNull()).first
                val vacancy = plugin.config.getConfigurationSection("admin.election_terminal_vacant")
                val vacantTerms = vacancy?.getKeys(false).orEmpty().mapNotNull { key ->
                    key.toIntOrNull()?.takeIf { vacancy?.getBoolean(key) == true }
                }.toSet()

                val lines = withContext(Dispatchers.Default) {
                    buildPage(page, store.pastElections(currentTerm, vacantTerms))
                }

                if (!player.isOnline || !player.hasPermission(Perms.USE) || !ctx.checkPublicAccess(player)) return@launch
                if (plugin.store !== store || plugin.settings !== settings ||
                    plugin.termService.previewTimeline(Instant.now(), store.highestWinnerTermOrNull()).first != currentTerm
                ) {
                    ctx.msg(player, "election_history.retry")
                    return@launch
                }
                lines.forEach { line -> ctx.msg(player, line.key, line.values) }
            } catch (_: StoreUnavailable) {
                if (player.isOnline) ctx.msg(player, "election_history.retry")
            } finally {
                readSlot.release()
            }
        }
    }

    private fun historyPage(page: Int, records: List<PastElection>): List<Line> =
        reportPage(page, records, "election_history") { _, term ->
            val key = when {
                term.winner == null -> "vacant"
                term.winner.name.isNullOrBlank() -> "unnamed"
                else -> "row"
            }
            Line("election_history.$key", mapOf(
                "term" to (term.term + 1).toString(),
                "candidates" to term.candidates.toString(),
                "ballots" to term.ballots.toString(),
                "name" to term.winner?.name.orEmpty().take(64)
            ))
        }

    private fun hallPage(page: Int, records: List<PastElection>): List<Line> {
        val byWinner = mutableMapOf<UUID, HallEntry>()
        for (record in records) {
            val winner = record.winner ?: continue
            byWinner.compute(winner.id) { _, prior ->
                prior?.copy(wins = prior.wins + 1) ?: HallEntry(winner, record.term, 1)
            }
        }
        val leaders = byWinner.values.sortedWith(compareByDescending(HallEntry::wins).thenByDescending(HallEntry::latestTerm))
        return reportPage(page, leaders, "election_hall") { index, entry ->
            val key = if (entry.winner.name.isNullOrBlank()) "unnamed" else "row"
            Line("election_hall.$key", mapOf(
                "rank" to (index + 1).toString(),
                "name" to entry.winner.name.orEmpty().take(64),
                "wins" to entry.wins.toString(),
                "term" to (entry.latestTerm + 1).toString()
            ))
        }
    }

    private fun <T> reportPage(
        page: Int,
        entries: List<T>,
        section: String,
        row: (Int, T) -> Line
    ): List<Line> {
        if (entries.isEmpty()) return listOf(Line("$section.empty"))
        val pages = 1 + (entries.size - 1) / PAGE_SIZE
        if (page !in 1..pages) {
            return listOf(Line("election_history.invalid_page", mapOf("pages" to pages.toString())))
        }

        val start = (page - 1) * PAGE_SIZE
        val pageEntries = entries.subList(start, start + minOf(PAGE_SIZE, entries.size - start))
        return buildList {
            add(Line("$section.header", mapOf("page" to page.toString(), "pages" to pages.toString())))
            pageEntries.forEachIndexed { index, entry -> add(row(start + index, entry)) }
        }
    }

    private companion object {
        const val PAGE_SIZE = 6
    }
}
