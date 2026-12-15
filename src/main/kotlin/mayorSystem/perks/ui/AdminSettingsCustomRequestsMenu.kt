package mayorSystem.perks.ui

import mayorSystem.MayorPlugin
import mayorSystem.config.CustomRequestCondition
import mayorSystem.system.ui.AdminSettingsMenu
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory
import kotlinx.coroutines.launch

class AdminSettingsCustomRequestsMenu(plugin: MayorPlugin) : Menu(plugin, "admin_settings_custom_requests") {

    override val title: Component get() = gc("menus.admin_settings_custom_requests.title")
    override val rows: Int = 3

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val s = plugin.settings
        val condition = s.customRequestCondition
        val reqLimit = s.customRequestsLimitPerTerm

        val condReadable = when (condition) {
            CustomRequestCondition.DISABLED -> g("menus.admin_settings_custom_requests.disabled_requests_blocked")
            CustomRequestCondition.NONE -> g("menus.admin_settings_custom_requests.none_any_candidate")
            CustomRequestCondition.ELECTED_ONCE -> g("menus.admin_settings_custom_requests.elected_once_must_have_been_mayor_once")
            CustomRequestCondition.APPLY_REQUIREMENTS -> g("menus.admin_settings_custom_requests.apply_requirements_must_meet_apply_requirements")
        }

        val customReqItem = icon(
            Material.COMPARATOR,
            g("menus.admin_settings_custom_requests.custom_perk_requests"),
            listOf(
                g("menus.admin_settings_custom_requests.condition", mapOf("cond_readable" to condReadable)),
                g("menus.admin_settings_custom_requests.limit_per_term", mapOf("req_limit" to reqLimit.toString())),
                "",
                g("menus.admin_settings_custom_requests.left_click_next_condition"),
                g("menus.admin_settings_custom_requests.right_click_previous_condition"),
                g("menus.admin_settings_custom_requests.shift_left_right_adjust_limit")
            )
        )
        inv.setItem(13, customReqItem)
        setConfirm(13, customReqItem) { p, click ->
            val update = when (click) {
                ClickType.SHIFT_LEFT -> {
                    val nextLimit = (reqLimit + 1).coerceAtLeast(0)
                    SettingsUpdate(
                        "custom_requests.limit_per_term",
                        nextLimit,
                        "admin.settings.custom_limit_set",
                        mapOf("value" to nextLimit.toString())
                    )
                }
                ClickType.SHIFT_RIGHT -> {
                    val nextLimit = (reqLimit - 1).coerceAtLeast(0)
                    SettingsUpdate(
                        "custom_requests.limit_per_term",
                        nextLimit,
                        "admin.settings.custom_limit_set",
                        mapOf("value" to nextLimit.toString())
                    )
                }
                ClickType.LEFT -> {
                    val next = condition.next()
                    SettingsUpdate(
                        "custom_requests.request_condition",
                        next.name,
                        "admin.settings.custom_condition_set",
                        mapOf("value" to next.name)
                    )
                }
                ClickType.RIGHT -> {
                    val next = condition.prev()
                    SettingsUpdate(
                        "custom_requests.request_condition",
                        next.name,
                        "admin.settings.custom_condition_set",
                        mapOf("value" to next.name)
                    )
                }
                else -> {
                    denyClick()
                    return@setConfirm
                }
            }
            plugin.scope.launch(plugin.mainDispatcher) {
                val result = plugin.adminUseCases.settings.updateSettingsConfig(
                    p,
                    update.path,
                    update.value,
                    update.messageKey,
                    update.placeholders
                )
                dispatchResult(p, result, denyOnNonSuccess = true)
                plugin.gui.open(p, AdminSettingsCustomRequestsMenu(plugin))
            }
        }

        val back = icon(Material.ARROW, g("menus.admin_settings_custom_requests.back"))
        inv.setItem(18, back)
        set(18, back) { p -> plugin.gui.open(p, AdminSettingsMenu(plugin)) }
    }

    private data class SettingsUpdate(
        val path: String,
        val value: Any?,
        val messageKey: String,
        val placeholders: Map<String, String>
    )
}
