package mayorSystem.ui.menus

import mayorSystem.MayorPlugin
import mayorSystem.data.CandidateStatus
import mayorSystem.security.Perms
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import java.util.UUID
import kotlinx.coroutines.launch

class VoteConfirmMenu @JvmOverloads constructor(
    plugin: MayorPlugin,
    internal val term: Int,
    internal val candidate: UUID,
    internal val runoff: Boolean = plugin.store.runoff(term) != null
) : Menu(plugin, "vote_confirm") {

    override val title: Component get() = gc("menus.vote_confirm.title")
    override val rows: Int = 3

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val entry = plugin.store.candidateEntry(term, candidate)

        val name = plugin.playerDisplayNames.resolve(candidate, entry?.lastKnownName).mini
        val status = entry?.status ?: CandidateStatus.REMOVED

        val bioRaw = plugin.store.candidateBio(term, candidate).trim()
        val safeBio = mmSafe(bioRaw)
        val bioLines = if (safeBio.isBlank()) {
            listOf(g("menus.vote_confirm.bio.empty"))
        } else {
            wrapLore(safeBio, 34).take(3).map { g("menus.vote_confirm.bio.line", mapOf("line" to it)) }
        }

        val statusLine = when (status) {
            CandidateStatus.ACTIVE -> g("menus.vote_confirm.status.active")
            CandidateStatus.PROCESS -> g("menus.vote_confirm.status.process")
            CandidateStatus.REMOVED -> g("menus.vote_confirm.status.removed")
        }

        inv.setItem(
            13,
            playerHead(
                candidate,
                g("menus.vote_confirm.head.name", mapOf("name" to name)),
                listOf(
                    g("menus.vote_confirm.head.lore.term", mapOf("term" to (term + 1).toString())),
                    g("menus.vote_confirm.head.lore.status", mapOf("status" to statusLine)),
                    "",
                    g("menus.vote_confirm.head.lore.bio_header"),
                    *bioLines.toTypedArray(),
                    "",
                    if (plugin.settings.allowVoteChange) g("menus.vote_confirm.head.lore.vote_change_yes") else g("menus.vote_confirm.head.lore.vote_change_no"),
                    "",
                    g("menus.vote_confirm.head.lore.perks_hint")
                )
            )
        )

        val head = inv.getItem(13)!!
        set(13, head) { p, _ ->
            plugin.gui.open(
                p,
                CandidatePerksViewMenu(
                    plugin,
                    term = term,
                    candidate = candidate,
                    candidateName = name,
                    backToConfirm = { VoteConfirmMenu(plugin, term, candidate, runoff) },
                    backToList = { VoteMenu(plugin) }
                )
            )
        }

        if (player.hasPermission(Perms.USE)) {
            val round = plugin.store.runoff(term)
            if (runoff == (round != null)) {
                inv.link(22, Material.SPYGLASS, g("menus.candidate_picker.open.name"), g("menus.candidate_picker.open.lore")) {
                    CandidatePickerMenu(plugin, term, round, candidate) { this }
                }
            }
        }

        if (!runoff && status == CandidateStatus.ACTIVE && player.uniqueId != candidate &&
            player.hasPermission(Perms.VOTE) && plugin.settings.endorsementsEnabled &&
            !isBlocked(mayorSystem.config.SystemGateOption.ACTIONS)
        ) {
            val values = mapOf("name" to name, "count" to plugin.store.endorsementCount(term, candidate).toString())
            val endorse = icon(Material.SUNFLOWER, g("menus.candidate_comparison.endorsements.name", values), listOf(
                g("menus.candidate_comparison.endorsements.count", values),
                g("menus.candidate_comparison.endorsements.lore")
            ))
            inv.button(4, endorse) { p ->
                if (!requirePerm(p, Perms.VOTE) || plugin.actionCooldowns.endorsement(p)) return@button
                launchAndReopen(p) {
                    val result = plugin.saveMenuEndorsement(p, term, candidate)
                    if (result == null) denyMsg(p, "errors.action_in_progress")
                    else result.send(plugin, p)
                }
            }
        }

        val cancel = icon(
            Material.RED_DYE,
            g("menus.vote_confirm.cancel.name"),
            listOf(g("menus.vote_confirm.cancel.lore"))
        )
        inv.denyButton(11, cancel) { p, _ -> plugin.gui.open(p, VoteMenu(plugin)) }

        val confirm = icon(
            Material.LIME_DYE,
            g("menus.vote_confirm.confirm.name"),
            listOf(g("menus.vote_confirm.confirm.lore"))
        )
        inv.confirmButton(15, confirm) { p, _ -> confirmVote(p) }
    }

    internal fun confirmVote(player: Player) {
        plugin.scope.launch(plugin.mainDispatcher) {
            val completed = plugin.actionCoordinator.trySerialized("vote:${player.uniqueId}:$term") {
                if (!player.hasPermission(Perms.VOTE)) {
                    denyMsg(player, "errors.no_permission")
                    plugin.gui.open(player, MainMenu(plugin))
                    return@trySerialized
                }
                val blocked = blockedReason(mayorSystem.config.SystemGateOption.ACTIONS)
                if (blocked != null) {
                    denyMm(player, blocked)
                    plugin.gui.open(player, MainMenu(plugin))
                    return@trySerialized
                }
                val result = try {
                    plugin.voteAccess.castBallot(player, term, candidate, runoff)
                } catch (failure: kotlinx.coroutines.CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    plugin.logger.warning("Could not save ballot: ${failure.javaClass.simpleName}")
                    denyMsg(player, "errors.action_failed")
                    return@trySerialized
                }
                val receipt = result.receipt
                if (receipt == null) {
                    denyMsg(player, result.denial ?: "errors.action_failed")
                    plugin.gui.open(player, VoteMenu(plugin))
                    return@trySerialized
                }

                val previousVote = receipt.previous
                val entry = receipt.candidate
                val changed = previousVote != entry.uuid
                val message = when {
                    previousVote == null -> "public.vote_cast"
                    changed -> "public.vote_updated"
                    else -> "public.vote_already_same"
                }
                val candidateDisplay = plugin.playerDisplayNames.resolve(entry.uuid, entry.lastKnownName).mini
                plugin.messages.msg(
                    player,
                    message,
                    mapOf("name" to candidateDisplay),
                    trustedMiniMessagePlaceholders = setOf("name")
                )
                if (changed && !runoff) {
                    plugin.termService.broadcastVoteActivity(
                        termIndex = term,
                        voterUuid = player.uniqueId,
                        voterName = player.name,
                        candidateUuid = entry.uuid,
                        candidateName = entry.lastKnownName
                    )
                }
                if (plugin.hasLeaderboardHologram()) {
                    plugin.leaderboardHologram.refreshIfActive()
                }
                player.closeInventory()
            }
            if (completed == null) {
                denyMsg(player, "errors.action_in_progress")
                plugin.gui.open(player, VoteMenu(plugin))
            }
        }
    }
}
