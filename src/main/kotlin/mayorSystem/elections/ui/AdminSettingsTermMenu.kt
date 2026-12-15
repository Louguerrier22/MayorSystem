package mayorSystem.elections.ui

import mayorSystem.MayorPlugin
import mayorSystem.system.ui.AdminSettingsMenu
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.launch

class AdminSettingsTermMenu(plugin: MayorPlugin) : Menu(plugin, "admin_settings_term") {

    override val title: Component get() = gc("menus.admin_settings_term.title")
    override val rows: Int = 4

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val s = plugin.settings
        val currentTerm = if (plugin.hasTermService()) plugin.termService.computeCached(Instant.now()).first else -1
        val scheduleLocked = currentTerm >= 0

        val termItem = icon(
            Material.CLOCK,
            g("menus.admin_settings_term.term_length", mapOf("value" to s.termLength.toString())),
            scheduleLore(scheduleLocked, currentTerm, g("menus.admin_settings_term.left_right_1_day"), g("menus.admin_settings_term.shift_7_days"))
        )
        inv.setItem(11, termItem)
        setConfirm(11, termItem) { p, click ->
            if (scheduleLocked) {
                denyScheduleLocked(p, currentTerm)
                return@setConfirm
            }
            val delta = durationDelta(click, normal = Duration.ofDays(1), shifted = Duration.ofDays(7))
            if (delta == Duration.ZERO) {
                denyClick()
                return@setConfirm
            }
            val next = (s.termLength + delta).coerceAtLeast(Duration.ofDays(1))
            plugin.scope.launch(plugin.mainDispatcher) {
                dispatchResult(
                    p,
                    plugin.adminUseCases.settings.updateSettingsConfig(
                        p,
                        "term.length",
                        next.toString(),
                        "admin.settings.term_length_set",
                        mapOf("value" to next.toString())
                    ),
                    denyOnNonSuccess = true
                )
                plugin.gui.open(p, AdminSettingsTermMenu(plugin))
            }
        }

        val voteItem = icon(
            Material.PAPER,
            g("menus.admin_settings_term.vote_window", mapOf("value" to s.voteWindow.toString())),
            scheduleLore(scheduleLocked, currentTerm, g("menus.admin_settings_term.left_right_6_hours"), g("menus.admin_settings_term.shift_1_day"))
        )
        inv.setItem(13, voteItem)
        setConfirm(13, voteItem) { p, click ->
            if (scheduleLocked) {
                denyScheduleLocked(p, currentTerm)
                return@setConfirm
            }
            val delta = durationDelta(click, normal = Duration.ofHours(6), shifted = Duration.ofDays(1))
            if (delta == Duration.ZERO) {
                denyClick()
                return@setConfirm
            }
            val next = (s.voteWindow + delta).coerceAtLeast(Duration.ofHours(1))
            plugin.scope.launch(plugin.mainDispatcher) {
                dispatchResult(
                    p,
                    plugin.adminUseCases.settings.updateSettingsConfig(
                        p,
                        "term.vote_window",
                        next.toString(),
                        "admin.settings.vote_window_set",
                        mapOf("value" to next.toString())
                    ),
                    denyOnNonSuccess = true
                )
                plugin.gui.open(p, AdminSettingsTermMenu(plugin))
            }
        }

        val startItem = icon(
            Material.COMPASS,
            g("menus.admin_settings_term.first_term_start"),
            buildList {
                add("<white>${s.firstTermStart}</white>")
                if (scheduleLocked) {
                    add(g("menus.admin_settings_term.locked_after_the_schedule_has_started"))
                    add(g("menus.admin_settings_term.current_term", mapOf("term" to (currentTerm + 1).toString())))
                } else {
                    add(g("menus.admin_settings_term.left_right_1_hour"))
                    add(g("menus.admin_settings_term.shift_1_day"))
                }
            }
        )
        inv.setItem(15, startItem)
        setConfirm(15, startItem) { p, click ->
            if (scheduleLocked) {
                denyScheduleLocked(p, currentTerm)
                return@setConfirm
            }
            val delta = durationDelta(click, normal = Duration.ofHours(1), shifted = Duration.ofDays(1))
            if (delta == Duration.ZERO) {
                denyClick()
                return@setConfirm
            }
            val next = s.firstTermStart.plusSeconds(delta.seconds)
            plugin.scope.launch(plugin.mainDispatcher) {
                dispatchResult(
                    p,
                    plugin.adminUseCases.settings.updateSettingsConfig(
                        p,
                        "term.first_term_start",
                        next.toString(),
                        "admin.settings.first_term_start_set",
                        mapOf("value" to next.toString())
                    ),
                    denyOnNonSuccess = true
                )
                plugin.gui.open(p, AdminSettingsTermMenu(plugin))
            }
        }

