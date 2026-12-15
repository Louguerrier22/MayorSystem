package mayorSystem.system.ui

import mayorSystem.MayorPlugin
import mayorSystem.security.Perms
import mayorSystem.showcase.ShowcaseMode
import mayorSystem.showcase.ShowcaseTarget
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import kotlinx.coroutines.launch

class AdminDisplayMenu(plugin: MayorPlugin) : Menu(plugin, "admin_display") {

    override val title: Component get() = gc("menus.admin_display.title")
    override val rows: Int = 4

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val canMode = player.hasPermission(Perms.ADMIN_SETTINGS_EDIT)
        val canNpc = player.hasPermission(Perms.ADMIN_NPC_MAYOR)
        val canHologram = player.hasPermission(Perms.ADMIN_HOLOGRAM_LEADERBOARD)

        val mode = plugin.showcase.mode()
        val electionOpen = plugin.showcase.electionOpenNow()
        val desiredTarget = plugin.showcase.desiredTarget(electionOpen)
        val activeTarget = plugin.showcase.activeTarget()
        val modeLore = mutableListOf(g("menus.admin_display.current", mapOf("value" to mode.name)))
        if (mode == ShowcaseMode.SWITCHING) {
            val state = if (electionOpen) g("menus.admin_display.election_open") else g("menus.admin_display.election_closed")
            modeLore += g("menus.admin_display.target", mapOf("value" to desiredTarget.name, "state" to state))
            if (activeTarget != null && activeTarget != desiredTarget) {
                modeLore += g("menus.admin_display.active_fallback", mapOf("value" to activeTarget.name))
            }
        }
        modeLore += ""
        modeLore += g("menus.admin_display.switching_auto_swap_by_election_state")
        modeLore += g("menus.admin_display.individual_show_both_if_enabled")
        modeLore += ""
        modeLore += if (canMode) g("menus.admin_display.click_to_toggle") else g("menus.admin_display.requires_settings_permission")

        val modeItem = icon(
            Material.DAYLIGHT_DETECTOR,
            g("menus.admin_display.display_mode"),
            modeLore
        )
        inv.setItem(13, modeItem)
        set(13, modeItem) { p, _ ->
            if (!requirePerm(p, Perms.ADMIN_SETTINGS_EDIT)) return@set
            val next = if (mode == ShowcaseMode.SWITCHING) ShowcaseMode.INDIVIDUAL else ShowcaseMode.SWITCHING
            plugin.scope.launch(plugin.mainDispatcher) {
                val result = plugin.adminUseCases.settings.updateConfig(
                    p,
                    "showcase.mode",
                    next.name,
                    reload = false,
                    successKey = "admin.showcase.mode_set",
                    successPlaceholders = mapOf("mode" to next.name)
                )
                if (result.isSuccess) {
                    plugin.showcase.sync()
                }
                dispatchResult(p, result, denyOnNonSuccess = true)
                plugin.gui.open(p, AdminDisplayMenu(plugin))
            }
        }

        val npcEnabled = plugin.config.getBoolean("npc.mayor.enabled", false)
        val npcBackend = plugin.config.getString("npc.mayor.backend") ?: "<unknown>"

        val holoEnabled = plugin.config.getBoolean("hologram.leaderboard.enabled", false)
        val holoName = plugin.config.getString("hologram.leaderboard.name") ?: "mayorsystem_leaderboard"
        if (mode == ShowcaseMode.SWITCHING) {
            val slots = intArrayOf(21, 22, 23)
            when (desiredTarget) {
                ShowcaseTarget.NPC -> drawNpcControls(
                    inv,
                    npcEnabled,
                    npcBackend,
                    slots
                )
                ShowcaseTarget.HOLOGRAM -> drawHologramControls(
                    inv,
                    holoEnabled,
                    holoName,
                    slots
                )
            }
        } else {
            drawNpcControls(
                inv,
                npcEnabled,
                npcBackend,
                intArrayOf(19, 20, 21)
            )
            drawHologramControls(
                inv,
                holoEnabled,
                holoName,
                intArrayOf(23, 24, 25)
            )
        }

