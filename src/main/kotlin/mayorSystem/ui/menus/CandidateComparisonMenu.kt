package mayorSystem.ui.menus

import kotlinx.coroutines.CancellationException
import mayorSystem.MayorPlugin
import mayorSystem.config.SystemGateOption
import mayorSystem.data.CandidateEntry
import mayorSystem.domain.election.RunoffRound
import mayorSystem.perks.PerkDef
import mayorSystem.security.Perms
import mayorSystem.service.ActionResult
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
    private val rightId: UUID,
    private val round: RunoffRound? = plugin.store.runoff(term),
    private val backTo: (() -> Menu)? = null
) : Menu(plugin, "candidate_comparison") {
    override val rows = 5
    override val title: Component get() = gc("menus.candidate_comparison.title")
    private var page = 0

    override fun draw(player: Player, inv: Inventory) = prepareRender(player).draw(inv)

    override fun prepareRender(player: Player): InventoryRender {
        if (leftId == rightId || !plugin.canCompareCandidates(player, term, round)) return unavailable()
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
            frame(inv)
            if (player.hasPermission(Perms.VOTE)) {
                inv.button(40, iconCfg(Material.PAPER, "menus.candidate_comparison.vote")) { p ->
                    if (!requirePerm(p, Perms.VOTE) || !requireNotBlocked(p, SystemGateOption.ACTIONS)) return@button
                    val denial = plugin.voteAccess.voteAccessDenial(term, p.uniqueId)
                    if (denial != null) denyMsg(p, denial.messageKey, denial.placeholders)
                    else if (plugin.canCompareCandidates(p, term, round)) plugin.gui.open(p, VoteMenu(plugin))
                    else plugin.gui.open(p, this)
                }
            }
            drawProfile(player, inv, left, leftPerks, 11, 12, LEFT_PERK_SLOTS)
            drawProfile(player, inv, right, rightPerks, 15, 14, RIGHT_PERK_SLOTS)
            if (pages > 1) {
                inv.pageButtons(
                    ::page, pages, 39, "menus.candidate_comparison.previous",
                    41, "menus.candidate_comparison.next"
                )
            }
        }
    }

    private fun unavailable() = InventoryRender(title) { inv ->
        frame(inv)
        inv.setItem(22, icon(Material.BARRIER, g("menus.candidate_comparison.unavailable")))
    }

    private fun frame(inv: Inventory) {
        border(inv)
        backTo?.let { inv.back(36, it) }
    }

    private fun drawProfile(
        player: Player,
        inv: Inventory,
        candidate: CandidateEntry,
        perks: List<PerkDef>,
        headSlot: Int,
        endorseSlot: Int,
        perkSlots: List<Int>
    ) {
        val rawBio = plugin.store.candidateBio(term, candidate.uuid).trim()
        val lines = wrapLore(rawBio.take(180), 34)
        val canSeeEndorsements = plugin.settings.endorsementsEnabled && player.hasPermission(Perms.VOTE)
        val lore = buildList {
            add(g("menus.candidate_comparison.perks", mapOf("count" to perks.size.toString())))
            if (canSeeEndorsements) {
                val count = plugin.store.endorsementCount(term, candidate.uuid)
                add(g("menus.candidate_comparison.endorsements.count", mapOf("count" to count.toString())))
            }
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
        val head = playerHead(candidate.uuid, candidate.lastKnownName, name, lore + g("menus.candidate_comparison.profile"))
        inv.button(headSlot, head) { p ->
            if (plugin.canCompareCandidates(p, term, round) && plugin.voteAccess.activeCandidate(term, candidate.uuid) != null) {
                plugin.gui.open(p, CandidatePerksViewMenu(plugin, term, candidate.uuid, name, backToList = { this }))
            } else plugin.gui.open(p, this)
        }

        if (canSeeEndorsements && round == null && player.uniqueId != candidate.uuid &&
            !plugin.settings.isBlocked(SystemGateOption.ACTIONS)
        ) {
            val button = icon(
                Material.SUNFLOWER,
                g("menus.candidate_comparison.endorsements.name", mapOf("name" to name)),
                listOf(g("menus.candidate_comparison.endorsements.lore"))
            )
            inv.button(endorseSlot, button) { p -> endorse(p, candidate.uuid) }
        }

        val start = page * perkSlots.size
        if (start >= perks.size) return
        perks.subList(start, minOf(start + perkSlots.size, perks.size)).forEachIndexed { index, perk ->
            inv.setItem(perkSlots[index], perkIcon(perkMenuItem(player, perk), showResistancePotion = true))
        }
    }

    private fun endorse(player: Player, candidate: UUID) {
        if (!plugin.canCompareCandidates(player, term, round) ||
            plugin.voteAccess.activeCandidate(term, leftId) == null ||
            plugin.voteAccess.activeCandidate(term, rightId) == null
        ) {
            plugin.gui.open(player, this)
            return
        }
        if (plugin.actionCooldowns.endorsement(player)) return
        launchAndReopen(player) {
            val result = plugin.saveMenuEndorsement(player, term, candidate)
            if (result == null) denyMsg(player, "errors.action_in_progress")
            else result.send(plugin, player)
        }
    }

    private companion object {
        val LEFT_PERK_SLOTS = listOf(19, 20, 21, 28, 29, 30)
        val RIGHT_PERK_SLOTS = listOf(23, 24, 25, 32, 33, 34)
    }
}

internal suspend fun MayorPlugin.saveMenuEndorsement(player: Player, term: Int, candidate: UUID): ActionResult? =
    actionCoordinator.trySerialized("endorse:${player.uniqueId}") {
        try {
            voteAccess.endorse(player, term, candidate)
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            logger.warning("Could not save endorsement: ${failure.javaClass.simpleName}")
            ActionResult.Failure()
        }
    }
