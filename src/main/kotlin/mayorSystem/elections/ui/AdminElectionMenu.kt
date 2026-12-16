package mayorSystem.elections.ui

import mayorSystem.MayorPlugin
import mayorSystem.monitoring.ElectionReports
import mayorSystem.security.Perms
import mayorSystem.system.ui.AdminMenu
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import java.time.Instant
import kotlinx.coroutines.launch

class AdminElectionMenu(plugin: MayorPlugin) : Menu(plugin, "admin_election") {

    override val title: Component get() = gc("menus.admin_election.title")
    override val rows: Int = 5

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val now = Instant.now()
        val (currentTerm, electionTerm) = plugin.termService.computeCached(now)

        val times = plugin.termService.timesFor(electionTerm)
        val isOpen = plugin.termService.isElectionOpen(now, electionTerm)
        val scheduleBlocked = blockedReason(mayorSystem.config.SystemGateOption.SCHEDULE)

        val canStart = player.hasPermission(Perms.ADMIN_ELECTION_START)
        val canEnd = player.hasPermission(Perms.ADMIN_ELECTION_END)
        val canElect = player.hasPermission(Perms.ADMIN_ELECTION_ELECT)
        val canClear = player.hasPermission(Perms.ADMIN_ELECTION_CLEAR)
        val canFakeVotes = player.hasPermission(Perms.ADMIN_ELECTION_FAKE_VOTES)

        inv.setItem(
            4,
            icon(
                Material.PAPER,
                g("menus.admin_election.election_timeline"),
                listOf(
                    g("menus.admin_election.current_term", mapOf("term" to (if (currentTerm < 0) g("menus.admin_election.not_started") else "#${currentTerm + 1}"))),
                    g("menus.admin_election.election_for_term", mapOf("term" to (electionTerm + 1).toString())),
                    "",
                    g("menus.admin_election.election_opens", mapOf("value" to timeFmt(times.electionOpen))),
                    g("menus.admin_election.election_closes", mapOf("value" to timeFmt(times.electionClose))),
                    g("menus.admin_election.term_starts", mapOf("value" to timeFmt(times.termStart))),
                    g("menus.admin_election.term_ends", mapOf("value" to timeFmt(times.termEnd))),
                    "",
                    g(
                        "menus.admin_election.status",
                        mapOf("state" to if (isOpen) g("menus.admin_election.open") else g("menus.admin_election.closed"))
                    )
                )
            )
        )

        if ((isOpen && canEnd) || (!isOpen && canStart)) {
            val toggleMaterial = if (isOpen) Material.REDSTONE_TORCH else Material.LEVER
            val toggleName = if (isOpen) g("menus.admin_election.end_votes_now") else g("menus.admin_election.start_votes_now")
            val toggleLore = if (isOpen) {
                listOf(
                    g("menus.admin_election.ends_the_voting_period_immediately"),
                    g("menus.admin_election.and_starts_the_new_term_right_away"),
                    "",
                    g("menus.admin_election.also_shifts_the_term_schedule_earlier")
                )
            } else {
                listOf(
                    g("menus.admin_election.opens_the_voting_period_immediately"),
                    g("menus.admin_election.election_will_last_for_vote_window"),
                    g("menus.admin_election.then_the_new_term_starts"),
                    "",
                    g("menus.admin_election.also_shifts_the_term_schedule_earlier")
                )
            }

            inv.setItem(20, icon(toggleMaterial, toggleName, toggleLore))
            setConfirm(20, inv.getItem(20)!!) { admin ->
                val currentScheduleBlocked = blockedReason(mayorSystem.config.SystemGateOption.SCHEDULE)
                if (currentScheduleBlocked != null) {
                    denyMm(admin, currentScheduleBlocked)
                    return@setConfirm
                }
                plugin.scope.launch(plugin.mainDispatcher) {
                    val currentNow = Instant.now()
                    val currentElectionTerm = plugin.termService.computeCached(currentNow).second
                    val currentIsOpen = plugin.termService.isElectionOpen(currentNow, currentElectionTerm)
                    val hasPerm = if (currentIsOpen) {
                        admin.hasPermission(Perms.ADMIN_ELECTION_END)
                    } else {
                        admin.hasPermission(Perms.ADMIN_ELECTION_START)
                    }
                    if (!hasPerm) {
                        denyMsg(
                            admin,
                            if (currentIsOpen) "admin.election.no_permission_end" else "admin.election.no_permission_start"
                        )
                        plugin.gui.open(admin, AdminElectionMenu(plugin))
                        return@launch
                    }
                    if (currentIsOpen) {
                        dispatchResult(admin, plugin.adminUseCases.elections.forceEndElectionNow(admin), denyOnNonSuccess = true)
                    } else {
                        dispatchResult(admin, plugin.adminUseCases.elections.forceStartElectionNow(admin), denyOnNonSuccess = true)
                    }
                    plugin.gui.open(admin, AdminElectionMenu(plugin))
                }
            }
        }

