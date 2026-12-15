package mayorSystem.messaging.ui

import mayorSystem.MayorPlugin
import mayorSystem.system.ui.AdminSettingsMenu
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory
import kotlinx.coroutines.launch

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

        val help = listOf(
            g("menus.admin_settings_chat_prompts.left_right_5"),
            g("menus.admin_settings_chat_prompts.shift_25"),
            g("menus.admin_settings_chat_prompts.min_1_max_500")
        )

        val bio = icon(
            Material.NAME_TAG,
            g("menus.admin_settings_chat_prompts.bio_max_length", mapOf("value" to s.chatPromptMaxBioChars.toString())),
            help + listOf("", g("menus.admin_settings_chat_prompts.used_for_candidate_bio_editing"))
        )
        inv.setItem(11, bio)
        setConfirm(11, bio) { p, click ->
            val next = nextInt(s.chatPromptMaxBioChars, click) ?: run {
                denyClick()
                return@setConfirm
            }
            plugin.scope.launch(plugin.mainDispatcher) {
                dispatchResult(
                    p,
                    plugin.adminUseCases.settings.updateSettingsConfig(
                        p,
                        "ux.chat_prompts.max_length.bio",
                        next,
                        "admin.settings.chat_prompts_set",
                        mapOf("field" to "bio", "value" to next.toString())
                    ),
                    denyOnNonSuccess = true
                )
                plugin.gui.open(p, AdminSettingsChatPromptsMenu(plugin))
            }
        }

        val title = icon(
            Material.OAK_SIGN,
            g("menus.admin_settings_chat_prompts.request_title_max_length", mapOf("value" to s.chatPromptMaxTitleChars.toString())),
            help + listOf("", g("menus.admin_settings_chat_prompts.used_for_custom_perk_request_titles"))
        )
        inv.setItem(13, title)
        setConfirm(13, title) { p, click ->
            val next = nextInt(s.chatPromptMaxTitleChars, click) ?: run {
                denyClick()
                return@setConfirm
            }
            plugin.scope.launch(plugin.mainDispatcher) {
                dispatchResult(
                    p,
                    plugin.adminUseCases.settings.updateSettingsConfig(
                        p,
                        "ux.chat_prompts.max_length.title",
                        next,
                        "admin.settings.chat_prompts_set",
                        mapOf("field" to "title", "value" to next.toString())
                    ),
                    denyOnNonSuccess = true
                )
                plugin.gui.open(p, AdminSettingsChatPromptsMenu(plugin))
            }
        }

        val desc = icon(
            Material.BOOK,
            g("menus.admin_settings_chat_prompts.request_description_max_length", mapOf("value" to s.chatPromptMaxDescChars.toString())),
            help + listOf("", g("menus.admin_settings_chat_prompts.used_for_custom_perk_request_descriptions"))
        )
        inv.setItem(15, desc)
        setConfirm(15, desc) { p, click ->
            val next = nextInt(s.chatPromptMaxDescChars, click) ?: run {
                denyClick()
                return@setConfirm
            }
            plugin.scope.launch(plugin.mainDispatcher) {
                dispatchResult(
                    p,
                    plugin.adminUseCases.settings.updateSettingsConfig(
                        p,
                        "ux.chat_prompts.max_length.description",
                        next,
                        "admin.settings.chat_prompts_set",
                        mapOf("field" to "description", "value" to next.toString())
                    ),
                    denyOnNonSuccess = true
                )
                plugin.gui.open(p, AdminSettingsChatPromptsMenu(plugin))
            }
        }

        val back = icon(Material.ARROW, g("menus.admin_settings_chat_prompts.back"))
        inv.setItem(18, back)
        set(18, back) { p -> plugin.gui.open(p, AdminSettingsMenu(plugin)) }
    }

    private fun nextInt(current: Int, click: ClickType): Int? {
        val delta = when {
            click == ClickType.SHIFT_LEFT -> 25
            click == ClickType.SHIFT_RIGHT -> -25
            click == ClickType.LEFT -> 5
            click == ClickType.RIGHT -> -5
            else -> return null
        }
        return (current + delta).coerceIn(1, 500)
    }
}

