package mayorSystem.ui.menus

import mayorSystem.MayorPlugin
import mayorSystem.config.SystemGateOption
import mayorSystem.data.CandidateStatus
import mayorSystem.domain.election.RunoffRound
import mayorSystem.security.Perms
import mayorSystem.ui.Menu
import mayorSystem.ui.borderedContentSlots
import mayorSystem.ui.menuPageCount
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import java.time.Instant
import java.util.UUID

internal fun openCandidatePicker(plugin: MayorPlugin, player: Player) {
    if (!plugin.isReady() || !player.hasPermission(Perms.USE)) return
    val term = plugin.voteAccess.currentElectionTerm()
    plugin.gui.open(player, CandidatePickerMenu(plugin, term) { MainMenu(plugin) })
}

internal fun MayorPlugin.canCompareCandidates(player: Player, term: Int, round: RunoffRound?): Boolean {
    if (!isReady() || !player.hasPermission(Perms.USE)) return false
    if ((settings.isDisabled(SystemGateOption.ACTIONS) || !settings.publicEnabled) && !Perms.isAdmin(player)) {
        return false
    }
    val now = Instant.now()
    return voteAccess.currentElectionTerm(now) == term &&
        voteAccess.isElectionOpen(now, term) && store.runoff(term) == round
}

internal class CandidatePickerMenu(
    plugin: MayorPlugin,
    private val term: Int,
    private val round: RunoffRound? = plugin.store.runoff(term),
    private val first: UUID? = null,
    private val backTo: () -> Menu
) : Menu(plugin, "candidate_picker") {
    override val rows = 6
    override val title: Component get() = gc("menus.candidate_picker.title")
    private var page = 0

    override fun draw(player: Player, inv: Inventory) = prepareRender(player).draw(inv)

    override fun prepareRender(player: Player): InventoryRender {
        if (!plugin.canCompareCandidates(player, term, round)) return empty("closed")

        val candidates = plugin.voteAccess.roundCandidates(term).filter { it.status == CandidateStatus.ACTIVE }
        val selected = candidates.firstOrNull { it.uuid == first }
        if (first != null && selected == null) return empty("selection_changed", allowReset = true)
        if (candidates.size < 2) return empty(if (candidates.isEmpty()) "none" else "need_two")

        val choices = candidates.filter { it.uuid != first }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.lastKnownName })
        val slots = borderedContentSlots(rows)
        val pages = menuPageCount(choices.size, slots.size)
        page = page.coerceIn(0, pages - 1)
        val heading = gc("menus.candidate_picker.title_page", mapOf(
            "page" to (page + 1).toString(),
            "pages" to pages.toString()
        ))
        val shown = choices.drop(page * slots.size).take(slots.size)
        return InventoryRender(heading) { inv ->
            frame(inv, allowReset = first != null)
            val prompt = if (selected == null) g("menus.candidate_picker.choose_first") else
                g("menus.candidate_picker.choose_second", mapOf("name" to mmSafe(selected.lastKnownName)))
            inv.setItem(4, icon(Material.PAPER, prompt))

            shown.forEachIndexed { index, candidate ->
                val name = mmSafe(candidate.lastKnownName)
                val item = playerHead(candidate.uuid, candidate.lastKnownName, name, listOf(g("menus.candidate_picker.select")))
                inv.button(slots[index], item) { p -> select(p, candidate.uuid) }
            }
            if (pages > 1) {
                inv.pageButtons(::page, pages, 48, "menus.candidate_comparison.previous",
                    50, "menus.candidate_comparison.next")
            }
        }
    }

    private fun select(player: Player, candidate: UUID) {
        if (!plugin.canCompareCandidates(player, term, round) ||
            plugin.voteAccess.activeCandidate(term, candidate) == null ||
            (first != null && plugin.voteAccess.activeCandidate(term, first) == null)
        ) {
            plugin.gui.open(player, this)
            return
        }
        if (first == null) {
            plugin.gui.open(player, CandidatePickerMenu(plugin, term, round, candidate, backTo))
        } else if (candidate != first) {
            plugin.gui.open(player, CandidateComparisonMenu(plugin, term, first, candidate, round) { this })
        }
    }

    private fun empty(reason: String, allowReset: Boolean = false) = InventoryRender(title) { inv ->
        frame(inv, allowReset)
        inv.setItem(22, icon(Material.BARRIER, g("menus.candidate_picker.empty.$reason")))
    }

    private fun frame(inv: Inventory, allowReset: Boolean) {
        border(inv)
        inv.back(45, backTo)
        if (allowReset) {
            inv.link(49, Material.PAPER, g("menus.candidate_picker.reset")) {
                CandidatePickerMenu(plugin, term, round, backTo = backTo)
            }
        }
    }
}
