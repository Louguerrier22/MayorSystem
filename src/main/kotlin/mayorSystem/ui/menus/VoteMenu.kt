package mayorSystem.ui.menus

import mayorSystem.MayorPlugin
import mayorSystem.config.SystemGateOption
import mayorSystem.data.CandidateStatus
import mayorSystem.domain.election.RunoffRound
import mayorSystem.security.Perms
import mayorSystem.ui.Menu
import mayorSystem.ui.menuPageCount
import mayorSystem.ui.borderedContentSlots
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import java.time.Instant
import java.util.UUID

internal fun MayorPlugin.openBallot(player: Player, term: Int, deny: (String, Map<String, String>) -> Unit) {
    val denial = voteAccess.voteAccessDenial(term, player.uniqueId)
    val voter = player.hasPermission(Perms.VOTE)
    when {
        denial != null && denial.messageKey != "public.vote_already" -> deny(denial.messageKey, denial.placeholders)
        voter && denial == null -> gui.open(player, VoteMenu(this))
        player.hasPermission(Perms.USE) -> gui.open(player, CandidatePickerMenu(this, term) { MainMenu(this) })
        denial != null -> deny(denial.messageKey, denial.placeholders)
        else -> deny("errors.no_permission", emptyMap())
    }
}

class VoteMenu(plugin: MayorPlugin) : Menu(plugin, "vote") {

    override val title: Component get() = gc("menus.vote.title")
    override val rows: Int = 6

    private enum class SortMode {
        ONLINE_FIRST,
        ALPHABETICAL,
        PERK_MATCH
    }

    private data class CandidateView(
        val uuid: UUID,
        val displayName: String,
        val sortName: String,
        val lastKnownName: String,
        val status: CandidateStatus,
        val online: Boolean
    )

    private data class PerkMatch(val chosen: List<String>, val overlap: Int)

    private data class CandidatePage(
        val candidates: List<CandidateView>,
        val shown: List<CandidateView>,
        val slots: List<Int>,
        val perkMatches: Map<UUID, PerkMatch>,
        val totalPages: Int,
        val placeholders: Map<String, String>
    )

    private var sortMode: SortMode = SortMode.ONLINE_FIRST
    private var filter: String = ""
    private var page: Int = 0
    internal var bedrockPage = 0
    private var perkSortStrict: Boolean = false
    private var perkSortPerks: LinkedHashSet<String> = linkedSetOf()

    override fun prepareRender(player: Player): InventoryRender {
        val blocked = blockedReason(SystemGateOption.ACTIONS)
        if (blocked != null) {
            val title = gc("menus.vote.title_page", mapOf("page" to "1", "total_pages" to "1"))
            return InventoryRender(title) { inv ->
                border(inv)
                inv.setItem(22, icon(Material.BARRIER, g("menus.vote.unavailable.name"), listOf(blocked)))
                inv.back(45) { MainMenu(plugin) }
            }
        }

        val now = Instant.now()
        val term = plugin.termService.computeCached(now).second
        val round = plugin.store.runoff(term)
        val candidatePage = candidatePage(term, round != null)
        return InventoryRender(gc("menus.vote.title_page", candidatePage.placeholders)) { inv ->
            draw(player, inv, now, term, round, candidatePage)
        }
    }

    override fun draw(player: Player, inv: Inventory) = prepareRender(player).draw(inv)

    private fun candidatePage(term: Int, runoff: Boolean): CandidatePage {
        val candidates = candidateViews(term, runoff)
        val filtered = filterByName(candidates, filter) { it.sortName }
        val perkMatches = mutableMapOf<UUID, PerkMatch>()
        val ordered = when {
            sortMode == SortMode.PERK_MATCH && perkSortPerks.isNotEmpty() -> {
                for (c in filtered) {
                    val perks = plugin.store.chosenPerks(term, c.uuid)
                    val overlap = perks.count { it in perkSortPerks }
                    if (overlap <= 0) continue
                    if (perkSortStrict && !perks.all { it in perkSortPerks }) continue
                    perkMatches[c.uuid] = PerkMatch(perks.toList(), overlap)
                }
                filtered
                    .filter { it.uuid in perkMatches }
                    .sortedWith(compareByDescending<CandidateView> { perkMatches.getValue(it.uuid).overlap }.thenBy { it.sortName })
            }
            sortMode == SortMode.ONLINE_FIRST ->
                filtered.sortedWith(compareByDescending<CandidateView> { it.online }.thenBy { it.sortName })
            else -> filtered.sortedBy { it.sortName }
        }

        val slots = borderedContentSlots(rows)
        val pageSize = slots.size
        val totalPages = menuPageCount(ordered.size, pageSize)
        if (page >= totalPages) page = 0
        val start = page * pageSize
        val shown = ordered.drop(start).take(pageSize)
        return CandidatePage(
            candidates, shown, slots, perkMatches, totalPages,
            mapOf("page" to (page + 1).toString(), "total_pages" to totalPages.toString())
        )
    }

