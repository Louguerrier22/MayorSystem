package mayorSystem.messaging.ui

import mayorSystem.MayorPlugin
import mayorSystem.security.Perms
import mayorSystem.system.ui.AdminSettingsMenu
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory

class AdminMessagingMenu(plugin: MayorPlugin) : Menu(plugin, "admin_messaging") {

    override val title: Component get() = gc("menus.admin_messaging.title")
    override val rows: Int = 3

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val canEdit = player.hasPermission(Perms.ADMIN_MESSAGING_EDIT)
                || player.hasPermission(Perms.ADMIN_SETTINGS_EDIT)

        if (!canEdit) {
            inv.setItem(
                13,
                icon(
                    Material.BARRIER,
                    g("menus.admin_messaging.no_permission"),
                    listOf(g("menus.admin_messaging.you_do_not_have_access_to_messaging"))
                )
            )
            val back = icon(Material.ARROW, g("menus.admin_messaging.back"))
            inv.setItem(18, back)
            set(18, back) { p -> plugin.gui.open(p, AdminSettingsMenu(plugin)) }
            return
        }

        val prompts = icon(
            Material.WRITABLE_BOOK,
            g("menus.admin_messaging.chat_prompts"),
            listOf(g("menus.admin_messaging.max_lengths_for_bio_and_request_fields"))
        )
        inv.setItem(11, prompts)
        set(11, prompts) { p -> plugin.gui.open(p, AdminSettingsChatPromptsMenu(plugin)) }

        val broadcasts = icon(
            Material.BELL,
            g("menus.admin_messaging.election_broadcasts"),
            listOf(g("menus.admin_messaging.toggle_election_announcements"))
        )
        inv.setItem(15, broadcasts)
        set(15, broadcasts) { p -> plugin.gui.open(p, AdminBroadcastSettingsMenu(plugin)) }

        val back = icon(Material.ARROW, g("menus.admin_messaging.back"))
        inv.setItem(18, back)
        set(18, back) { p -> plugin.gui.open(p, AdminSettingsMenu(plugin)) }
    }
}

