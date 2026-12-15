package mayorSystem.perks.ui

import mayorSystem.MayorPlugin
import mayorSystem.security.Perms
import mayorSystem.system.ui.AdminMenu
import mayorSystem.ui.Menu
import mayorSystem.ui.centeredToolSlots
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack

class AdminPerksMenu(plugin: MayorPlugin) : Menu(plugin, "admin_perks") {

    override val title: Component get() = gc("menus.admin_perks.title")
    override val rows: Int = 3

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val canCatalog = player.hasPermission(Perms.ADMIN_PERKS_CATALOG)
        val canRequests = player.hasPermission(Perms.ADMIN_PERKS_REQUESTS)
        val canRefresh = player.hasPermission(Perms.ADMIN_PERKS_REFRESH)

        if (!canCatalog && !canRequests && !canRefresh) {
            inv.info(13, Material.BARRIER,
                g("menus.admin_perks.no_permission"),
                g("menus.admin_perks.you_do_not_have_access_to_perks")
            )
            inv.link(BACK_SLOT, Material.ARROW, g("menus.admin_perks.back")) { AdminMenu(plugin) }
            return
        }

        val tools = mutableListOf<MenuAction>()
        if (canCatalog) {
            val catalog = icon(
                Material.CHEST,
                g("menus.admin_perks.perk_catalog"),
                listOf(g("menus.admin_perks.enable_disable_sections_and_perks"))
            )
            tools += MenuAction(catalog) { p -> plugin.gui.open(p, AdminPerkCatalogMenu(plugin)) }
        }

        if (canRequests) {
            val requests = icon(
                Material.BOOK,
                g("menus.admin_perks.custom_requests"),
                listOf(g("menus.admin_perks.approve_deny_custom_perk_requests"))
            )
            tools += MenuAction(requests) { p -> plugin.gui.open(p, AdminPerkRequestsMenu(plugin)) }
        }

        if (canRefresh) {
            val refresh = icon(
                Material.NETHER_STAR,
                g("menus.admin_perks.refresh_perks"),
                listOf(g("menus.admin_perks.re_apply_active_perk_effects"))
            )
            tools += MenuAction(refresh) { p -> plugin.gui.open(p, AdminPerkRefreshMenu(plugin)) }
        }

        centeredToolSlots(tools.size).forEachIndexed { index, slot ->
            val action = tools[index]
            inv.setItem(slot, action.item)
            set(slot, action.item, action.onClick)
        }

        inv.link(BACK_SLOT, Material.ARROW, g("menus.admin_perks.back")) { AdminMenu(plugin) }
    }

    private data class MenuAction(
        val item: ItemStack,
        val onClick: (Player) -> Unit
    )

    private companion object {
        const val BACK_SLOT = 18
    }
}