    private fun draw(player: Player, inv: Inventory, now: Instant, term: Int, round: RunoffRound?, candidatePage: CandidatePage) {
        border(inv)
        val runoff = round != null

        val open = plugin.voteAccess.isElectionOpen(now, term)
        val times = plugin.termService.timesFor(term)
        val votedFor = if (runoff) plugin.store.roundChoice(term, player.uniqueId, runoff = true)
            else plugin.store.votedFor(term, player.uniqueId)
        val hasVoted = votedFor != null
        val totalPages = candidatePage.totalPages
        val headerLore = buildList {
            add(g("menus.vote.header.lore.term", mapOf("term" to (term + 1).toString())))
            if (runoff) add(g("menus.vote.header.lore.runoff"))
            add(g("menus.vote.header.lore.closes", mapOf("time" to timeFmt(times.electionClose))))
            add(electionCountdown(now, term, open, 4 to size))
            add(g("menus.vote.header.lore.page", candidatePage.placeholders))
            add("")
            add(g("menus.vote.header.lore.status", mapOf("status" to if (open) g("menus.vote.state.open") else g("menus.vote.state.closed"))))
            if (hasVoted) {
                val votedName = candidatePage.candidates.lastOrNull { it.uuid == votedFor }?.displayName ?: votedFor.toString()
                add(g("menus.vote.header.lore.voted_for", mapOf("name" to votedName)))
            }
            add("")
            add(g("menus.vote.header.lore.sort", mapOf("sort" to sortLabel(sortMode))))
            if (sortMode == SortMode.PERK_MATCH && perkSortPerks.isNotEmpty()) {
                add(
                    g(
                        "menus.vote.header.lore.perk_sort_selected",
                        mapOf(
                            "count" to perkSortPerks.size.toString(),
                            "mode" to if (perkSortStrict) g("menus.vote.perk_sort.mode_strict") else g("menus.vote.perk_sort.mode_non_strict")
                        )
                    )
                )
            } else if (sortMode == SortMode.PERK_MATCH) {
                add(g("menus.vote.header.lore.perk_sort_none"))
            }
            if (filter.isNotBlank()) add(g("menus.vote.header.lore.search", mapOf("filter" to escapeMm(filter))))
        }

        inv.setItem(4, icon(Material.CLOCK, g("menus.vote.header.name"), headerLore))

        val sortItem = icon(
            Material.COMPARATOR,
            g("menus.vote.controls.sort.name"),
            listOf(
                g("menus.vote.controls.sort.lore.current", mapOf("sort" to sortLabel(sortMode))),
                "",
                g("menus.vote.controls.sort.lore.cycle"),
                g("menus.vote.controls.sort.lore.online_first"),
                g("menus.vote.controls.sort.lore.alphabetical"),
                g("menus.vote.controls.sort.lore.perk_match")
            )
        )
        inv.button(47, sortItem) { p, _ ->
            sortMode = nextSort(sortMode)
            page = 0
            plugin.gui.open(p, this)
        }

        val perkSortItem = icon(
            Material.BOOK,
            g("menus.vote.controls.perk_sort.name"),
            buildList {
                add(g("menus.vote.controls.perk_sort.lore.1"))
                if (perkSortPerks.isEmpty()) {
                    add(g("menus.vote.controls.perk_sort.lore.none"))
                } else {
                    add(g("menus.vote.controls.perk_sort.lore.selected", mapOf("count" to perkSortPerks.size.toString())))
                    add(
                        g(
                            "menus.vote.controls.perk_sort.lore.mode",
                            mapOf("mode" to if (perkSortStrict) g("menus.vote.perk_sort.mode_strict") else g("menus.vote.perk_sort.mode_non_strict"))
                        )
                    )
                }
                add("")
                add(g("menus.vote.controls.perk_sort.lore.configure"))
            }
        )
        inv.link(49, perkSortItem) { VotePerkSortMenu(plugin, this) }

        val searchItem = icon(
            Material.ANVIL,
            g("menus.vote.controls.search.name"),
            listOf(
                g("menus.vote.controls.search.lore.filter"),
                if (filter.isBlank()) g("menus.vote.controls.search.lore.none") else g("menus.vote.controls.search.lore.current", mapOf("filter" to escapeMm(filter))),
                "",
                g("menus.vote.controls.search.lore.type")
            )
        )
        inv.button(51, searchItem) { p, _ ->
            plugin.gui.openAnvilPrompt(
                p,
                gc("menus.vote.controls.search.prompt_title"),
                filter
            ) { who, text ->
                if (text != null) filter = text.trim()
                if (filter.isBlank()) filter = ""
                page = 0
                plugin.gui.open(who, this)
            }
        }

        if (filter.isNotBlank()) {
            val clear = icon(Material.BARRIER, g("menus.vote.controls.clear_search.name"), listOf(g("menus.vote.controls.clear_search.lore")))
            inv.button(52, clear) { p, _ ->
                filter = ""
                page = 0
                plugin.gui.open(p, this)
            }
        }

        inv.back(45) { MainMenu(plugin) }
        if (player.hasPermission(Perms.USE)) {
            inv.link(48, Material.SPYGLASS, g("menus.candidate_picker.open.name"), g("menus.candidate_picker.open.lore")) {
                CandidatePickerMenu(plugin, term, round) { this }
            }
        }

        if (totalPages > 1) {
            inv.pageButtons(::page, totalPages,
                46, "menus.vote.controls.prev.name",
                53, "menus.vote.controls.next.name"
            )
        }

        val statusSlot = 50
        if (hasVoted) {
            val votedEntry = plugin.store.candidateEntry(term, votedFor)
            val votedName = votedEntry?.let { plugin.playerDisplayNames.resolve(it.uuid, it.lastKnownName).mini }
                ?: votedFor.toString()

            val voteLine = if (plugin.settings.allowVoteChange) {
                g("menus.vote.receipt.change_allowed")
            } else {
                g("menus.vote.receipt.locked")
            }

            val receipt = if (votedEntry != null) {
                playerHead(
                    votedFor,
                    votedEntry.lastKnownName,
                    g("menus.vote.receipt.name", mapOf("name" to votedName)),
                    listOf(voteLine, "", g("menus.vote.receipt.view_perks"))
                )
            } else {
                icon(Material.PAPER, g("menus.vote.receipt.name", mapOf("name" to votedName)), listOf(voteLine))
            }

            inv.setItem(statusSlot, receipt)
            if (votedEntry != null) {
                set(statusSlot, receipt) { p, _ ->
                    plugin.gui.open(
                        p,
                        CandidatePerksViewMenu(
                            plugin,
                            term = term,
                            candidate = votedFor,
                            candidateName = plugin.playerDisplayNames.resolve(votedEntry.uuid, votedEntry.lastKnownName).mini,
                            backToConfirm = null,
                            backToList = { this }
                        )
                    )
                }
            }
        } else if (!open) {
            inv.setItem(statusSlot, icon(Material.BARRIER, g("menus.vote.receipt.closed")))
        }

        val canVoteThisTerm = player.hasPermission(Perms.VOTE) && plugin.voteAccess.voteAccessDenial(term, player.uniqueId, now) == null

        if (candidatePage.shown.isEmpty()) {
            val filtered = filter.isNotBlank() || sortMode == SortMode.PERK_MATCH && perkSortPerks.isNotEmpty()
            inv.setItem(22, if (filtered) iconCfg(Material.SPYGLASS, "menus.vote.empty.filtered")
                else iconCfg(Material.WRITABLE_BOOK, "menus.vote.empty.roster"))
        }

        for ((index, c) in candidatePage.shown.withIndex()) {
            val slot = candidatePage.slots[index]
            val perkMatch = candidatePage.perkMatches[c.uuid]
            val chosen = perkMatch?.chosen ?: plugin.store.chosenPerks(term, c.uuid).toList()
            val perkCount = chosen.size
            val bioRaw = plugin.store.candidateBio(term, c.uuid).trim()

            val statusText = when (c.status) {
                CandidateStatus.ACTIVE -> g("menus.vote.candidate.status.active")
                CandidateStatus.PROCESS -> g("menus.vote.candidate.status.process")
                CandidateStatus.REMOVED -> g("menus.vote.candidate.status.removed")
            }

            val onlineText = if (c.online) g("menus.vote.candidate.online.online") else g("menus.vote.candidate.online.offline")

            val lore = buildList {
                add(g("menus.vote.candidate.lore.status", mapOf("status" to statusText, "online" to onlineText)))
                add(g("menus.vote.candidate.lore.perks", mapOf("count" to perkCount.toString())))
                if (perkMatch != null) {
                    add(g("menus.vote.candidate.lore.match", mapOf("match" to perkMatch.overlap.toString(), "total" to perkSortPerks.size.toString())))
                }

                if (chosen.isNotEmpty()) {
                    val preview = chosen.take(2)
                    add("")
                    for (perkId in preview) {
                        add(g("menus.vote.candidate.lore.perk_preview", mapOf("perk" to plugin.perks.displayNameFor(term, perkId, player))))
                    }
                    if (chosen.size > preview.size) {
                        add(g("menus.vote.candidate.lore.perk_more", mapOf("count" to (chosen.size - preview.size).toString())))
                    }
                }

                val bioLine = if (bioRaw.isNotBlank()) wrapLore(bioRaw, 38).firstOrNull() else null
                if (bioLine != null) {
                    add("")
                    add(g("menus.vote.candidate.lore.bio", mapOf("bio" to escapeMm(bioLine))))
                }

                add("")
                if (canVoteThisTerm && c.status == CandidateStatus.ACTIVE) {
                    add(g("menus.vote.candidate.lore.click_vote"))
                } else if (c.status != CandidateStatus.ACTIVE) {
                    add(g("menus.vote.candidate.lore.not_eligible"))
                }
            }

            val nameColor = if (c.status == CandidateStatus.ACTIVE) {
                g("menus.vote.candidate.name.active", mapOf("name" to c.displayName))
            } else {
                g("menus.vote.candidate.name.inactive", mapOf("name" to c.displayName))
            }
            var item = playerHead(c.uuid, c.lastKnownName, nameColor, lore)
            if (c.status == CandidateStatus.ACTIVE) item = glow(item)

            inv.button(slot, item) { p, _ ->
                if (!p.hasPermission(Perms.VOTE)) {
                    denyMsg(p, "errors.no_permission")
                    return@button
                }
                val canVoteFor = canVoteThisTerm && c.status == CandidateStatus.ACTIVE
                if (canVoteFor) {
                    plugin.gui.open(p, VoteConfirmMenu(plugin, term, c.uuid, runoff))
                    return@button
                }

                when {
                    !open -> denyMsg(p, "public.vote_closed")
                    hasVoted -> denyMsg(p, "public.vote_already")
                    else -> denyMsg(p, "public.vote_not_allowed")
                }
            }
        }
    }

