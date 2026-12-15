package mayorSystem.elections.ui

import mayorSystem.MayorPlugin
import mayorSystem.ui.Menu
import mayorSystem.ui.menuPageCount
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import mayorSystem.service.OfflinePlayerCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Admin UI to force-elect a mayor.
 *
 * Design goals:
 * - Default to ONLINE players (fast, safe for big servers).
 * - Optional OFFLINE search is available, but clearly labeled.
 * - Filters are simple + UI-only (no chat prompts).
 */
class AdminForceElectMenu(plugin: MayorPlugin) : Menu(plugin, "admin_force_elect") {

    override val title: Component get() = gc("menus.admin_force_elect.title")
    override val rows: Int = 6

    data class State(
        var page: Int = 0,
        var startsWith: Char? = null,
        var includeOffline: Boolean = false,
        var lastTouchedMs: Long = System.currentTimeMillis()
    )

    companion object {
        private val states = ConcurrentHashMap<UUID, State>()
        private const val PAGE_SIZE = 28

        private val GRID_SLOTS = intArrayOf(
            10, 11, 12, 13, 14, 15, 16,
            19, 20, 21, 22, 23, 24, 25,
            28, 29, 30, 31, 32, 33, 34,
            37, 38, 39, 40, 41, 42, 43
        )

        private val LETTERS: List<Char?> = listOf(null) + ('A'..'Z').toList()

        fun clearState(adminId: UUID) {
            states.remove(adminId)
        }
    }

    override fun draw(player: Player, inv: Inventory) {
        border(inv)
        clearStaleStates()
        AdminForceElectFlow.clearStale()

        val st = states.computeIfAbsent(player.uniqueId) { State() }
        st.lastTouchedMs = System.currentTimeMillis()

        // Current election term index (the term we're electing a mayor for)
        val electionTerm = plugin.termService.compute(java.time.Instant.now()).second

        // ---------------------------------------------------------------------
        // Controls header
        // ---------------------------------------------------------------------

        val filterLabel = st.startsWith?.toString() ?: g("menus.admin_force_elect.all")
        val modeLabel = if (st.includeOffline) g("menus.admin_force_elect.online_offline") else g("menus.admin_force_elect.online")
        val offlineSnapshot = if (st.includeOffline) plugin.offlinePlayers.snapshot(forceRefresh = false) else null
        val loadingOffline = st.includeOffline &&
            offlineSnapshot != null &&
            offlineSnapshot.entries.isEmpty() &&
            offlineSnapshot.refreshing

        val headerLore = buildList {
            add(g("menus.admin_force_elect.target_term", mapOf("term" to (electionTerm + 1).toString())))
            add(g("menus.admin_force_elect.mode", mapOf("mode_label" to modeLabel)))
            add(g("menus.admin_force_elect.filter", mapOf("filter_label" to filterLabel)))
            if (loadingOffline) {
                add("")
                add(g("menus.admin_force_elect.loading_offline_players"))
            }
            add("")
            add(g("menus.admin_force_elect.left_click_a_head_select_perks_elect"))
            add(g("menus.admin_force_elect.right_click_a_head_select_perks_set"))
            add(g("menus.admin_force_elect.forced_mayor_won_t_start_term_yet"))
        }
        inv.setItem(4, icon(Material.PAPER, g("menus.admin_force_elect.pick_a_player"), headerLore))

        // Toggle online/offline
        val modeItem = icon(
            if (st.includeOffline) Material.ENDER_EYE else Material.ENDER_PEARL,
            g("menus.admin_force_elect.mode_2", mapOf("mode_label" to modeLabel)),
            listOf(
                g("menus.admin_force_elect.click_to_toggle_offline_listing"),
                g("menus.admin_force_elect.offline_mode_may_be_heavy_on_very")
            )
        )
        inv.setItem(49, modeItem)
        set(49, modeItem) { p, _ ->
            st.includeOffline = !st.includeOffline
            st.page = 0
            st.lastTouchedMs = System.currentTimeMillis()
            if (st.includeOffline) plugin.offlinePlayers.refreshAsync(force = true)
            plugin.gui.open(p, AdminForceElectMenu(plugin))
        }

        // Letter filter
        val filterItem = icon(
            Material.NAME_TAG,
            g("menus.admin_force_elect.filter_2", mapOf("filter_label" to filterLabel)),
            listOf(
                g("menus.admin_force_elect.left_click_next_letter"),
                g("menus.admin_force_elect.right_click_previous_letter"),
                g("menus.admin_force_elect.all_no_filter")
            )
        )
        inv.setItem(47, filterItem)
        set(47, filterItem) { p, click ->
            val curIdx = LETTERS.indexOf(st.startsWith).coerceAtLeast(0)
            val nextIdx = when (click) {
                ClickType.RIGHT, ClickType.SHIFT_RIGHT -> (curIdx - 1).let { if (it < 0) LETTERS.size - 1 else it }
                else -> (curIdx + 1) % LETTERS.size
            }
            st.startsWith = LETTERS[nextIdx]
            st.page = 0
            st.lastTouchedMs = System.currentTimeMillis()
            plugin.gui.open(p, AdminForceElectMenu(plugin))
        }

        // Clear forced mayor for this term
        val clearForced = icon(
            Material.MILK_BUCKET,
            g("menus.admin_force_elect.clear_forced_mayor"),
            listOf(g("menus.admin_force_elect.clears_forced_mayor_for_term", mapOf("term" to (electionTerm + 1).toString())))
        )
        inv.setItem(48, clearForced)
        setConfirm(48, clearForced) { p, _ ->
            plugin.scope.launch(plugin.mainDispatcher) {
                dispatchResult(p, plugin.adminUseCases.elections.clearForcedMayor(p, electionTerm), denyOnNonSuccess = true)
                plugin.gui.open(p, AdminForceElectMenu(plugin))
            }
        }

        // ---------------------------------------------------------------------
        // Player list
        // ---------------------------------------------------------------------

        val entries = loadPlayers(st.includeOffline, offlineSnapshot)
            .filter { it.isOnline || it.hasPlayedBefore }
            .mapNotNull { entry ->
                val name = entry.name
                if (name.isBlank()) return@mapNotNull null
                entry.uuid to name
            }
            .filter { (_, name) ->
                st.startsWith == null || name.uppercase().startsWith(st.startsWith!!.toString())
            }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }

