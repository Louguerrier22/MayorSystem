package mayorSystem.ui.menus

import mayorSystem.MayorPlugin
import mayorSystem.data.CandidateStatus
import mayorSystem.security.Perms
import mayorSystem.system.ui.AdminMenu
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import java.time.Instant

class MainMenu(plugin: MayorPlugin) : Menu(plugin, "main") {

    override val title: Component get() = gc("menus.main.title")
    override val rows: Int = 5

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val now = Instant.now()
        val (currentTerm, electionTerm) = plugin.termService.computeCached(now)

        val electionOpen = plugin.voteAccess.isElectionOpen(now, electionTerm)

        val countdown = electionCountdown(now, electionTerm, electionOpen, 4 to 5, 20 to 1)
        val mayorName = if (currentTerm >= 0) {
            plugin.store.winner(currentTerm)
                ?.let { uuid ->
                    plugin.playerDisplayNames.resolveMayor(
                        uuid,
                        plugin.store.winnerName(currentTerm) ?: plugin.playerIdentities.displayName(uuid)
                    ).mini
                }
                ?: g("menus.common.none")
        } else {
            g("menus.common.none")
        }

        val currentTermLine = if (currentTerm >= 0) {
            g("menus.main.header.lore.current_term_active", mapOf("term" to (currentTerm + 1).toString()))
        } else {
            g("menus.main.header.lore.current_term_not_started")
        }

        inv.setItem(
            4,
            icon(
                Material.NETHER_STAR,
                g("menus.main.header.name"),
                listOf(
                    currentTermLine,
                    g("menus.main.header.lore.mayor", mapOf("mayor" to mayorName)),
                    if (electionOpen) g("menus.main.header.lore.election_open") else g("menus.main.header.lore.election_closed"),
                    "",
                    g("menus.main.header.lore.click_view"),
                    countdown,
                    g("menus.main.header.lore.hint")
                )
            )
        )
        set(4, inv.getItem(4)!!) { p -> plugin.gui.open(p, StatusMenu(plugin)) }

        if (player.hasPermission(Perms.USE)) {
            inv.button(11, iconCfg(Material.WRITTEN_BOOK, "menus.main.history")) { p ->
                openElectionArchive(plugin, p, hall = false)
            }
            inv.button(15, iconCfg(Material.GOLDEN_HELMET, "menus.main.hall")) { p ->
                openElectionArchive(plugin, p, hall = true)
            }
            inv.button(29, iconCfg(Material.SPYGLASS, "menus.main.compare")) { p ->
                if (requirePerm(p, Perms.USE) && plugin.gui.canOpenMenus(p)) {
                    openCandidatePicker(plugin, p)
                }
            }
        }

        if (player.hasPermission(Perms.VOTE)) {
            inv.setItem(
                20,
                icon(
                    Material.PAPER,
                    g("menus.main.vote.name"),
                    listOf(
                        if (electionOpen) g("menus.main.vote.lore.open") else g("menus.main.vote.lore.closed"),
                        countdown,
                        g("menus.main.vote.lore.pick")
                    )
                )
            )
            set(20, inv.getItem(20)!!) { p, _ ->
                if (!requireNotBlocked(p, mayorSystem.config.SystemGateOption.ACTIONS)) return@set
                val denial = plugin.voteAccess.voteAccessDenial(electionTerm, p.uniqueId, Instant.now())
                if (denial != null) {
                    denyMsg(p, denial.messageKey, denial.placeholders)
                    return@set
                }
                plugin.gui.open(p, VoteMenu(plugin))
            }
        }

        if (player.hasPermission("mayor.apply")) {
            inv.info(22, Material.WRITABLE_BOOK,
                g("menus.main.apply.name"),
                g("menus.main.apply.lore")
            )
            set(22, inv.getItem(22)!!) { p, _ ->
                if (!requireNotBlocked(p, mayorSystem.config.SystemGateOption.ACTIONS)) return@set
                val now = Instant.now()
                val liveTerm = plugin.voteAccess.currentElectionTerm(now)
                if (liveTerm != electionTerm || !plugin.voteAccess.isElectionOpen(now, liveTerm)) {
                    denyMsg(p, "public.apply_closed")
                    return@set
                }
                val ruleDenial = plugin.voteAccess.applicationRuleDenial(liveTerm, p.uniqueId)
                if (ruleDenial != null) {
                    denyMsg(p, ruleDenial)
                    return@set
                }
                val minTicks = plugin.settings.applyPlaytimeMinutes * 60 * 20
                val playTicks = p.getStatistic(org.bukkit.Statistic.PLAY_ONE_MINUTE)
                if (playTicks < minTicks) {
                    denyMsg(p, "public.apply_playtime", mapOf("minutes" to plugin.settings.applyPlaytimeMinutes.toString()))
                    return@set
                }
                plugin.gui.open(p, ApplySectionsMenu(plugin))
            }
        }

        val candidateEntry = plugin.store.candidateEntry(electionTerm, player.uniqueId)
        val isCandidate = candidateEntry != null && candidateEntry.status != CandidateStatus.REMOVED
        val candidateTitle = g("menus.main.candidate.name")
        if (player.hasPermission(Perms.CANDIDATE)) {
            if (isCandidate) {
                val item = selfHead(
                    player,
                    candidateTitle,
                    listOf(
                        g("menus.main.candidate.lore.open"),
                        g("menus.main.candidate.lore.term", mapOf("term" to (electionTerm + 1).toString()))
                    )
                )
                inv.link(24, item) { CandidateMenu(plugin) }
            } else {
                val item = selfHead(
                    player,
                    candidateTitle,
                    listOf(
                        g("menus.main.candidate.lore.not_applied"),
                        g("menus.main.candidate.lore.apply_hint")
                    )
                )
                inv.link(24, item) { CandidateMenu(plugin) }
            }
        } else {
            val item = selfHead(
                player,
                candidateTitle,
                listOf(
                    g("menus.main.candidate.lore.no_permission"),
                    g("menus.main.candidate.lore.ask_admin")
                )
            )
            inv.denyButton(24, item) { p, _ -> denyMsg(p, "errors.no_permission") }
        }

        val reminders = plugin.voteReminders.isEnabled(player)
        if (player.hasPermission(if (reminders) Perms.USE else Perms.VOTE)) {
            val key = if (reminders) "menus.main.reminders_on" else "menus.main.reminders_off"
            val bell = iconCfg(Material.BELL, key)
            inv.button(33, if (reminders) glow(bell) else bell) { p ->
                if (!requirePerm(p, if (reminders) Perms.USE else Perms.VOTE)) return@button
                if (!reminders && !plugin.gui.canOpenMenus(p)) return@button
                plugin.voteReminders.toggle(p, reminders)
                plugin.gui.open(p, MainMenu(plugin))
            }
        }

        if (Perms.canOpenAdminPanel(player)) {
            inv.info(40, Material.REDSTONE,
                g("menus.main.staff.name"),
                g("menus.main.staff.lore")
            )
            set(40, inv.getItem(40)!!) { p, _ -> plugin.gui.open(p, AdminMenu(plugin)) }
        }
    }
}
