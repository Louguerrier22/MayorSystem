package mayorSystem.messaging.ui

import mayorSystem.MayorPlugin
import mayorSystem.system.ui.AdminSettingsMenu
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory

/**
 * Admin settings for chat prompt max lengths.
 *
 * This controls:
 * - Candidate bio prompt length
 * - Custom perk request title length
 * - Custom perk request description length
 */
class AdminSettingsChatPromptsMenu(plugin: MayorPlugin) : Menu(plugin, "admin_settings_chat_prompts") {

    override val title: Component get() = gc("menus.admin_settings_chat_prompts.title")
    override val rows: Int = 3

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val s = plugin.settings

        val stepHelp = listOf(
            g("menus.admin_settings_chat_prompts.left_right_5"),
            g("menus.admin_settings_chat_prompts.shift_25")
        )

        fun limit(
            slot: Int,
            material: Material,
            field: String,
            name: String,
            usage: String,
            max: Int,
            rangeKey: String,
            current: () -> Int
        ) {
            val lore = stepHelp + listOf(g(rangeKey), "", g(usage))
            val item = icon(material, g(name, mapOf("value" to current().toString())), lore)
            inv.confirmButton(slot, item) { p, click ->
                val next = nextInt(current(), click, max) ?: return@confirmButton denyClick()
                saveSettingAndReopen(
                    p, "ux.chat_prompts.max_length.$field", next, "admin.settings.chat_prompts_set",
                    mapOf("field" to field, "value" to next.toString())
                ) { AdminSettingsChatPromptsMenu(plugin) }
            }
        }

        limit(11, Material.NAME_TAG, "bio",
            "menus.admin_settings_chat_prompts.bio_max_length",
            "menus.admin_settings_chat_prompts.used_for_candidate_bio_editing",
            500,
            "menus.admin_settings_chat_prompts.min_1_max_500"
        ) { s.chatPromptMaxBioChars }
        limit(13, Material.OAK_SIGN, "title",
            "menus.admin_settings_chat_prompts.request_title_max_length",
            "menus.admin_settings_chat_prompts.used_for_custom_perk_request_titles",
            128,
            "menus.admin_settings_chat_prompts.min_1_max_128"
        ) { s.chatPromptMaxTitleChars }
        limit(15, Material.BOOK, "description",
            "menus.admin_settings_chat_prompts.request_description_max_length",
            "menus.admin_settings_chat_prompts.used_for_custom_perk_request_descriptions",
            500,
            "menus.admin_settings_chat_prompts.min_1_max_500"
        ) { s.chatPromptMaxDescChars }

        inv.link(18, Material.ARROW, g("menus.admin_settings_chat_prompts.back")) { AdminSettingsMenu(plugin) }
    }

    internal fun nextInt(current: Int, click: ClickType, max: Int = 500): Int? {
        val delta = when {
            click == ClickType.SHIFT_LEFT -> 25
            click == ClickType.SHIFT_RIGHT -> -25
            click == ClickType.LEFT -> 5
            click == ClickType.RIGHT -> -5
            else -> return null
        }
        return (current + delta).coerceIn(1, max)
    }
}