        val perksItem = icon(
            Material.DIAMOND,
            g("menus.admin_settings_term.perks_per_term", mapOf("value" to s.perksPerTerm.toString())),
            listOf(g("menus.admin_settings_term.left_right_1"), g("menus.admin_settings_term.shift_5"))
        )
        inv.setItem(22, perksItem)
        setConfirm(22, perksItem) { p, click ->
            val delta = intDelta(click, normal = 1, shifted = 5)
            if (delta == 0) {
                denyClick()
                return@setConfirm
            }
            val next = (s.perksPerTerm + delta).coerceAtLeast(0)
            plugin.scope.launch(plugin.mainDispatcher) {
                dispatchResult(
                    p,
                    plugin.adminUseCases.settings.updateSettingsConfig(
                        p,
                        "term.perks_per_term",
                        next,
                        "admin.settings.perks_per_term_set",
                        mapOf("value" to next.toString())
                    ),
                    denyOnNonSuccess = true
                )
                plugin.gui.open(p, AdminSettingsTermMenu(plugin))
            }
        }

        val timingLabel = if (s.electionAfterTermEnd) g("menus.admin_settings_term.after_term_ends") else g("menus.admin_settings_term.while_term")
        val timingItem = icon(
            Material.REPEATER,
            g("menus.admin_settings_term.election_timing", mapOf("timing_label" to timingLabel)),
            listOf(
                g("menus.admin_settings_term.while_term_vote_window_before_next_term"),
                g("menus.admin_settings_term.after_term_vote_window_after_term_ends"),
                "",
                if (scheduleLocked) g("menus.admin_settings_term.locked_after_the_schedule_has_started") else g("menus.admin_settings_term.click_to_toggle")
            )
        )
        inv.setItem(20, timingItem)
        set(20, timingItem) { p, _ ->
            if (scheduleLocked) {
                denyScheduleLocked(p, currentTerm)
                return@set
            }
            val next = !s.electionAfterTermEnd
            val label = if (next) "AFTER_TERM" else "WHILE_TERM"
            plugin.scope.launch(plugin.mainDispatcher) {
                dispatchResult(
                    p,
                    plugin.adminUseCases.settings.updateSettingsConfig(
                        p,
                        "term.election_after_term_end",
                        next,
                        "admin.settings.election_timing_set",
                        mapOf("value" to label)
                    ),
                    denyOnNonSuccess = true
                )
                plugin.gui.open(p, AdminSettingsTermMenu(plugin))
            }
        }

        val back = icon(Material.ARROW, g("menus.admin_settings_term.back"))
        inv.setItem(27, back)
        set(27, back) { p -> plugin.gui.open(p, AdminSettingsMenu(plugin)) }
    }

    private fun durationDelta(click: ClickType, normal: Duration, shifted: Duration): Duration = when (click) {
        ClickType.LEFT -> normal
        ClickType.RIGHT -> normal.negated()
        ClickType.SHIFT_LEFT -> shifted
        ClickType.SHIFT_RIGHT -> shifted.negated()
        else -> Duration.ZERO
    }

    private fun intDelta(click: ClickType, normal: Int, shifted: Int): Int = when (click) {
        ClickType.LEFT -> normal
        ClickType.RIGHT -> -normal
        ClickType.SHIFT_LEFT -> shifted
        ClickType.SHIFT_RIGHT -> -shifted
        else -> 0
    }

    private fun scheduleLore(locked: Boolean, currentTerm: Int, vararg editableLines: String): List<String> =
        if (locked) {
            listOf(
                g("menus.admin_settings_term.locked_after_the_schedule_has_started"),
                g("menus.admin_settings_term.current_term", mapOf("term" to (currentTerm + 1).toString()))
            )
        } else {
            editableLines.toList()
        }

    private fun denyScheduleLocked(player: Player, currentTerm: Int) {
        denyMsg(player, "admin.settings.first_term_start_locked", mapOf("term" to (currentTerm + 1).toString()))
    }
}

