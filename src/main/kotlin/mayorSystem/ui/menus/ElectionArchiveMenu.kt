package mayorSystem.ui.menus

import mayorSystem.MayorPlugin
import mayorSystem.data.store.PastElection
import mayorSystem.elections.electionHallLeaders
import mayorSystem.elections.readElectionHistory
import mayorSystem.messaging.MiniMessageSafety
import mayorSystem.ui.Menu
import mayorSystem.ui.borderedContentSlots
import mayorSystem.ui.menuPageCount
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack

internal fun openElectionArchive(plugin: MayorPlugin, player: Player, hall: Boolean) {
    openElectionArchivePage(plugin, player, hall, 0)
}

private fun openElectionArchivePage(plugin: MayorPlugin, player: Player, hall: Boolean, page: Int) {
    val origin = player.openInventory.topInventory
    val token = plugin.gui.viewToken(player)
    val size = if (hall) hallFirstPageSlots.size else historySlots.size
    readElectionHistory(plugin, player, isRelevant = {
        player.openInventory.topInventory == origin && plugin.gui.viewToken(player) === token
    }, build = { records ->
        if (hall) {
            electionArchivePage(electionHallLeaders(records), page, size).mapEntries { index, entry ->
                ArchiveCard(entry.winner, mapOf(
                    "rank" to (index + 1).toString(),
                    "term" to (entry.latestTerm + 1).toString(),
                    "wins" to entry.wins.toString()
                ))
            }
        } else {
            electionArchivePage(records, page, size).mapEntries { _, entry ->
                ArchiveCard(entry.winner, mapOf(
                    "term" to (entry.term + 1).toString(),
                    "candidates" to entry.candidates.toString(),
                    "ballots" to entry.ballots.toString()
                ))
            }
        }
    }) { archive ->
        plugin.gui.open(player, ElectionArchiveMenu(plugin, hall, archive))
    }
}

internal data class ElectionArchivePage<T>(
    val index: Int,
    val totalPages: Int,
    val start: Int,
    val entries: List<T>
) {
    fun <R> mapEntries(transform: (Int, T) -> R): ElectionArchivePage<R> =
        ElectionArchivePage(index, totalPages, start, entries.mapIndexed { offset, entry ->
            transform(start + offset, entry)
        })
}

internal fun <T> electionArchivePage(entries: List<T>, requested: Int, size: Int): ElectionArchivePage<T> {
    val totalPages = menuPageCount(entries.size, size)
    val page = requested.coerceIn(0, totalPages - 1)
    val start = page * size
    return ElectionArchivePage(page, totalPages, start, entries.subList(start, start + minOf(size, entries.size - start)))
}

private data class ArchiveCard(val winner: PastElection.Winner?, val values: Map<String, String>)

private const val ARCHIVE_ROWS = 5
private val historySlots = borderedContentSlots(ARCHIVE_ROWS)
internal val hallFirstPageSlots = listOf(
    4,
    12, 14,
    20, 22, 24,
    28, 30, 32, 34
)

internal val hallMedals = listOf(
    Material.GOLD_INGOT to "gold",
    Material.IRON_INGOT to "silver",
    Material.COPPER_INGOT to "bronze"
).mapIndexed { rank, (material, key) -> Triple(hallFirstPageSlots[rank] + 9, material, key) }

private class ElectionArchiveMenu(
    plugin: MayorPlugin,
    private val hall: Boolean,
    private val page: ElectionArchivePage<ArchiveCard>
) : Menu(plugin, "election_archive") {
    private val section = if (hall) "menus.election_hall" else "menus.election_archive"
    override val rows = ARCHIVE_ROWS
    override val title: Component
        get() = if (page.totalPages == 1) gc("$section.title") else gc("$section.title_page", mapOf(
            "page" to (page.index + 1).toString(),
            "total_pages" to page.totalPages.toString()
        ))

    override fun draw(player: Player, inv: Inventory) {
        border(inv)
        inv.back(36) { StatusMenu(plugin) }
        if (page.index > 0) {
            inv.button(39, icon(Material.ARROW, g("menus.election_archive.previous"))) { viewer: Player ->
                openElectionArchivePage(plugin, viewer, hall, page.index - 1)
            }
        }
        if (page.index + 1 < page.totalPages) {
            inv.button(41, icon(Material.ARROW, g("menus.election_archive.next"))) { viewer: Player ->
                openElectionArchivePage(plugin, viewer, hall, page.index + 1)
            }
        }
        if (page.entries.isEmpty()) {
            inv.setItem(22, iconCfg(Material.BOOK, "$section.empty"))
            return
        }

        val podium = hall && page.index == 0
        val slots = if (podium) hallFirstPageSlots else historySlots
        page.entries.forEachIndexed { index, card ->
            inv.setItem(slots[index], entryIcon(card))
        }
        if (podium) {
            hallMedals.take(page.entries.size).forEach { (slot, material, medal) ->
                inv.setItem(slot, icon(material, g("$section.podium.$medal")))
            }
        }
    }

    private fun entryIcon(card: ArchiveCard): ItemStack {
        val winner = card.winner
        val name = winner?.name?.takeIf { it.isNotBlank() }?.take(64)
        val values = if (name == null) card.values else card.values +
            ("name" to MiniMessageSafety.escapeUntrustedPlayerText(name))
        val label = when {
            winner == null -> g("$section.vacant", values)
            name == null -> g("$section.unnamed", values)
            else -> g("$section.winner", values)
        }
        val lore = gl("$section.stats", values)
        return when {
            winner == null -> icon(Material.PAPER, label, lore)
            name == null -> icon(Material.PLAYER_HEAD, label, lore)
            else -> playerHead(winner.id, name, label, lore)
        }
    }
}
