package mayorSystem.candidates.ui

import mayorSystem.MayorPlugin
import mayorSystem.data.CandidateStatus
import mayorSystem.security.Perms
import mayorSystem.ui.Menu
import mayorSystem.ui.menuPageCount
import mayorSystem.system.ui.AdminMenu
import mayorSystem.ui.UiClickSound
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * Admin view of candidates for the current election term.
 *
 * Requirements:
 * - LEFT click on a candidate: toggle ACTIVE <-> PROCESS
 * - RIGHT click on a candidate: remove (ONLY if already PROCESS) with confirmation
 * - PROCESS candidates are shown, keep their votes, but are not electable / votable.
 * - REMOVED candidates have their votes refunded (handled in MayorStore).
 */
class AdminCandidatesMenu(plugin: MayorPlugin) : Menu(plugin, "admin_candidates") {

    override val title: Component get() = gc("menus.admin_candidates.title")
    override val rows: Int = 6
    private var page: Int = 0

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val now = Instant.now()
        val term = plugin.termService.computeCached(now).second

        val candidates = plugin.store.candidates(term, includeRemoved = true)
        val votes = plugin.store.voteCounts(term)
        val slots = contentSlots(inv)
        val totalPages = menuPageCount(candidates.size, slots.size)
        page = page.coerceIn(0, totalPages - 1)
        val shown = candidates.drop(page * slots.size).take(slots.size)

        // Header
        inv.setItem(
            4,
            icon(
                Material.PAPER,
                g("menus.admin_candidates.election_term", mapOf("term" to (term + 1).toString())),
                listOf(
                    g("menus.admin_candidates.left_click_active_process"),
                    g("menus.admin_candidates.right_click_remove_needs_process"),
                    g("menus.admin_candidates.process_keeps_votes_but_cannot_win"),
                    g("menus.admin_candidates.page", mapOf("page" to (page + 1).toString(), "total_pages" to totalPages.toString()))
                )
            )
        )

