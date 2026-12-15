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
            inv.info(13, Material.BARRIER,
                g("menus.admin_messaging.no_permission"),
                g("menus.admin_messaging.you_do_not_have_access_to_messaging")
            )
            inv.link(18, Material.ARROW, g("menus.admin_messaging.back")) { AdminSettingsMenu(plugin) }
            return
        }

        inv.link(11, Material.WRITABLE_BOOK,
            g("menus.admin_messaging.chat_prompts"),
            g("menus.admin_messaging.max_lengths_for_bio_and_request_fields")
        ) { AdminSettingsChatPromptsMenu(plugin) }

        inv.link(15, Material.BELL,
            g("menus.admin_messaging.election_broadcasts"),
            g("menus.admin_messaging.toggle_election_announcements")
        ) { AdminBroadcastSettingsMenu(plugin) }

        inv.link(18, Material.ARROW, g("menus.admin_messaging.back")) { AdminSettingsMenu(plugin) }
    }
}

