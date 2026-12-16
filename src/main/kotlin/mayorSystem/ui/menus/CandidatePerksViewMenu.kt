package mayorSystem.ui.menus

import mayorSystem.MayorPlugin
import mayorSystem.data.CandidateStatus
import mayorSystem.ui.Menu
import mayorSystem.ui.menuPageCount
import mayorSystem.ui.PROFILE_PERKS_PER_PAGE
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import java.util.UUID

class CandidatePerksViewMenu(
    plugin: MayorPlugin,
    private val term: Int,
    private val candidate: UUID,
    private val candidateName: String? = null,
    private val backToConfirm: (() -> Menu)? = null,
    private val backToList: () -> Menu
) : Menu(plugin, "candidate_perks_view") {

    override val title: Component get() = gc(
        "menus.candidate_perks_view.title",
        mapOf("candidate" to (candidateName ?: g("menus.candidate_perks_view.default_candidate")))
    )
    override val rows: Int = 4

    private var perkPage: Int = 0

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val entry = plugin.store.candidateEntry(term, candidate)
        val name = plugin.playerDisplayNames.resolve(candidate, entry?.lastKnownName ?: candidateName).mini
        val status = entry?.status ?: CandidateStatus.REMOVED

        val online = Bukkit.getPlayer(candidate) != null

        val statusLine = when (status) {
            CandidateStatus.ACTIVE -> g("menus.candidate_perks_view.status.active")
            CandidateStatus.PROCESS -> g("menus.candidate_perks_view.status.process")
            CandidateStatus.REMOVED -> g("menus.candidate_perks_view.status.removed")
        }

        val bioRaw = plugin.store.candidateBio(term, candidate).trim()
        fun escapeMm(input: String): String = mayorSystem.messaging.MiniMessageSafety.escapeUntrustedMiniMessage(input)

        val bioLinesMm = if (bioRaw.isBlank()) {
            listOf(g("menus.candidate_perks_view.bio.empty"))
        } else {
            val wrapped = wrapLore(bioRaw, 34)
            val shown = wrapped.take(8).map { g("menus.candidate_perks_view.bio.line", mapOf("line" to escapeMm(it))) }
            if (wrapped.size > shown.size) shown + g("menus.candidate_perks_view.bio.more") else shown
        }

        val perks = profilePerks(term, candidate)

        val headLore = buildList {
            add(g("menus.candidate_perks_view.head.lore.term", mapOf("term" to (term + 1).toString())))
            add(g("menus.candidate_perks_view.head.lore.status", mapOf("status" to statusLine)))
            add(g("menus.candidate_perks_view.head.lore.online", mapOf("online" to if (online) g("menus.common.yes") else g("menus.common.no"))))
            if (!plugin.settings.hideLiveResults) {
                val votes = plugin.store.displayedVoteCounts(term)[candidate] ?: 0
                add(g("menus.candidate_perks_view.head.lore.votes", mapOf("votes" to votes.toString())))
            }
            add(g("menus.candidate_perks_view.head.lore.perks", mapOf("count" to perks.size.toString())))
            add("")
            add(g("menus.candidate_perks_view.head.lore.bio_header"))
            bioLinesMm.forEach { add(it) }
        }

        val head = playerHead(candidate, entry?.lastKnownName, g("menus.candidate_perks_view.head.name", mapOf("name" to name)), headLore)
        inv.setItem(13, head)

        val totalPages = menuPageCount(perks.size, PROFILE_PERKS_PER_PAGE)
        perkPage = perkPage.coerceIn(0, totalPages - 1)

        drawProfilePerkPage(player, inv, perks, perkPage)

        if (totalPages > 1) {
            inv.pageButtons(::perkPage, totalPages,
                30, "menus.candidate_perks_view.prev.name",
                32, "menus.candidate_perks_view.next.name"
            )
        }

        val backSlot = 27
        if (backToConfirm != null) {
            inv.link(backSlot, Material.ARROW,
                g("menus.common.back.name"),
                g("menus.candidate_perks_view.back_confirm.lore")
            ) { backToConfirm.invoke() }
        } else {
            inv.back(backSlot) { backToList.invoke() }
        }
    }
}