        val back = icon(Material.ARROW, g("menus.admin_display.back"))
        inv.setItem(27, back)
        set(27, back) { p -> plugin.gui.open(p, AdminSettingsMenu(plugin)) }
    }

    private fun drawNpcControls(
        inv: Inventory,
        enabled: Boolean,
        backend: String,
        slots: IntArray
    ) {
        val npcSpawn = icon(
            Material.ARMOR_STAND,
            g("menus.admin_display.spawn_move_npc"),
            listOf(
                g("menus.admin_display.enabled", mapOf("enabled" to booleanLabel(enabled))),
                g("menus.admin_display.backend", mapOf("backend" to backend)),
                "",
                g("menus.admin_display.spawn_or_move_the_mayor_npc_here")
            )
        )
        val npcUpdate = icon(
            Material.NAME_TAG,
            g("menus.admin_display.update_npc"),
            listOf(g("menus.admin_display.refresh_the_npc_skin_name"))
        )
        val npcRemove = icon(
            Material.BARRIER,
            g("menus.admin_display.remove_npc"),
            listOf(g("menus.admin_display.despawn_the_mayor_npc"))
        )

        inv.setItem(slots[0], npcSpawn)
        set(slots[0], npcSpawn) { p, _ ->
            if (!requirePerm(p, Perms.ADMIN_NPC_MAYOR)) return@set
            plugin.mayorNpc.spawnHere(p)
            plugin.gui.open(p, AdminDisplayMenu(plugin))
        }

        inv.setItem(slots[1], npcUpdate)
        set(slots[1], npcUpdate) { p, _ ->
            if (!requirePerm(p, Perms.ADMIN_NPC_MAYOR)) return@set
            plugin.mayorNpc.forceUpdate(p)
            plugin.gui.open(p, AdminDisplayMenu(plugin))
        }

        inv.setItem(slots[2], npcRemove)
        setConfirm(slots[2], npcRemove) { p, _ ->
            if (!requirePerm(p, Perms.ADMIN_NPC_MAYOR)) return@setConfirm
            plugin.mayorNpc.remove(p)
            plugin.gui.open(p, AdminDisplayMenu(plugin))
        }
    }

    private fun drawHologramControls(
        inv: Inventory,
        enabled: Boolean,
        name: String,
        slots: IntArray
    ) {
        val holoSpawn = icon(
            Material.END_CRYSTAL,
            g("menus.admin_display.spawn_move_hologram"),
            listOf(
                g("menus.admin_display.enabled", mapOf("enabled" to booleanLabel(enabled))),
                g("menus.admin_display.name", mapOf("name" to name)),
                "",
                g("menus.admin_display.spawn_or_move_the_leaderboard_hologram_here")
            )
        )
        val holoUpdate = icon(
            Material.PAPER,
            g("menus.admin_display.update_hologram"),
            listOf(g("menus.admin_display.refresh_hologram_lines_now"))
        )
        val holoRemove = icon(
            Material.BARRIER,
            g("menus.admin_display.remove_hologram"),
            listOf(g("menus.admin_display.despawn_the_leaderboard_hologram"))
        )

        inv.setItem(slots[0], holoSpawn)
        set(slots[0], holoSpawn) { p, _ ->
            if (!requirePerm(p, Perms.ADMIN_HOLOGRAM_LEADERBOARD)) return@set
            plugin.leaderboardHologram.spawnHere(p)
            plugin.gui.open(p, AdminDisplayMenu(plugin))
        }

        inv.setItem(slots[1], holoUpdate)
        set(slots[1], holoUpdate) { p, _ ->
            if (!requirePerm(p, Perms.ADMIN_HOLOGRAM_LEADERBOARD)) return@set
            plugin.leaderboardHologram.forceUpdate(p)
            plugin.gui.open(p, AdminDisplayMenu(plugin))
        }

        inv.setItem(slots[2], holoRemove)
        setConfirm(slots[2], holoRemove) { p, _ ->
            if (!requirePerm(p, Perms.ADMIN_HOLOGRAM_LEADERBOARD)) return@setConfirm
            plugin.leaderboardHologram.remove(p)
            plugin.gui.open(p, AdminDisplayMenu(plugin))
        }
    }
}