        if (canElect) {
            inv.setItem(
                22,
                selfHead(
                    player,
                    g("menus.admin_election.force_elect_a_mayor"),
                    listOf(
                        g("menus.admin_election.pick_a_player_to_instantly"),
                        g("menus.admin_election.start_the_next_term_with_them"),
                        "",
                        g("menus.admin_election.includes_search_filters")
                    )
                )
            )
            set(22, inv.getItem(22)!!) { admin ->
                val currentScheduleBlocked = blockedReason(mayorSystem.config.SystemGateOption.SCHEDULE)
                if (currentScheduleBlocked != null) {
                    denyMm(admin, currentScheduleBlocked)
                    return@set
                }
                if (!admin.hasPermission(Perms.ADMIN_ELECTION_ELECT)) {
                    denyMsg(admin, "admin.election.no_permission_force")
                    plugin.gui.open(admin, AdminElectionMenu(plugin))
                    return@set
                }
                plugin.gui.open(admin, AdminForceElectMenu(plugin))
            }
        }

        if (canClear) {
            inv.setItem(
                24,
                icon(
                    Material.MILK_BUCKET,
                    g("menus.admin_election.clear_overrides"),
                    listOf(
                        g("menus.admin_election.clears_forced_mayor_and"),
                        g("menus.admin_election.hard_open_close_override_for_this_election"),
                        "",
                        g("menus.admin_election.also_clears_schedule_overrides")
                    )
                )
            )
            setConfirm(24, inv.getItem(24)!!) { admin ->
                val currentScheduleBlocked = blockedReason(mayorSystem.config.SystemGateOption.SCHEDULE)
                if (currentScheduleBlocked != null) {
                    denyMm(admin, currentScheduleBlocked)
                    return@setConfirm
                }
                if (!admin.hasPermission(Perms.ADMIN_ELECTION_CLEAR)) {
                    denyMsg(admin, "admin.election.no_permission_clear")
                    plugin.gui.open(admin, AdminElectionMenu(plugin))
                    return@setConfirm
                }
                plugin.scope.launch(plugin.mainDispatcher) {
                    dispatchResult(
                        admin,
                        plugin.adminUseCases.elections.clearAllOverridesForTerm(
                            admin,
                            electionTerm,
                            requireCurrentElectionTerm = true
                        ),
                        denyOnNonSuccess = true
                    )
                    plugin.gui.open(admin, AdminElectionMenu(plugin))
                }
            }
        }

        if (canElect) {
            inv.button(31, iconCfg(Material.SPYGLASS, "menus.admin_election.simulate")) { admin ->
                if (!requirePerm(admin, Perms.ADMIN_ELECTION_ELECT)) return@button
                admin.closeInventory()
                plugin.scope.launch(plugin.mainDispatcher) {
                    val preview = ElectionReports(plugin).simulate()
                    if (admin.isOnline && requirePerm(admin, Perms.ADMIN_ELECTION_ELECT)) dispatchResult(admin, preview)
                }
            }
        }

        if (canFakeVotes) {
            val item = icon(
                Material.LECTERN,
                g("menus.admin_election.fake_votes"),
                listOf(
                    g("menus.admin_election.adjust_fake_vote_totals_layered"),
                    g("menus.admin_election.on_top_of_real_votes"),
                    "",
                    g("menus.admin_election.click_to_manage_candidate_totals")
                )
            )
            inv.button(40, item) { admin, _ ->
                if (!admin.hasPermission(Perms.ADMIN_ELECTION_FAKE_VOTES)) {
                    denyMsg(admin, "errors.no_permission")
                    plugin.gui.open(admin, AdminElectionMenu(plugin))
                    return@button
                }
                plugin.gui.open(admin, AdminFakeVotesMenu(plugin, electionTerm))
            }
        }

        inv.setItem(36, icon(Material.ARROW, g("menus.admin_election.back")))
        set(36, inv.getItem(36)!!) { p -> plugin.gui.open(p, AdminMenu(plugin)) }
    }
}

