package mayorSystem.ui

import mayorSystem.MayorPlugin
import mayorSystem.config.SystemGateOption
import mayorSystem.data.CandidateStatus
import mayorSystem.messaging.DisplayTextParser
import mayorSystem.platform.paper.BedrockForms
import mayorSystem.platform.paper.FloodgateForms
import mayorSystem.security.Perms
import mayorSystem.messaging.MiniMessageSafety
import mayorSystem.ui.menus.openElectionArchive
import mayorSystem.ui.menus.openCandidatePicker
import mayorSystem.ui.menus.MainMenu
import mayorSystem.ui.menus.StatusMenu
import mayorSystem.ui.menus.VoteConfirmMenu
import mayorSystem.ui.menus.VoteMenu
import org.bukkit.entity.Player
import java.time.Instant
import java.util.UUID

internal class BedrockMenus(
    private val plugin: MayorPlugin,
    private val authorized: (Player) -> Boolean,
    private val permissions: (Player) -> String,
    private val forms: BedrockForms = FloodgateForms
) {
    private class Button(val label: String, val select: () -> Unit)
    private class Page(val title: String, val body: String, val buttons: List<Button>)
    private val sessions = mutableMapOf<UUID, Any>()

    fun clear(viewer: UUID) {
        sessions.remove(viewer)
    }

    fun open(player: Player, menu: Menu, page: Int = 0): Boolean {
        if (menu.renderedAsInventory || !forms.available()) return false
        val viewer = player.uniqueId
        val settings = plugin.settings
        val access = permissions(player)
        val screen = Screen(player)
        val form = when {
            menu is MainMenu -> screen.home(menu)
            !player.hasPermission(Perms.VOTE) || settings.isBlocked(SystemGateOption.ACTIONS) -> return false
            menu is VoteMenu -> screen.candidates(menu, page)
            menu is VoteConfirmMenu -> screen.confirm(menu) ?: return false
            else -> return false
        }
        val token = Any()
        val openedAt = System.nanoTime()
        sessions[viewer] = token
        val sent = forms.send(viewer, form.title, form.body, form.buttons.map { it.label }) { choice ->
            if (!plugin.isEnabled) return@send
            plugin.server.scheduler.runTask(plugin, Runnable {
                if (!sessions.remove(viewer, token) || !player.isOnline || plugin.server.getPlayer(viewer) !== player) return@Runnable
                if (System.nanoTime() - openedAt > 120_000_000_000L) return@Runnable
                val action = form.buttons.getOrNull(choice) ?: return@Runnable
                if (!forms.available() || !authorized(player) || plugin.settings !== settings || permissions(player) != access) return@Runnable
                action.select()
            })
        }
        if (!sent) clear(viewer)
        return sent
    }

    private inner class Screen(private val player: Player) {
        private fun text(key: String, vararg values: Pair<String, String>): String =
            DisplayTextParser.plain(plugin.guiTexts.get("menus.$key", mapOf(*values), player.locale()))

        private fun inventory(menu: Menu) = Button(text("bedrock.inventory")) { menu.open(player) }

        fun home(menu: MainMenu): Page {
            val now = Instant.now()
            val (current, election) = plugin.termService.computeCached(now)
            val mayor = if (current >= 0) plugin.store.winnerName(current) else null
            val open = plugin.voteAccess.isElectionOpen(now, election)
            val body = listOf(
                text("main.header.lore.mayor", "mayor" to (mayor?.let { MiniMessageSafety.escapeUntrustedMiniMessage(label(it)) } ?: text("common.none"))),
                text(if (open) "main.header.lore.election_open" else "main.header.lore.election_closed"),
                DisplayTextParser.plain(plugin.clockLabel(now, election, open, player.locale()))
            ).joinToString("\n")
            return Page(text("main.title"), body, buildList {
                if (player.hasPermission(Perms.VOTE)) add(Button(text("main.vote.name")) {
                    val denial = plugin.voteAccess.voteAccessDenial(election, player.uniqueId)
                    if (denial != null) plugin.messages.msg(player, denial.messageKey, denial.placeholders)
                    else plugin.gui.open(player, VoteMenu(plugin))
                })
                add(Button(text("status.title")) { plugin.gui.open(player, StatusMenu(plugin)) })
                if (player.hasPermission(Perms.USE)) {
                    add(Button(text("main.compare.name")) { openCandidatePicker(plugin, player) })
                    add(Button(text("main.history.name")) { openElectionArchive(plugin, player, false) })
                    add(Button(text("main.hall.name")) { openElectionArchive(plugin, player, true) })
                }
                val enabled = plugin.voteReminders.isEnabled(player)
                if (player.hasPermission(if (enabled) Perms.USE else Perms.VOTE)) {
                    add(Button(text(if (enabled) "main.reminders_on.name" else "main.reminders_off.name")) {
                        plugin.voteReminders.toggle(player, enabled)
                        plugin.gui.open(player, MainMenu(plugin))
                    })
                }
                add(inventory(menu))
            })
        }

        fun candidates(menu: VoteMenu, page: Int): Page {
            val term = plugin.voteAccess.currentElectionTerm()
            val runoff = plugin.store.runoff(term) != null
            val candidates = plugin.voteAccess.roundCandidates(term)
                .filter { it.status == CandidateStatus.ACTIVE }
                .sortedBy { it.lastKnownName.lowercase() }
            val pages = menuPageCount(candidates.size, 8)
            val index = page.coerceIn(0, pages - 1)
            val title = text("vote.title_page", "page" to (index + 1).toString(), "total_pages" to pages.toString())
            val body = if (candidates.isEmpty()) text("status.election.lore.no_candidates")
                else if (runoff) text("vote.header.lore.runoff")
                else text("vote.header.lore.term", "term" to (term + 1).toString())
            fun changePage(next: Int) {
                if (!open(player, menu, next)) menu.open(player)
            }
            return Page(title, body, buildList {
                for (candidate in candidates.drop(index * 8).take(8)) {
                    add(Button(label(candidate.lastKnownName)) {
                        plugin.gui.open(player, VoteConfirmMenu(plugin, term, candidate.uuid, runoff))
                    })
                }
                if (index > 0) add(Button(text("vote.controls.prev.name")) { changePage(index - 1) })
                if (index + 1 < pages) add(Button(text("vote.controls.next.name")) { changePage(index + 1) })
                add(inventory(menu))
                add(Button(text("common.back.name")) { plugin.gui.open(player, MainMenu(plugin)) })
            })
        }

        fun confirm(menu: VoteConfirmMenu): Page? {
            val term = menu.term
            val entry = plugin.voteAccess.activeCandidate(term, menu.candidate) ?: return null
            val bio = label(plugin.store.candidateBio(term, entry.uuid)).ifBlank { text("vote_confirm.bio.empty") }
            val perks = plugin.store.chosenPerks(term, entry.uuid).take(28).joinToString("\n") {
                label(DisplayTextParser.plain(plugin.perks.displayNameFor(term, it, player)))
            }
            val change = if (plugin.settings.allowVoteChange) "vote_change_yes" else "vote_change_no"
            val body = listOf(
                text("vote_confirm.head.lore.term", "term" to (term + 1).toString()),
                text("vote_confirm.head.lore.$change"), bio, perks
            ).joinToString("\n")
            return Page(text("vote_confirm.head.name", "name" to MiniMessageSafety.escapeUntrustedMiniMessage(label(entry.lastKnownName))), body, listOf(
                Button(text("vote_confirm.confirm.name")) { menu.confirmVote(player) },
                Button(text("vote_confirm.cancel.name")) { plugin.gui.open(player, VoteMenu(plugin)) },
                inventory(menu)
            ))
        }

        private fun label(value: String) = value.filterNot { it.isISOControl() || it == '§' }.take(256)
    }
}
