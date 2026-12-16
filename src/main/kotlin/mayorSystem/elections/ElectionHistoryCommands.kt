package mayorSystem.elections

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import mayorSystem.MayorPlugin
import mayorSystem.config.SystemGateOption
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

    private data class Line(val key: String, val values: Map<String, String> = emptyMap())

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
                        val page = command.getOrDefault("page", 1)
                        readElectionHistory(plugin, player, build = { buildPage(page, it) }) { lines ->
                            lines.forEach { line -> ctx.msg(player, line.key, line.values) }
                        }
                    }
                }
        )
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
        val leaders = electionHallLeaders(records)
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

internal data class ElectionHallEntry(val winner: PastElection.Winner, val latestTerm: Int, val wins: Int)

internal fun electionHallLeaders(records: List<PastElection>): List<ElectionHallEntry> {
    val byWinner = mutableMapOf<UUID, ElectionHallEntry>()
    for (record in records) {
        val winner = record.winner ?: continue
        byWinner.compute(winner.id) { _, prior ->
            prior?.copy(wins = prior.wins + 1) ?: ElectionHallEntry(winner, record.term, 1)
        }
    }
    return byWinner.values.sortedWith(
        compareByDescending(ElectionHallEntry::wins).thenByDescending(ElectionHallEntry::latestTerm)
    )
}

private val historyReadSlot = Semaphore(1)

internal fun <T> readElectionHistory(
    plugin: MayorPlugin,
    player: Player,
    isRelevant: () -> Boolean = { true },
    build: (List<PastElection>) -> T,
    display: (T) -> Unit
) = plugin.scope.launch(plugin.mainDispatcher) {
    fun canDisplay(): Boolean {
        if (!player.isOnline || !isRelevant() || !player.hasPermission(Perms.USE)) return false
        val denial = when {
            !plugin.isReady() -> "public.loading"
            Perms.isAdmin(player) -> null
            plugin.settings.isDisabled(SystemGateOption.ACTIONS) -> "public.disabled"
            !plugin.settings.publicEnabled -> "public.closed"
            else -> null
        }
        if (denial != null) plugin.messages.msg(player, denial)
        return denial == null
    }

    if (!canDisplay()) return@launch
    if (!historyReadSlot.tryAcquire()) {
        plugin.messages.msg(player, "election_history.retry")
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

        val result = withContext(Dispatchers.Default) {
            build(store.pastElections(currentTerm, vacantTerms))
        }

        if (!canDisplay()) return@launch
        if (plugin.store !== store || plugin.settings !== settings ||
            plugin.termService.previewTimeline(Instant.now(), store.highestWinnerTermOrNull()).first != currentTerm
        ) {
            plugin.messages.msg(player, "election_history.retry")
            return@launch
        }
        display(result)
    } catch (_: StoreUnavailable) {
        if (canDisplay()) plugin.messages.msg(player, "election_history.retry")
    } finally {
        historyReadSlot.release()
    }
}