        val pages = menuPageCount(entries.size, PAGE_SIZE)
        st.page = st.page.coerceIn(0, pages - 1)
        val start = st.page * PAGE_SIZE
        val slice = entries.drop(start).take(PAGE_SIZE)

        // Fill grid
        for (i in GRID_SLOTS.indices) {
            val slot = GRID_SLOTS[i]
            inv.setItem(slot, null)
        }

        slice.forEachIndexed { idx, (uuid, name) ->
            val offline = plugin.playerIdentities.offlinePlayerForProfile(uuid)
            val head = playerHead(offline, "<white>$name</white>", listOf(
                g("menus.admin_force_elect.left_click_select_perks_elect_now"),
                g("menus.admin_force_elect.right_click_select_perks_set_forced_mayor"),
                if (offline.isOnline) g("menus.admin_force_elect.online_2") else g("menus.admin_force_elect.offline")
            ))
            val slot = GRID_SLOTS[idx]
            inv.setItem(slot, head)
            set(slot, head) { admin, click ->
                when (click) {
                    ClickType.RIGHT, ClickType.SHIFT_RIGHT -> {
                        beginFlow(admin, electionTerm, uuid, name, AdminForceElectFlow.Mode.SET_FORCED)
                    }
                    else -> {
                        beginFlow(admin, electionTerm, uuid, name, AdminForceElectFlow.Mode.ELECT_NOW)
                    }
                }
            }
        }

        if (entries.isEmpty()) {
            inv.setItem(
                22,
                icon(
                    Material.BARRIER,
                    g("menus.admin_force_elect.no_players_found"),
                    listOf(g("menus.admin_force_elect.change_the_mode_or_letter_filter"))
                )
            )
        }

        // ---------------------------------------------------------------------
        // Paging + back
        // ---------------------------------------------------------------------

        inv.setItem(45, icon(Material.ARROW, g("menus.common.back.name")))
        val prev = icon(Material.ARROW, g("menus.admin_force_elect.prev"))
        inv.setItem(46, prev)
        set(46, prev) { p, _ ->
            if (st.page <= 0) {
                denyClick()
            } else {
                st.page -= 1
                st.lastTouchedMs = System.currentTimeMillis()
                plugin.gui.open(p, AdminForceElectMenu(plugin))
            }
        }

        val next = icon(Material.ARROW, g("menus.admin_force_elect.next"))
        inv.setItem(53, next)
        set(53, next) { p, _ ->
            if (st.page >= pages - 1) {
                denyClick()
            } else {
                st.page += 1
                st.lastTouchedMs = System.currentTimeMillis()
                plugin.gui.open(p, AdminForceElectMenu(plugin))
            }
        }

        set(45, inv.getItem(45)!!) { p, _ -> plugin.gui.open(p, AdminElectionMenu(plugin)) }
    }

    private fun loadPlayers(
        includeOffline: Boolean,
        snapshot: OfflinePlayerCache.Snapshot?
    ): List<OfflinePlayerCache.Entry> {
        val online = Bukkit.getOnlinePlayers().map {
            OfflinePlayerCache.Entry(it.uniqueId, it.name, hasPlayedBefore = true, isOnline = true)
        }

        if (!includeOffline) return online

        val merged = LinkedHashMap<UUID, OfflinePlayerCache.Entry>(online.size * 2)
        for (entry in online) {
            merged[entry.uuid] = entry
        }
        for (entry in snapshot?.entries ?: emptyList()) {
            if (!merged.containsKey(entry.uuid)) {
                merged[entry.uuid] = entry
            }
        }
        return merged.values.toList()
    }

    private fun beginFlow(admin: Player, electionTerm: Int, uuid: UUID, name: String, mode: AdminForceElectFlow.Mode) {
        plugin.scope.launch(plugin.mainDispatcher) {
            val preselected = withContext(Dispatchers.IO) {
                val availableIds = plugin.perks.availablePerksForCandidate(electionTerm, uuid)
                    .map { it.id }
                    .toSet()
                if (plugin.store.isCandidate(electionTerm, uuid)) {
                    plugin.store.chosenPerks(electionTerm, uuid).filter { it in availableIds }.toSet()
                } else {
                    emptySet()
                }
            }
            AdminForceElectFlow.start(admin.uniqueId, electionTerm, uuid, name, preselected, mode)
            plugin.gui.open(admin, AdminForceElectSectionsMenu(plugin))
        }
    }

    private fun clearStaleStates(maxAgeMs: Long = 15 * 60 * 1000L) {
        val now = System.currentTimeMillis()
        for (entry in states.entries) {
            if (now - entry.value.lastTouchedMs > maxAgeMs) {
                states.remove(entry.key, entry.value)
            }
        }
    }
}

