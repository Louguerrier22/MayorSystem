package mayorSystem.ui.menus

import mayorSystem.MayorPlugin
import mayorSystem.ui.Menu
import mayorSystem.ui.menuPageCount
import mayorSystem.ui.PROFILE_PERKS_PER_PAGE
import net.kyori.adventure.text.Component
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
        val votes = plugin.store.displayedVoteCounts(term)[mayor] ?: 0

        val bioRaw = plugin.store.candidateBio(term, mayor).trim()
        fun escapeMm(input: String): String = input.replace("<", "").replace(">", "")

        val bioLinesMm = if (bioRaw.isBlank()) {
            listOf(g("menus.mayor_profile.bio.empty"))
        } else {
            val wrapped = wrapLore(bioRaw, 34)
            val shown = wrapped.take(8).map { g("menus.mayor_profile.bio.line", mapOf("line" to escapeMm(it))) }
            if (wrapped.size > shown.size) shown + g("menus.mayor_profile.bio.more") else shown
        }

        val perks = profilePerks(term, mayor)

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
            inv.pageButtons(::perkPage, totalPages,
                30, "menus.mayor_profile.prev.name",
                32, "menus.mayor_profile.next.name"
            )
        }

        inv.back(27) { backTo.invoke() }
    }

    private fun displayMayorName(): String =
        plugin.playerDisplayNames.resolveMayor(mayor, profileMayorName() ?: mayorName).mini

    private fun profileMayorName(): String? =
        plugin.store.winnerName(term)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: plugin.playerIdentities.displayName(mayor).takeIf { it != "Unknown player" }
}
