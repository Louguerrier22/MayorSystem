package mayorSystem.perks.ui

import mayorSystem.MayorPlugin
import mayorSystem.data.RequestStatus
import mayorSystem.security.Perms
import mayorSystem.ui.Menu
import mayorSystem.ui.menuPageCount
import mayorSystem.perks.ui.AdminPerksMenu
import mayorSystem.ui.UiClickSound
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory
import java.time.Instant
import kotlinx.coroutines.launch

class AdminPerkRequestsMenu(plugin: MayorPlugin) : Menu(plugin, "admin_perk_requests") {

    override val title: Component get() = gc("menus.admin_perk_requests.title")
    override val rows: Int = 6
    private var page: Int = 0

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val hasPerm = player.hasPermission(Perms.ADMIN_PERKS_REQUESTS)
        if (!hasPerm) {
            inv.setItem(
                22,
                icon(
                    Material.BARRIER,
                    g("menus.admin_perk_requests.no_permission"),
                    listOf(g("menus.admin_perk_requests.you_do_not_have_permission_to_review"))
                )
            )
            val back = icon(Material.ARROW, g("menus.common.back.name"))
            inv.setItem(45, back)
            set(45, back) { p -> plugin.gui.open(p, AdminPerksMenu(plugin)) }
            return
        }

        val term = plugin.termService.computeNow().second
        val pending = plugin.store.listRequests(term, RequestStatus.PENDING)
        val slots = contentSlots(inv)
        val totalPages = menuPageCount(pending.size, slots.size)
        page = page.coerceIn(0, totalPages - 1)
        val shown = pending.drop(page * slots.size).take(slots.size)

        inv.setItem(4, icon(Material.KNOWLEDGE_BOOK, g("menus.admin_perk_requests.how_this_works"), listOf(
            g("menus.admin_perk_requests.left_click_approve"),
            g("menus.admin_perk_requests.right_click_deny"),
            g("menus.admin_perk_requests.commands_admin_perks_requests_approve_deny_id"),
            g("menus.admin_perk_requests.page", mapOf("page" to (page + 1).toString(), "total_pages" to totalPages.toString()))
        )))

        shown.forEachIndexed { index, req ->
            val slot = slots[index]
            val candName = plugin.playerIdentities.displayName(req.candidate, req.candidate.toString())
            val safeTitle = mmSafe(req.title)
            val safeDesc = mmSafe(req.description)
            val item = icon(
                Material.WRITABLE_BOOK,
                "<yellow>#${req.id}</yellow> <white>$safeTitle</white>",
                listOf(
                    g("menus.admin_perk_requests.by", mapOf("cand_name" to candName)),
                    "<gray>$safeDesc</gray>",
                    "",
                    g("menus.admin_perk_requests.left_click_approve_2"),
                    g("menus.admin_perk_requests.right_click_deny_2")
                )
            )

            inv.setItem(slot, item)
            setConfirm(slot, item) { p, click ->
                plugin.scope.launch(plugin.mainDispatcher) {
                    val result = when (click) {
                        ClickType.RIGHT, ClickType.SHIFT_RIGHT -> {
                            overrideClickSound(UiClickSound.DENY)
                            plugin.adminUseCases.perks.setRequestStatus(p, term, req.id, RequestStatus.DENIED)
                        }
                        else -> {
                            plugin.adminUseCases.perks.setRequestStatus(p, term, req.id, RequestStatus.APPROVED)
                        }
                    }
                    dispatchResult(p, result, denyOnNonSuccess = true)
                    plugin.gui.open(p, AdminPerkRequestsMenu(plugin))
                }
            }

        }

        val back = icon(Material.ARROW, g("menus.common.back.name"))
        inv.setItem(45, back)
        set(45, back) { p -> plugin.gui.open(p, AdminPerksMenu(plugin)) }

        val prev = icon(Material.ARROW, g("menus.admin_perk_requests.prev"))
        inv.setItem(46, prev)
        set(46, prev) { p ->
            if (page <= 0) {
                denyClick()
            } else {
                page -= 1
                plugin.gui.open(p, this)
            }
        }

        val next = icon(Material.ARROW, g("menus.admin_perk_requests.next"))
        inv.setItem(53, next)
        set(53, next) { p ->
            if (page >= totalPages - 1) {
                denyClick()
            } else {
                page += 1
                plugin.gui.open(p, this)
            }
        }
    }
}