    private fun candidateViews(term: Int, runoff: Boolean): List<CandidateView> {
        val candidates = if (runoff || plugin.settings.consecutiveTermLimit > 0) plugin.voteAccess.roundCandidates(term)
            else plugin.store.candidates(term, includeRemoved = false)
        return candidates.map { c ->
            val online = Bukkit.getPlayer(c.uuid) != null
            val display = plugin.playerDisplayNames.resolve(c.uuid, c.lastKnownName)
            CandidateView(
                uuid = c.uuid,
                displayName = display.mini,
                sortName = display.plain.lowercase(),
                lastKnownName = c.lastKnownName,
                status = c.status,
                online = online
            )
        }
    }

    private fun nextSort(mode: SortMode): SortMode = when (mode) {
        SortMode.ONLINE_FIRST -> SortMode.ALPHABETICAL
        SortMode.ALPHABETICAL -> SortMode.PERK_MATCH
        SortMode.PERK_MATCH -> SortMode.ONLINE_FIRST
    }

    private fun sortLabel(mode: SortMode): String = when (mode) {
        SortMode.ONLINE_FIRST -> g("menus.vote.sort.online_first")
        SortMode.ALPHABETICAL -> g("menus.vote.sort.alphabetical")
        SortMode.PERK_MATCH -> g("menus.vote.sort.perk_match")
    }

    private fun escapeMm(input: String): String = mmSafe(input)

    internal fun perkSortSelection(): Set<String> = perkSortPerks.toSet()

    internal fun isPerkSortStrict(): Boolean = perkSortStrict

    internal fun updatePerkSort(perks: Set<String>, strict: Boolean) {
        perkSortPerks = LinkedHashSet(perks)
        perkSortStrict = strict
        if (perkSortPerks.isNotEmpty()) {
            sortMode = SortMode.PERK_MATCH
        } else if (sortMode == SortMode.PERK_MATCH) {
            sortMode = SortMode.ONLINE_FIRST
        }
        page = 0
    }
}
