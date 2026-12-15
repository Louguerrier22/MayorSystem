package mayorSystem.candidates.ui

import mayorSystem.MayorPlugin
import mayorSystem.ui.Menu
import mayorSystem.ui.menuPageCount
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import java.util.UUID
import mayorSystem.service.OfflinePlayerCache

/**
 * Pick a player (online or offline) to ban/unban from applying to elections.
 *
 * Uses a simple letter filter + toggles, because full text input in an Inventory UI is pain.
 */
class AdminApplyBanSearchMenu(
    plugin: MayorPlugin,
    private val state: State = State()
) : Menu(plugin, "admin_apply_ban_search") {

    data class State(
        val includeOffline: Boolean = true,
        val startsWith: Char? = null,
        val showOnlyBanned: Boolean = false,
        val page: Int = 0
    )

    override val title: Component get() = gc("menus.admin_apply_ban_search.title")
    override val rows: Int = 6

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val offlineSnapshot = if (state.includeOffline) plugin.offlinePlayers.snapshot(forceRefresh = true) else null
        val loadingOffline = state.includeOffline &&
            offlineSnapshot != null &&
            offlineSnapshot.entries.isEmpty() &&
            offlineSnapshot.refreshing

        // Controls
        inv.setItem(
            46,
            icon(
                Material.ENDER_EYE,
                g("menus.admin_apply_ban_search.include_offline"),
                listOf(g("menus.admin_apply_ban_search.status", mapOf("state" to (if (state.includeOffline) g("menus.common.on") else g("menus.common.off")))))
            )
        )
        set(46, inv.getItem(46)!!) { p, _ ->
            plugin.gui.open(p, AdminApplyBanSearchMenu(plugin, state.copy(includeOffline = !state.includeOffline, page = 0)))
        }

        inv.setItem(
            47,
            icon(
                Material.PAPER,
                g("menus.admin_apply_ban_search.starts_with"),
                listOf(
                    g("menus.admin_apply_ban_search.filter", mapOf("value" to (state.startsWith?.toString() ?: g("menus.admin_apply_ban_search.any")))),
                    g("menus.admin_apply_ban_search.left_right_click_to_change"),
                    g("menus.admin_apply_ban_search.shift_click_to_clear")
                )
            )
        )
        set(47, inv.getItem(47)!!) { p, click ->
            val next = when (click) {
                org.bukkit.event.inventory.ClickType.LEFT -> nextLetter(state.startsWith)
                org.bukkit.event.inventory.ClickType.RIGHT -> prevLetter(state.startsWith)
                org.bukkit.event.inventory.ClickType.SHIFT_LEFT,
                org.bukkit.event.inventory.ClickType.SHIFT_RIGHT -> null
                else -> {
                    denyClick()
                    return@set
                }
            }
            plugin.gui.open(p, AdminApplyBanSearchMenu(plugin, state.copy(startsWith = next, page = 0)))
        }

        inv.setItem(
            53,
            icon(
                Material.NAME_TAG,
                g("menus.admin_apply_ban_search.show_only_banned"),
                listOf(g("menus.admin_apply_ban_search.status", mapOf("state" to (if (state.showOnlyBanned) g("menus.common.on") else g("menus.common.off")))))
            )
        )
        set(53, inv.getItem(53)!!) { p, _ ->
            plugin.gui.open(p, AdminApplyBanSearchMenu(plugin, state.copy(showOnlyBanned = !state.showOnlyBanned, page = 0)))
        }

        // Back
        inv.setItem(45, icon(Material.ARROW, g("menus.common.back.name")))
        set(45, inv.getItem(45)!!) { p, _ -> plugin.gui.open(p, AdminCandidatesMenu(plugin)) }

        if (loadingOffline) {
            inv.setItem(
                4,
                icon(
                    Material.CLOCK,
                    g("menus.admin_apply_ban_search.loading_offline_players"),
                    listOf(g("menus.admin_apply_ban_search.try_again_in_a_moment"))
                )
            )
        }

        // Players
        val players = buildPlayerList(offlineSnapshot)
            .filter { (uuid, _) -> !state.showOnlyBanned || plugin.store.activeApplyBan(uuid) != null }
        val slots = contentSlots(inv)
        val totalPages = menuPageCount(players.size, slots.size)
        val page = state.page.coerceIn(0, totalPages - 1)
        val shown = players.drop(page * slots.size).take(slots.size)
        for ((index, pair) in shown.withIndex()) {
            val (uuid, name) = pair
            val slot = slots[index]

            val ban = plugin.store.activeApplyBan(uuid)

            val lore = mutableListOf<String>()
            if (ban == null) {
                lore += g("menus.admin_apply_ban_search.apply_ban_none")
            } else if (ban.permanent) {
                lore += g("menus.admin_apply_ban_search.apply_ban_permanent")
            } else {
                val until = ban.until
                lore += g("menus.admin_apply_ban_search.apply_ban_temp")
                if (until != null) lore += g("menus.admin_apply_ban_search.until", mapOf("value" to (until.toLocalDateTime()).toString()))
            }
            lore += ""
            lore += g("menus.admin_apply_ban_search.click_to_manage_ban")

            val item = playerHead(uuid, "<yellow>$name</yellow>", lore)
            inv.setItem(slot, item)
            set(slot, item) { p, _ -> plugin.gui.open(p, AdminApplyBanTypeMenu(plugin, uuid, name)) }
        }

        val prev = icon(Material.ARROW, g("menus.admin_apply_ban_search.prev"))
        inv.setItem(48, prev)
        set(48, prev) { p, _ ->
            if (page <= 0) {
                denyClick()
            } else {
                plugin.gui.open(p, AdminApplyBanSearchMenu(plugin, state.copy(page = page - 1)))
            }
        }

        val next = icon(Material.ARROW, g("menus.admin_apply_ban_search.next"))
        inv.setItem(52, next)
        set(52, next) { p, _ ->
            if (page >= totalPages - 1) {
                denyClick()
            } else {
                plugin.gui.open(p, AdminApplyBanSearchMenu(plugin, state.copy(page = page + 1)))
            }
        }
    }

    private fun buildPlayerList(snapshot: OfflinePlayerCache.Snapshot?): List<Pair<UUID, String>> {
        val out = linkedMapOf<UUID, String>()

        // Online first
        Bukkit.getOnlinePlayers().forEach { p ->
            out[p.uniqueId] = p.name
        }

        if (state.includeOffline) {
            for (entry in snapshot?.entries ?: emptyList()) {
                if (entry.name.isBlank()) continue
                out.putIfAbsent(entry.uuid, entry.name)
            }
        }

        return out.entries
            .map { it.key to it.value }
            .filter { (_, name) ->
                val letter = state.startsWith ?: return@filter true
                name.startsWith(letter, ignoreCase = true)
            }
            .sortedBy { it.second.lowercase() }
    }

    private fun nextLetter(c: Char?): Char = when (c) {
        null -> 'A'
        'Z' -> 'A'
        else -> (c.code + 1).toChar()
    }

    private fun prevLetter(c: Char?): Char = when (c) {
        null -> 'Z'
        'A' -> 'Z'
        else -> (c.code - 1).toChar()
    }
}

