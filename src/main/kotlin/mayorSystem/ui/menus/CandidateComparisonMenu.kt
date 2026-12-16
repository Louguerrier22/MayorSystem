package mayorSystem.ui.menus

import mayorSystem.MayorPlugin
import mayorSystem.config.SystemGateOption
import mayorSystem.data.CandidateEntry
import mayorSystem.perks.PerkDef
import mayorSystem.security.Perms
import mayorSystem.ui.Menu
import mayorSystem.ui.menuPageCount
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import java.util.UUID

internal class CandidateComparisonMenu(
    plugin: MayorPlugin,
    private val term: Int,
    private val leftId: UUID,
    private val rightId: UUID
) : Menu(plugin, "candidate_comparison") {
    override val rows = 5
    override val title: Component get() = gc("menus.candidate_comparison.title")
    private var page = 0

    override fun draw(player: Player, inv: Inventory) = prepareRender(player).draw(inv)

    override fun prepareRender(player: Player): InventoryRender {
        if (!canView(player)) return unavailable()
        val left = plugin.voteAccess.activeCandidate(term, leftId) ?: return unavailable()
        val right = plugin.voteAccess.activeCandidate(term, rightId) ?: return unavailable()
        val leftPerks = profilePerks(term, leftId)
        val rightPerks = profilePerks(term, rightId)
        val pages = menuPageCount(maxOf(leftPerks.size, rightPerks.size), LEFT_PERK_SLOTS.size)
        page = page.coerceIn(0, pages - 1)
        val heading = if (pages == 1) title else gc("menus.candidate_comparison.title_page", mapOf(
            "page" to (page + 1).toString(),
            "pages" to pages.toString()
        ))
        return InventoryRender(heading) { inv ->
            border(inv)
            drawProfile(player, inv, left, leftPerks, 11, LEFT_PERK_SLOTS)
            drawProfile(player, inv, right, rightPerks, 15, RIGHT_PERK_SLOTS)
            if (pages > 1) {
                inv.pageButtons(
                    ::page, pages, 39, "menus.candidate_comparison.previous",
                    41, "menus.candidate_comparison.next"
                )
            }
        }
    }

    private fun canView(player: Player): Boolean {
        if (!plugin.isReady() || !player.hasPermission(Perms.USE) || leftId == rightId) return false
        val settings = plugin.settings
        if ((settings.isDisabled(SystemGateOption.ACTIONS) || !settings.publicEnabled) && !Perms.isAdmin(player)) {
            return false
        }
        val now = java.time.Instant.now()
        return term == plugin.voteAccess.currentElectionTerm(now) && plugin.voteAccess.isElectionOpen(now, term)
    }

    private fun unavailable() = InventoryRender(title) { inv ->
        border(inv)
        inv.setItem(22, icon(Material.BARRIER, g("menus.candidate_comparison.unavailable")))
    }

    private fun drawProfile(
        player: Player,
        inv: Inventory,
        candidate: CandidateEntry,
        perks: List<PerkDef>,
        headSlot: Int,
        perkSlots: List<Int>
    ) {
        val rawBio = plugin.store.candidateBio(term, candidate.uuid).trim()
        val lines = wrapLore(rawBio.take(180), 34)
        val lore = buildList {
            add(g("menus.candidate_comparison.perks", mapOf("count" to perks.size.toString())))
            add(g("menus.candidate_comparison.bio"))
            if (lines.isEmpty()) add(g("menus.candidate_comparison.no_bio"))
            for (line in lines.take(5)) {
                add(g("menus.candidate_comparison.bio_line", mapOf("line" to mmSafe(line.take(34)))))
            }
            if (rawBio.length > 180 || lines.size > 5 || lines.any { it.length > 34 }) {
                add(g("menus.candidate_comparison.bio_more"))
            }
        }
        val name = mmSafe(candidate.lastKnownName.take(64))
        inv.setItem(headSlot, playerHead(candidate.uuid, candidate.lastKnownName, name, lore))

        val start = page * perkSlots.size
        if (start >= perks.size) return
        perks.subList(start, minOf(start + perkSlots.size, perks.size)).forEachIndexed { index, perk ->
            inv.setItem(perkSlots[index], perkIcon(perkMenuItem(player, perk), showResistancePotion = true))
        }
    }

    private companion object {
        val LEFT_PERK_SLOTS = listOf(19, 20, 21, 28, 29, 30)
        val RIGHT_PERK_SLOTS = listOf(23, 24, 25, 32, 33, 34)
    }
}
