package mayorSystem.candidates.ui

import mayorSystem.MayorPlugin
import mayorSystem.data.ApplyBan
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Choose ban type for a player.
 */
class AdminApplyBanTypeMenu(
    plugin: MayorPlugin,
    private val targetUuid: UUID,
    private val targetName: String,
    private val currentBan: ApplyBan? = null,
    private val banLoaded: Boolean = false
) : Menu(plugin, "admin_apply_ban_type") {

    override val title: Component get() = gc("menus.admin_apply_ban_type.title")
    override val rows: Int = 3

    override fun draw(player: Player, inv: Inventory) {
        border(inv)
        if (!banLoaded) {
            inv.setItem(4, icon(Material.CLOCK, g("menus.admin_apply_ban_type.loading_ban_state")))
            plugin.scope.launch(plugin.mainDispatcher) {
                val ban = withContext(Dispatchers.IO) {
                    plugin.store.activeApplyBan(targetUuid)
                }
                if (player.isOnline) {
                    plugin.gui.open(player, AdminApplyBanTypeMenu(plugin, targetUuid, targetName, ban, banLoaded = true))
                }
            }
        }

        // Target
        inv.setItem(
            13,
            playerHead(
                targetUuid,
                "<yellow>$targetName</yellow>",
                listOf(
                    g("menus.admin_apply_ban_type.ban_this_player_from_applying_to_elections"),
                    g("menus.admin_apply_ban_type.uuid", mapOf("target_uuid" to targetUuid.toString()))
                )
            )
        )

        // Perma ban
        inv.setItem(
            11,
            icon(
                Material.BARRIER,
                g("menus.admin_apply_ban_type.permanent_ban"),
                listOf(
                    g("menus.admin_apply_ban_type.blocks_applying_forever"),
                    g("menus.admin_apply_ban_type.can_be_removed_later")
                )
            )
        )
        setConfirm(11, inv.getItem(11)!!) { admin ->
            plugin.scope.launch(plugin.mainDispatcher) {
                val result = plugin.adminUseCases.candidates.setApplyBanPermanent(admin, targetUuid, targetName)
                dispatchResult(admin, result, denyOnNonSuccess = true)
                if (result.isSuccess) plugin.gui.open(admin, AdminApplyBanTypeMenu(plugin, targetUuid, targetName))
            }
        }

        // Temp ban
        inv.setItem(
            15,
            icon(
                Material.CLOCK,
                g("menus.admin_apply_ban_type.temporary_ban"),
                listOf(
                    g("menus.admin_apply_ban_type.choose_a_duration")
                )
            )
        )
        set(15, inv.getItem(15)!!) { admin ->
            // Provide a back menu so the duration menu can return here.
            plugin.gui.open(admin, AdminApplyBanDurationMenu(plugin, targetUuid, targetName, this))
        }

        // Unban
        inv.setItem(
            22,
            icon(
                Material.MILK_BUCKET,
                g("menus.admin_apply_ban_type.unban"),
                listOf(
                    g("menus.admin_apply_ban_type.remove_any_apply_ban")
                )
            )
        )
        setConfirm(22, inv.getItem(22)!!) { admin ->
            plugin.scope.launch(plugin.mainDispatcher) {
                val result = plugin.adminUseCases.candidates.clearApplyBan(admin, targetUuid)
                dispatchResult(admin, result, denyOnNonSuccess = true)
                if (result.isSuccess) plugin.gui.open(admin, AdminApplyBanTypeMenu(plugin, targetUuid, targetName))
            }
        }

        // Current state
        val ban = currentBan
        inv.setItem(
            4,
            icon(
                if (ban == null) Material.LIME_DYE else Material.RED_DYE,
                if (ban == null) g("menus.admin_apply_ban_type.not_banned") else g("menus.admin_apply_ban_type.banned"),
                if (ban == null) listOf(g("menus.admin_apply_ban_type.this_player_can_apply_normally")) else {
                    val until = ban.until
                    val lines = mutableListOf<String>()
                    if (ban.permanent) lines.add(g("menus.admin_apply_ban_type.permanent"))
                    else if (until != null) lines.add(g("menus.admin_apply_ban_type.until", mapOf("value" to BAN_TIME_FMT.format(until))))
                    else lines.add(g("menus.admin_apply_ban_type.unknown_duration"))
                    lines
                }
            )
        )

        // Back
        inv.setItem(18, icon(Material.ARROW, g("menus.common.back.name")))
        set(18, inv.getItem(18)!!) { admin ->
            plugin.gui.open(admin, AdminApplyBanSearchMenu(plugin))
        }
    }

    private companion object {
        private val BAN_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm XXX")
    }
}

