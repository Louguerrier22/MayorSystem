package mayorSystem.candidates.ui

import mayorSystem.MayorPlugin
import mayorSystem.data.CandidateStatus
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import java.util.UUID
import kotlinx.coroutines.launch

/**
 * Tiny confirmation menu to fully remove a candidate from the election.
 *
 * Removal rules:
 * - Candidate should already be in PROCESS (enforced by AdminCandidatesMenu).
 * - Removing clears their votes (and refunds voters) via MayorStore.setCandidateStatus.
 */
class ConfirmRemoveCandidateMenu(
    plugin: MayorPlugin,
    private val term: Int,
    private val candidate: UUID
) : Menu(plugin, "confirm_remove_candidate") {

    override val title: Component get() = gc("menus.confirm_remove_candidate.title")
    override val rows: Int = 3

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val entry = plugin.store.candidateEntry(term, candidate)
        val name = entry?.lastKnownName ?: g("menus.confirm_remove_candidate.unknown")
        val displayName = plugin.playerDisplayNames.resolve(candidate, name).mini

        inv.setItem(
            13,
            playerHead(
                candidate,
                g("menus.confirm_remove_candidate.remove", mapOf("display_name" to displayName)),
                listOf(
                    g("menus.confirm_remove_candidate.this_will"),
                    g("menus.confirm_remove_candidate.mark_them_as_removed"),
                    g("menus.confirm_remove_candidate.refund_all_votes"),
                    "",
                    g("menus.confirm_remove_candidate.you_can_restore_later_but_votes_won")
                )
            )
        )

        // Cancel (left) / Confirm (right) — consistent confirmation layout
        val cancel = icon(Material.RED_DYE, g("menus.common.cancel.name"), listOf(g("menus.confirm_remove_candidate.go_back_without_removing")))
        inv.setItem(11, cancel)
        setDeny(11, cancel) { admin, _ -> plugin.gui.open(admin, AdminCandidatesMenu(plugin)) }

        val confirm = icon(
            Material.LIME_DYE,
            g("menus.common.confirm.name"),
            listOf(g("menus.confirm_remove_candidate.remove_this_candidate"))
        )
        inv.setItem(15, confirm)
        setConfirm(15, confirm) { admin, _ ->
            val current = plugin.store.candidateEntry(term, candidate)
            if (current == null) {
                denyMsg(admin, "admin.candidate.not_found", mapOf("name" to displayName))
                plugin.gui.open(admin, AdminCandidatesMenu(plugin))
	            return@setConfirm
            }
            if (current.status != CandidateStatus.PROCESS) {
                denyMsg(admin, "admin.candidates.must_process")
                plugin.gui.open(admin, AdminCandidatesMenu(plugin))
	            return@setConfirm
            }

            plugin.scope.launch(plugin.mainDispatcher) {
                dispatchResult(
                    admin,
                    plugin.adminUseCases.candidates.setCandidateStatus(admin, term, candidate, CandidateStatus.REMOVED, name),
                    denyOnNonSuccess = true
                )
                plugin.gui.open(admin, AdminCandidatesMenu(plugin))
            }
        }
    }
}

