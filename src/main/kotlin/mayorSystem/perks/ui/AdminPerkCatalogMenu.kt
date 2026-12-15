package mayorSystem.perks.ui

import mayorSystem.MayorPlugin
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
import kotlinx.coroutines.launch

class AdminPerkCatalogMenu(plugin: MayorPlugin) : Menu(plugin, "admin_perk_catalog") {
    override val title: Component get() = gc("menus.admin_perk_catalog.title")
    override val rows: Int = 6
    private var page: Int = 0

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val hasPerm = player.hasPermission(Perms.ADMIN_PERKS_CATALOG)
        if (!hasPerm) {
            inv.setItem(
                22,
                icon(
                    Material.BARRIER,
                    g("menus.admin_perk_catalog.no_permission"),
                    listOf(g("menus.admin_perk_catalog.you_do_not_have_permission_to_manage"))
                )
            )
            val back = icon(Material.ARROW, g("menus.common.back.name"))
            inv.setItem(45, back)
            set(45, back) { p -> plugin.gui.open(p, AdminPerksMenu(plugin)) }
            return
        }

        val header = icon(
            Material.BOOK,
            g("menus.admin_perk_catalog.perk_catalog"),
            listOf(
                g("menus.admin_perk_catalog.manage_perk_sections_and_perks"),
                g("menus.admin_perk_catalog.left_click_toggle_section"),
                g("menus.admin_perk_catalog.right_click_manage_perks")
            )
        )
        inv.setItem(4, header)

        val sec = plugin.config.getConfigurationSection("perks.sections")
        if (sec == null || sec.getKeys(false).isEmpty()) {
            inv.setItem(
                22,
                icon(
                    Material.BARRIER,
                    g("menus.admin_perk_catalog.no_perk_sections_configured"),
                    listOf(g("menus.admin_perk_catalog.configure_perks_sections_in_config_yml"))
                )
            )
        } else {
            val slots = contentSlots(inv)
            val ids = sec.getKeys(false).toList()
            val totalPages = menuPageCount(ids.size, slots.size)
            page = page.coerceIn(0, totalPages - 1)
            val shown = ids.drop(page * slots.size).take(slots.size)
            for ((index, id) in shown.withIndex()) {
                val slot = slots[index]
                val base = "perks.sections.$id"
                val enabled = plugin.config.getBoolean("$base.enabled", true)
                val name = plugin.config.getString("$base.display_name") ?: "<white>$id</white>"
                val iconMat = Material.matchMaterial(plugin.config.getString("$base.icon") ?: "CHEST") ?: Material.CHEST
                val blockReason = plugin.perks.perkSectionBlockReason(id)
                val available = blockReason == null

                val item = icon(
                    if (available) iconMat else Material.BARRIER,
                    if (available) g("menus.admin_perk_catalog.value", mapOf("name" to name, "state" to (if (enabled) g("menus.common.on") else g("menus.common.off")))) else g("menus.admin_perk_catalog.locked", mapOf("name" to name)),
                    buildList {
                        if (available) {
                            add(g("menus.admin_perk_catalog.left_click_toggle_section_2"))
                            add(g("menus.admin_perk_catalog.right_click_manage_perks_2"))
                        } else {
                            add("<red>$blockReason</red>")
                            add(g("menus.admin_perk_catalog.install_the_addon_to_enable"))
                        }
                    }
                )
                inv.setItem(slot, item)
                set(slot, item) { p, click ->
                    if (!available) {
                        denyMm(p, "<red>$blockReason</red>")
                        return@set
                    }
                    when (click) {
                        ClickType.RIGHT -> {
                            plugin.gui.open(p, AdminPerkSectionMenu(plugin, id))
                            return@set
                        }
                        ClickType.LEFT -> {
                            overrideClickSound(UiClickSound.CONFIRM)
                            plugin.scope.launch(plugin.mainDispatcher) {
                                val result = plugin.adminUseCases.perks.setPerkSectionEnabled(p, id, !enabled)
                                dispatchResult(p, result, denyOnNonSuccess = true)
                                if (result.isSuccess) {
                                    plugin.gui.open(p, this@AdminPerkCatalogMenu)
                                }
                            }
                        }
                        else -> {
                            denyClick()
                            return@set
                        }
                    }
                }

            }

            val prev = icon(Material.ARROW, g("menus.admin_perk_catalog.prev"))
            inv.setItem(46, prev)
            set(46, prev) { p ->
                if (page <= 0) {
                    denyClick()
                } else {
                    page -= 1
                    plugin.gui.open(p, this)
                }
            }

            val next = icon(Material.ARROW, g("menus.admin_perk_catalog.next"))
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

        val back = icon(Material.ARROW, g("menus.common.back.name"))
        inv.setItem(45, back)
        set(45, back) { p -> plugin.gui.open(p, AdminPerksMenu(plugin)) }
    }
}