        // Candidates list (grid)
        for ((index, cand) in shown.withIndex()) {
            val slot = slots[index]
            val count = votes[cand.uuid] ?: 0
            val displayName = plugin.playerDisplayNames.resolve(cand.uuid, cand.lastKnownName).mini
            val statusLabel = when (cand.status) {
                CandidateStatus.ACTIVE -> g("menus.admin_candidates.active")
                CandidateStatus.PROCESS -> g("menus.admin_candidates.process")
                CandidateStatus.REMOVED -> g("menus.admin_candidates.removed")
            }

            val ban = plugin.store.activeApplyBan(cand.uuid)
            val banLine = when {
                ban == null -> g("menus.admin_candidates.apply_ban_none")
                ban.permanent -> g("menus.admin_candidates.apply_ban_perma")
                else -> g("menus.admin_candidates.apply_ban_temp")
            }
            val badge = when (cand.status) {
                CandidateStatus.ACTIVE -> "<green>●</green>"
                CandidateStatus.PROCESS -> "<gold>●</gold>"
                CandidateStatus.REMOVED -> "<red>●</red>"
            }

            val hint = when (cand.status) {
                CandidateStatus.ACTIVE -> g("menus.admin_candidates.left_mark_process")
                CandidateStatus.PROCESS -> g("menus.admin_candidates.left_mark_active_right_remove")
                CandidateStatus.REMOVED -> g("menus.admin_candidates.left_restore")
            }

            val head = playerHead(
                cand.uuid,
                "$badge <white><bold>$displayName</bold></white>",
                listOf(
                    g("menus.admin_candidates.status_votes", mapOf("status_label" to statusLabel, "count" to count.toString())),
                    banLine,
                    "",
                    hint,
                    *(if (cand.status == CandidateStatus.REMOVED) listOf(g("menus.admin_candidates.votes_were_refunded")) else emptyList()).toTypedArray()
                )
            )

            inv.setItem(slot, head)
            set(slot, head) { admin, click ->
                when (click) {
                    org.bukkit.event.inventory.ClickType.LEFT,
                    org.bukkit.event.inventory.ClickType.SHIFT_LEFT -> {
                        // LEFT click = toggle ACTIVE ↔ PROCESS (and allow restoring removed)
                        val wantsRestore = cand.status == CandidateStatus.REMOVED
                        val hasPerm = if (wantsRestore) {
                            admin.hasPermission(Perms.ADMIN_CANDIDATES_RESTORE)
                        } else {
                            admin.hasPermission(Perms.ADMIN_CANDIDATES_PROCESS)
                        }

                        if (!hasPerm) {
                            val key = if (wantsRestore) "admin.candidates.no_permission_restore" else "admin.candidates.no_permission_process"
                            denyMsg(admin, key)
                            plugin.gui.open(admin, AdminCandidatesMenu(plugin))
                            return@set
                        }

                        val next = when (cand.status) {
                            CandidateStatus.ACTIVE -> CandidateStatus.PROCESS
                            CandidateStatus.PROCESS -> CandidateStatus.ACTIVE
                            CandidateStatus.REMOVED -> CandidateStatus.ACTIVE
                        }
                        overrideClickSound(UiClickSound.CONFIRM)
                        plugin.scope.launch(plugin.mainDispatcher) {
                            dispatchResult(
                                admin,
                                plugin.adminUseCases.candidates.setCandidateStatus(admin, term, cand.uuid, next, cand.lastKnownName),
                                denyOnNonSuccess = true
                            )
                            plugin.gui.open(admin, AdminCandidatesMenu(plugin))
                        }
                    }

                    org.bukkit.event.inventory.ClickType.RIGHT,
                    org.bukkit.event.inventory.ClickType.SHIFT_RIGHT -> {
                        // RIGHT click = remove (only if already PROCESS)
                        val hasPerm = admin.hasPermission(Perms.ADMIN_CANDIDATES_REMOVE)
                        if (!hasPerm) {
                            denyMsg(admin, "admin.candidates.no_permission_remove")
                            plugin.gui.open(admin, AdminCandidatesMenu(plugin))
                            return@set
                        }

                        when (cand.status) {
                            CandidateStatus.PROCESS -> plugin.gui.open(admin, ConfirmRemoveCandidateMenu(plugin, term, cand.uuid))
                            CandidateStatus.ACTIVE -> {
                                denyMsg(admin, "admin.candidates.must_process")
                                plugin.gui.open(admin, AdminCandidatesMenu(plugin))
                            }
                            CandidateStatus.REMOVED -> {
                                denyMsg(admin, "admin.candidates.already_removed", mapOf("name" to displayName))
                                plugin.gui.open(admin, AdminCandidatesMenu(plugin))
                            }
                        }
                    }

                    else -> {
                        // ignore other click types
                    }
                }
            }

        }

        // Ban section
        val canApplyBan = player.hasPermission(Perms.ADMIN_CANDIDATES_APPLYBAN)
        if (canApplyBan) {
            val banButton = icon(
                Material.BARRIER,
                g("menus.admin_candidates.ban_player_from_applying"),
                listOf(
                    g("menus.admin_candidates.opens_a_search_menu"),
                    g("menus.admin_candidates.temp_or_perma_ban")
                )
            )
            inv.setItem(49, banButton)
            set(49, banButton) { p, _ ->
                if (!p.hasPermission(Perms.ADMIN_CANDIDATES_APPLYBAN)) {
                    denyMsg(p, "admin.candidates.no_permission_applyban")
                    plugin.gui.open(p, AdminCandidatesMenu(plugin))
                    return@set
                }
                plugin.gui.open(p, AdminApplyBanSearchMenu(plugin))
            }
        }

        // Back
        inv.setItem(45, icon(Material.ARROW, g("menus.common.back.name")))
        set(45, inv.getItem(45)!!) { p, _ -> plugin.gui.open(p, AdminMenu(plugin)) }

        // Reload view
        inv.setItem(53, icon(Material.SPYGLASS, g("menus.admin_candidates.refresh")))
        set(53, inv.getItem(53)!!) { p, _ -> plugin.gui.open(p, AdminCandidatesMenu(plugin)) }

        val prev = icon(Material.ARROW, g("menus.admin_candidates.prev"))
        inv.setItem(46, prev)
        set(46, prev) { p, _ ->
            if (page <= 0) {
                denyClick()
            } else {
                page -= 1
                plugin.gui.open(p, this)
            }
        }

        val next = icon(Material.ARROW, g("menus.admin_candidates.next"))
        inv.setItem(52, next)
        set(52, next) { p, _ ->
            if (page >= totalPages - 1) {
                denyClick()
            } else {
                page += 1
                plugin.gui.open(p, this)
            }
        }
    }
}

