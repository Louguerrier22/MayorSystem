package mayorSystem.perks.ui

import mayorSystem.MayorPlugin
import mayorSystem.security.Perms
import mayorSystem.ui.Menu
import mayorSystem.perks.ui.AdminPerksMenu
import mayorSystem.ui.UiClickSound
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory
import kotlinx.coroutines.launch

class AdminPerkSectionMenu(plugin: MayorPlugin, private val sectionId: String) : Menu(plugin, "admin_perk_section") {

    override val title: Component get() =
        gc("menus.admin_perk_section.title", mapOf("section" to mm.escapeTags(sectionId)))
    override val rows: Int = 6

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val hasPerm = player.hasPermission(Perms.ADMIN_PERKS_CATALOG)
        if (!hasPerm) {
            inv.setItem(
                22,
                icon(
                    Material.BARRIER,
                    g("menus.admin_perk_section.no_permission"),
                    listOf(g("menus.admin_perk_section.you_do_not_have_permission_to_manage"))
                )
            )
            val back = icon(Material.ARROW, g("menus.common.back.name"))
            inv.setItem(45, back)
            set(45, back) { p -> plugin.gui.open(p, AdminPerksMenu(plugin)) }
            return
        }

        val blockReason = plugin.perks.perkSectionBlockReason(sectionId)
        if (blockReason != null) {
            inv.setItem(
                22,
                icon(
                    Material.BARRIER,
                    g("menus.admin_perk_section.section_unavailable"),
                    listOf("<gray>${mm.escapeTags(blockReason)}</gray>", g("menus.admin_perk_section.install_the_addon_to_enable"))
                )
            )
            val back = icon(Material.ARROW, g("menus.common.back.name"))
            inv.setItem(45, back)
            set(45, back) { p -> plugin.gui.open(p, AdminPerkCatalogMenu(plugin)) }
            return
        }

        val base = "perks.sections.$sectionId"
        val enabled = plugin.config.getBoolean("$base.enabled", true)

        val toggleSection = icon(
            if (enabled) Material.LIME_DYE else Material.RED_DYE,
            g("menus.admin_perk_section.section_enabled", mapOf("enabled" to booleanLabel(enabled))),
            listOf(g("menus.admin_perk_section.toggle_this_entire_section"))
        )
        inv.setItem(4, toggleSection)
        setConfirm(4, toggleSection) { p ->
            plugin.scope.launch(plugin.mainDispatcher) {
                dispatchResult(p, plugin.adminUseCases.perks.setPerkSectionEnabled(p, sectionId, !enabled), denyOnNonSuccess = true)
                plugin.gui.open(p, AdminPerkSectionMenu(plugin, sectionId))
            }
        }

        val limitRaw = plugin.config.getInt("$base.pick_limit", 0)
        val limitLabel = if (limitRaw <= 0) g("menus.common.unlimited") else limitRaw.toString()
        val limitItem = icon(
            Material.COMPARATOR,
            g("menus.admin_perk_section.perk_limit", mapOf("limit_label" to limitLabel)),
            listOf(
                g("menus.admin_perk_section.max_perks_selectable_from_this_section"),
                "",
                g("menus.admin_perk_section.left_1"),
                g("menus.admin_perk_section.right_1"),
                g("menus.admin_perk_section.shift_left_5"),
                g("menus.admin_perk_section.shift_right_unlimited")
            )
        )
        inv.setItem(6, limitItem)
        setConfirm(6, limitItem) { p, click ->
            val current = plugin.config.getInt("$base.pick_limit", 0).coerceAtLeast(0)
            val next = when (click) {
                ClickType.SHIFT_LEFT -> current + 5
                ClickType.LEFT -> current + 1
                ClickType.SHIFT_RIGHT -> 0
                ClickType.RIGHT -> (current - 1).coerceAtLeast(0)
                else -> current
            }
            plugin.scope.launch(plugin.mainDispatcher) {
                dispatchResult(
                    p,
                    plugin.adminUseCases.perks.updatePerkConfig(p, "$base.pick_limit", next, "admin.perks.section_updated", mapOf("section" to sectionId, "state" to if (enabled) "ENABLED" else "DISABLED")),
                    denyOnNonSuccess = true
                )
                plugin.gui.open(p, AdminPerkSectionMenu(plugin, sectionId))
            }
        }

        val perks = plugin.perks.perksForSection(sectionId, includeDisabled = true)
        if (perks.isNotEmpty()) {
            val slots = contentSlots(inv)
            for ((index, perk) in perks.take(slots.size).withIndex()) {
                val slot = slots[index]
                val perkEnabled = perk.enabled
                val name = plugin.perks.resolveText(player, perk.displayNameMm)
                val lore = plugin.perks.resolveLore(player, perk.loreMm)
                val adminLore = plugin.perks.resolveLore(player, perk.adminLoreMm)

                val combinedLore = if (adminLore.isNotEmpty()) {
                    lore + listOf("") + adminLore
                } else {
                    lore
                }

                val item = icon(
                    if (perkEnabled) Material.LIME_DYE else Material.RED_DYE,
                    g("menus.admin_perk_section.value", mapOf("name" to name, "state" to (if (perkEnabled) g("menus.common.on") else g("menus.common.off")))),
                    combinedLore + buildList {
                        add("")
                        add(g("menus.admin_perk_section.click_to_toggle_this_perk"))
                    }
                )
                inv.setItem(slot, item)
                set(slot, item) { p ->
                    overrideClickSound(UiClickSound.CONFIRM)
                    plugin.scope.launch(plugin.mainDispatcher) {
                        dispatchResult(p, plugin.adminUseCases.perks.setPerkEnabled(p, sectionId, perk.id, !perkEnabled), denyOnNonSuccess = true)
                        plugin.gui.open(p, AdminPerkSectionMenu(plugin, sectionId))
                    }
                }
            }
        } else {
            val reason = plugin.perks.sectionEmptyReason(sectionId)
                ?: g("menus.admin_perk_section.empty_reason")
            inv.setItem(
                22,
                icon(
                    Material.BARRIER,
                    g("menus.admin_perk_section.no_perks_found"),
                    listOf("<gray>${mm.escapeTags(reason)}</gray>")
                )
            )
        }

        val back = icon(Material.ARROW, g("menus.common.back.name"))
        inv.setItem(45, back)
        set(45, back) { p -> plugin.gui.open(p, AdminPerkCatalogMenu(plugin)) }
    }
}

