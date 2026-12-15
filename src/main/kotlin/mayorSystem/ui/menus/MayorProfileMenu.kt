package mayorSystem.ui.menus

import mayorSystem.MayorPlugin
import mayorSystem.perks.PerkDef
import mayorSystem.ui.Menu
import mayorSystem.ui.menuPageCount
import mayorSystem.ui.PROFILE_PERKS_PER_PAGE
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import java.util.UUID

class MayorProfileMenu(
    plugin: MayorPlugin,
    private val term: Int,
    private val mayor: UUID,
    private val mayorName: String? = null,
    private val backTo: () -> Menu
) : Menu(plugin, "mayor_profile") {

    override val title: Component get() = gc("menus.mayor_profile.title", mapOf("name" to g("menus.mayor_profile.default_name")))
    override val rows: Int = 4

    private var perkPage: Int = 0

    override fun titleFor(player: Player): Component =
        gc("menus.mayor_profile.title", mapOf("name" to displayMayorName()))

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val name = displayMayorName()
        val profileName = profileMayorName()
        val votes = plugin.store.voteCounts(term)[mayor] ?: 0

        val bioRaw = plugin.store.candidateBio(term, mayor).trim()
        fun escapeMm(input: String): String = input.replace("<", "").replace(">", "")

        val bioLinesMm = if (bioRaw.isBlank()) {
            listOf(g("menus.mayor_profile.bio.empty"))
        } else {
            val wrapped = wrapLore(bioRaw, 34)
            val shown = wrapped.take(8).map { g("menus.mayor_profile.bio.line", mapOf("line" to escapeMm(it))) }
            if (wrapped.size > shown.size) shown + g("menus.mayor_profile.bio.more") else shown
        }

        val chosenIds = plugin.store.chosenPerks(term, mayor).toList()
        val defsById = plugin.perks.availablePerksForCandidate(term, mayor).associateBy { it.id }
        val perks: List<PerkDef> = chosenIds
            .map { id -> defsById[id] ?: unknownDef(id) }
            .sortedBy { it.displayNameMm.lowercase() }

        val headLore = buildList {
            add(g("menus.mayor_profile.head.lore.votes", mapOf("votes" to votes.toString())))
            add("")
            add(g("menus.mayor_profile.head.lore.bio_header"))
            bioLinesMm.forEach { add(it) }
        }

        val head = playerHead(
            mayor,
            profileName,
            g("menus.mayor_profile.head.name", mapOf("name" to name)),
            headLore
        )
        inv.setItem(13, head)

        val totalPages = menuPageCount(perks.size, PROFILE_PERKS_PER_PAGE)
        perkPage = perkPage.coerceIn(0, totalPages - 1)

        drawProfilePerkPage(player, inv, perks, perkPage)

        if (totalPages > 1) {
            val prev = icon(Material.ARROW, g("menus.mayor_profile.prev.name"))
            inv.setItem(30, prev)
            set(30, prev) { p, _ ->
                if (perkPage <= 0) {
                    denyClick()
                } else {
                    perkPage -= 1
                    plugin.gui.open(p, this)
                }
            }

            val next = icon(Material.ARROW, g("menus.mayor_profile.next.name"))
            inv.setItem(32, next)
            set(32, next) { p, _ ->
                if (perkPage >= totalPages - 1) {
                    denyClick()
                } else {
                    perkPage += 1
                    plugin.gui.open(p, this)
                }
            }
        }

        val back = icon(Material.ARROW, g("menus.common.back.name"))
        inv.setItem(27, back)
        set(27, back) { p -> plugin.gui.open(p, backTo.invoke()) }
    }

    private fun displayMayorName(): String =
        plugin.playerDisplayNames.resolveMayor(mayor, profileMayorName() ?: mayorName).mini

    private fun profileMayorName(): String? =
        plugin.store.winnerName(term)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: plugin.playerIdentities.displayName(mayor).takeIf { it != "Unknown player" }

    private fun unknownDef(id: String): PerkDef = PerkDef(
        id = id,
        displayNameMm = g("menus.mayor_profile.unknown_perk.name"),
        loreMm = listOf(
            g("menus.mayor_profile.unknown_perk.lore.id", mapOf("id" to id)),
            g("menus.mayor_profile.unknown_perk.lore.reason")
        ),
        adminLoreMm = emptyList(),
        icon = Material.BARRIER,
        onStart = emptyList(),
        onEnd = emptyList(),
        sectionId = "unknown",
        origin = mayorSystem.perks.PerkOrigin.INTERNAL,
        enabled = false
    )
}
