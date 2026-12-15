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

class AdminBroadcastSettingsMenu(plugin: MayorPlugin) : Menu(plugin, "admin_broadcast_settings") {

    override val title: Component get() = gc("menus.admin_broadcast_settings.title")
    override val rows: Int = 3

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val bcEnabled = plugin.config.getBoolean("election.broadcast.enabled", true)
        val bcMode = normalizeMode(plugin.config.getString("election.broadcast.mode", "TITLE"), defaultMode = "TITLE")
        val voteMode = normalizeMode(plugin.config.getString("election.broadcast.vote.mode", "CHAT"), defaultMode = "CHAT")
        val applyMode = normalizeMode(plugin.config.getString("election.broadcast.apply.mode", "DISABLED"), defaultMode = "DISABLED")

        val lifecycleItem = icon(
            if (bcEnabled) Material.BELL else Material.GRAY_DYE,
            g("menus.admin_broadcast_settings.election_lifecycle_broadcasts"),
            listOf(
                g("menus.admin_broadcast_settings.broadcasts_election_open_new_mayor_no_candidates"),
                g("menus.admin_broadcast_settings.enabled", mapOf("bc_enabled" to booleanLabel(bcEnabled))),
                g("menus.admin_broadcast_settings.mode", mapOf("bc_mode" to bcMode)),
                "",
                g("menus.admin_broadcast_settings.left_click_toggle"),
                g("menus.admin_broadcast_settings.right_click_switch_chat_title_both")
            )
        )
        inv.setItem(11, lifecycleItem)
        setConfirm(11, lifecycleItem) { p, click ->
            if (click != ClickType.LEFT && click != ClickType.RIGHT) {
                denyClick()
                return@setConfirm
            }
            plugin.scope.launch(plugin.mainDispatcher) {
                val result = when (click) {
                    ClickType.RIGHT -> {
                        val next = when (bcMode) {
                            "TITLE" -> "CHAT"
                            "CHAT" -> "BOTH"
                            else -> "TITLE"
                        }
                        plugin.adminUseCases.settings.updateSettingsConfig(
                            p,
                            "election.broadcast.mode",
                            next,
                            "admin.settings.reloaded"
                        )
                    }
                    else -> plugin.adminUseCases.settings.updateSettingsConfig(
                        p,
                        "election.broadcast.enabled",
                        !bcEnabled,
                        "admin.settings.reloaded"
                    )
                }
                dispatchResult(p, result, denyOnNonSuccess = true)
                plugin.gui.open(p, AdminBroadcastSettingsMenu(plugin))
            }
        }

        val voteItem = icon(
            Material.PAPER,
            g("menus.admin_broadcast_settings.vote_activity_broadcast"),
            listOf(
                g("menus.admin_broadcast_settings.event_player_votes"),
                g("menus.admin_broadcast_settings.mode_2", mapOf("vote_mode" to voteMode)),
                "",
                g("menus.admin_broadcast_settings.click_cycle_disabled_chat_title_both")
            )
        )
        inv.setItem(13, voteItem)
        setConfirm(13, voteItem) { p, click ->
            if (click != ClickType.LEFT) {
                denyClick()
                return@setConfirm
            }
            plugin.scope.launch(plugin.mainDispatcher) {
                val next = nextMode(voteMode)
                dispatchResult(
                    p,
                    plugin.adminUseCases.settings.updateSettingsConfig(
                        p,
                        "election.broadcast.vote.mode",
                        next,
                        "admin.settings.reloaded"
                    ),
                    denyOnNonSuccess = true
                )
                plugin.gui.open(p, AdminBroadcastSettingsMenu(plugin))
            }
        }

        val applyItem = icon(
            Material.WRITABLE_BOOK,
            g("menus.admin_broadcast_settings.apply_activity_broadcast"),
            listOf(
                g("menus.admin_broadcast_settings.event_player_applies"),
                g("menus.admin_broadcast_settings.mode_3", mapOf("apply_mode" to applyMode)),
                "",
                g("menus.admin_broadcast_settings.click_cycle_disabled_chat_title_both")
            )
        )
        inv.setItem(15, applyItem)
        setConfirm(15, applyItem) { p, click ->
            if (click != ClickType.LEFT) {
                denyClick()
                return@setConfirm
            }
            plugin.scope.launch(plugin.mainDispatcher) {
                val next = nextMode(applyMode)
                dispatchResult(
                    p,
                    plugin.adminUseCases.settings.updateSettingsConfig(
                        p,
                        "election.broadcast.apply.mode",
                        next,
                        "admin.settings.reloaded"
                    ),
                    denyOnNonSuccess = true
                )
                plugin.gui.open(p, AdminBroadcastSettingsMenu(plugin))
            }
        }

        val back = icon(Material.ARROW, g("menus.admin_broadcast_settings.back"))
        inv.setItem(18, back)
        set(18, back) { p -> plugin.gui.open(p, AdminSettingsMenu(plugin)) }
    }

    private fun normalizeMode(raw: String?, defaultMode: String): String {
        return when (raw?.uppercase()) {
            "DISABLED", "NONE", "OFF" -> "DISABLED"
            "CHAT" -> "CHAT"
            "BOTH" -> "BOTH"
            "TITLE" -> "TITLE"
            else -> defaultMode
        }
    }

    private fun nextMode(current: String): String {
        return when (current) {
            "DISABLED" -> "CHAT"
            "CHAT" -> "TITLE"
            "TITLE" -> "BOTH"
            else -> "DISABLED"
        }
    }
}

