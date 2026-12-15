package mayorSystem.candidates.ui

import mayorSystem.MayorPlugin
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.launch

class AdminApplyBanDurationMenu(
    plugin: MayorPlugin,
    private val targetUuid: UUID,
    private val targetName: String,
    private val back: Menu
) : Menu(plugin, "admin_apply_ban_duration") {

    override val title: Component get() = gc("menus.admin_apply_ban_duration.title")
    override val rows: Int = 3

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val presets = listOf(
            1L to g("menus.admin_apply_ban_duration.days_1"),
            3L to g("menus.admin_apply_ban_duration.days_3"),
            7L to g("menus.admin_apply_ban_duration.days_7"),
            14L to g("menus.admin_apply_ban_duration.days_14"),
            30L to g("menus.admin_apply_ban_duration.days_30"),
            90L to g("menus.admin_apply_ban_duration.days_90")
        )

        var slot = 10
        for ((days, label) in presets) {
            val item = icon(
                Material.CLOCK,
                "<gold>$label</gold>",
                listOf(
                    g("menus.admin_apply_ban_duration.ban", mapOf("target_name" to targetName)),
                    g("menus.admin_apply_ban_duration.blocks_applying_for", mapOf("label" to label)),
                    "",
                    g("menus.admin_apply_ban_duration.click_to_apply")
                )
            )
            inv.setItem(slot, item)
            setConfirm(slot, item) { admin, _ ->
                plugin.scope.launch(plugin.mainDispatcher) {
                    val until = OffsetDateTime.now().plus(days, ChronoUnit.DAYS)
                    plugin.adminUseCases.candidates.setApplyBanTemp(admin, targetUuid, targetName, until)
                    plugin.messages.msg(admin, "admin.applyban.temp", mapOf("name" to targetName, "days" to days.toString()))
                    plugin.gui.open(admin, back)
                }
            }
            slot++
            if (slot == 17) slot = 19
        }

        inv.setItem(18, icon(Material.ARROW, g("menus.admin_apply_ban_duration.back")))
        set(18, inv.getItem(18)!!) { admin, _ -> plugin.gui.open(admin, back) }
    }
}
