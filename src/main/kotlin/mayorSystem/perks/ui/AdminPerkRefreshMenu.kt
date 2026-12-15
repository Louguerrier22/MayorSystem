package mayorSystem.perks.ui

import mayorSystem.MayorPlugin
import mayorSystem.security.Perms
import mayorSystem.ui.Menu
import mayorSystem.perks.ui.AdminPerksMenu
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import kotlinx.coroutines.launch

/**
 * Perk refresh UI.
 *
 * - Shows all online players (paged).
 * - Click a player to refresh their perk potion effects.
 * - Includes "Refresh all" and "Search by name" (anvil prompt).
 */
class AdminPerkRefreshMenu(
    plugin: MayorPlugin,
    private val page: Int = 0
) : Menu(plugin, "admin_perk_refresh") {

    override val title: Component get() = gc("menus.admin_perk_refresh.title")
    override val rows: Int = 6

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val hasPerm = player.hasPermission(Perms.ADMIN_PERKS_REFRESH)
        if (!hasPerm) {
            inv.setItem(
                22,
                icon(
                    Material.BARRIER,
                    g("menus.admin_perk_refresh.no_permission"),
                    listOf(g("menus.admin_perk_refresh.you_do_not_have_permission_to_refresh"))
                )
            )
            val back = icon(Material.ARROW, g("menus.common.back.name"))
            inv.setItem(45, back)
            set(45, back) { p -> plugin.gui.open(p, AdminPerksMenu(plugin)) }
            return
        }

        val online = Bukkit.getOnlinePlayers().sortedBy { it.name.lowercase() }
        val playerSlots = contentSlots(rows)
        val perPage = playerSlots.size
        val maxPage = if (online.isEmpty()) 0 else (online.size - 1) / perPage
        val p = page.coerceIn(0, maxPage)

        // Header / info
        inv.setItem(4, icon(Material.NETHER_STAR, g("menus.admin_perk_refresh.perk_refresh"), listOf(
            g("menus.admin_perk_refresh.click_a_player_head_to_refresh_their"),
            g("menus.admin_perk_refresh.only_affects_what_mayorsystem_applied")
        )))

        // Player entries
        val start = p * perPage
        val end = (start + perPage).coerceAtMost(online.size)
        var i = 0
        for (idx in start until end) {
            val target = online[idx]
            val slot = playerSlots[i++]
            val head = playerHead(
                target,
                "<white>${target.name}</white>",
                listOf(
                    g("menus.admin_perk_refresh.click_refresh_perk_effects")
                )
            )
            inv.setItem(slot, head)
            setConfirm(slot, head) { who ->
                plugin.scope.launch(plugin.mainDispatcher) {
                    dispatchResult(who, plugin.adminUseCases.perks.refreshPerksPlayer(who, target), denyOnNonSuccess = true)
                    plugin.gui.open(who, AdminPerkRefreshMenu(plugin, p))
                }
            }
        }

        // Controls
        val refreshAll = icon(Material.BEACON, g("menus.admin_perk_refresh.refresh_all_online"), listOf(
            g("menus.admin_perk_refresh.re_applies_active_perk_potion_effects"),
            g("menus.admin_perk_refresh.for_every_online_player")
        ))
        inv.setItem(48, refreshAll)
        setConfirm(48, refreshAll) { who ->
            plugin.scope.launch(plugin.mainDispatcher) {
                dispatchResult(who, plugin.adminUseCases.perks.refreshPerksAll(who), denyOnNonSuccess = true)
                plugin.gui.open(who, AdminPerkRefreshMenu(plugin, p))
            }
        }

        val search = icon(Material.ANVIL, g("menus.admin_perk_refresh.search_player"), listOf(
            g("menus.admin_perk_refresh.type_a_player_name_to_refresh"),
            g("menus.admin_perk_refresh.player_must_be_online")
        ))
        inv.setItem(49, search)
        set(49, search) { who ->
            plugin.gui.openAnvilPrompt(
                who,
                mm.deserialize(g("menus.admin_perk_refresh.refresh_perks_for_player")),
                "") { actor, text ->
                if (text.isNullOrBlank()) {
                    plugin.gui.open(actor, AdminPerkRefreshMenu(plugin, p))
                    return@openAnvilPrompt
                }

                val target = Bukkit.getPlayerExact(text)
                    ?: Bukkit.getOnlinePlayers().firstOrNull { it.name.equals(text, ignoreCase = true) }

                if (target == null) {
                    plugin.messages.msg(
                        actor,
                        "admin.perks.refresh_player_not_found",
                        mapOf("name" to text.replace("<", "").replace(">", ""))
                    )
                    plugin.gui.open(actor, AdminPerkRefreshMenu(plugin, p))
                    return@openAnvilPrompt
                }

                plugin.scope.launch(plugin.mainDispatcher) {
                    dispatchResult(actor, plugin.adminUseCases.perks.refreshPerksPlayer(actor, target), denyOnNonSuccess = true)
                    plugin.gui.open(actor, AdminPerkRefreshMenu(plugin, p))
                }
            }
        }

        val back = icon(Material.ARROW, g("menus.common.back.name"))
        inv.setItem(45, back)
        set(45, back) { who -> plugin.gui.open(who, AdminPerksMenu(plugin)) }

        // Paging
        val pageInfo = icon(Material.PAPER, g("menus.admin_perk_refresh.page"), listOf(
            "<white>${p + 1}</white><gray>/</gray><white>${maxPage + 1}</white>",
            g("menus.admin_perk_refresh.online", mapOf("value" to online.size.toString()))
        ))
        inv.setItem(51, pageInfo)

        val prev = icon(Material.ARROW, g("menus.admin_perk_refresh.prev"))
        inv.setItem(46, prev)
        set(46, prev) { who ->
            if (p <= 0) {
                denyClick()
            } else {
                plugin.gui.open(who, AdminPerkRefreshMenu(plugin, p - 1))
            }
        }

        val next = icon(Material.ARROW, g("menus.admin_perk_refresh.next"))
        inv.setItem(53, next)
        set(53, next) { who ->
            if (p >= maxPage) {
                denyClick()
            } else {
                plugin.gui.open(who, AdminPerkRefreshMenu(plugin, p + 1))
            }
        }

        // Empty state hint
        if (online.isEmpty()) {
            inv.setItem(22, icon(Material.BARRIER, g("menus.admin_perk_refresh.no_online_players"), listOf(g("menus.admin_perk_refresh.nothing_to_refresh_right_now"))))
        }
    }

    private fun contentSlots(rows: Int): List<Int> {
        val slots = ArrayList<Int>()
        for (r in 1 until rows - 1) {
            for (c in 1..7) {
                slots += r * 9 + c
            }
        }
        return slots
    }
}

