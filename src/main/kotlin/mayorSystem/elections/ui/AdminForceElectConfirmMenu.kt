package mayorSystem.elections.ui

import mayorSystem.MayorPlugin
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import java.time.Instant
import kotlinx.coroutines.launch

class AdminForceElectConfirmMenu(plugin: MayorPlugin) : Menu(plugin, "admin_force_elect_confirm") {

    override val title: Component get() = gc("menus.admin_force_elect_confirm.title")
    override val rows: Int = 3

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val session = AdminForceElectFlow.get(player.uniqueId)
        if (session == null) {
            plugin.gui.open(player, AdminForceElectMenu(plugin))
            return
        }

        val term = session.termIndex
        val allowed = plugin.settings.perksAllowed(term)
        val chosen = session.chosenPerks
        val modeLabel = if (session.mode == AdminForceElectFlow.Mode.SET_FORCED) g("menus.admin_force_elect_confirm.set_forced") else g("menus.admin_force_elect_confirm.elect_now")

        val perkNames = chosen.map { plugin.perks.displayNameFor(term, it, player) }

        val summaryLore = buildList {
            add(g("menus.admin_force_elect_confirm.target", mapOf("target" to session.targetName)))
            add(g("menus.admin_force_elect_confirm.term", mapOf("term" to (term + 1).toString())))
            add(g("menus.admin_force_elect_confirm.mode", mapOf("mode_label" to modeLabel)))
            add(g("menus.admin_force_elect_confirm.selected", mapOf("selected" to chosen.size.toString(), "allowed" to allowed.toString())))
            add("")
            if (perkNames.isEmpty()) {
                add(g("menus.admin_force_elect_confirm.no_perks_selected_yet"))
                add(g("menus.admin_force_elect_confirm.go_back_and_pick_perks"))
            } else {
                add(g("menus.admin_force_elect_confirm.perks"))
                perkNames.take(10).forEach { n -> add("<gray>•</gray> $n") }
                if (perkNames.size > 10) add(g("menus.admin_force_elect_confirm.more", mapOf("value" to (perkNames.size - 10).toString())))
            }
            add("")
            add(g("menus.admin_force_elect_confirm.force_elect_ignores_apply_requirements_and_cost"))
            if (session.mode == AdminForceElectFlow.Mode.SET_FORCED) {
                add(g("menus.admin_force_elect_confirm.forced_mayor_won_t_start_the_term"))
            }
        }

        inv.setItem(13, icon(Material.BOOK, g("menus.admin_force_elect_confirm.review_force_elect"), summaryLore))

        // Back to sections (navigation click)
        val back = icon(Material.ARROW, g("menus.common.back.name"), listOf(g("menus.admin_force_elect_confirm.adjust_perks")))
        inv.setItem(18, back)
        set(18, back) { p, _ -> plugin.gui.open(p, AdminForceElectSectionsMenu(plugin)) }

        // Cancel (left) / Confirm (right) — consistent confirmation layout
        val cancel = icon(Material.RED_DYE, g("menus.common.cancel.name"), listOf(g("menus.admin_force_elect_confirm.discard_changes")))
        inv.setItem(11, cancel)
        setDeny(11, cancel) { p, _ ->
            AdminForceElectFlow.clear(p.uniqueId)
            plugin.gui.open(p, AdminForceElectMenu(plugin))
        }

        val confirmLore = if (session.mode == AdminForceElectFlow.Mode.SET_FORCED) {
            listOf(
                g("menus.admin_force_elect_confirm.this_will"),
                g("menus.admin_force_elect_confirm.set_perks"),
                g("menus.admin_force_elect_confirm.set_forced_mayor"),
                g("menus.admin_force_elect_confirm.apply_when_term_starts"),
                "",
                g("menus.admin_force_elect_confirm.double_check_the_perks_above")
            )
        } else {
            listOf(
                g("menus.admin_force_elect_confirm.this_will"),
                g("menus.admin_force_elect_confirm.set_perks"),
                g("menus.admin_force_elect_confirm.elect_immediately"),
                "",
                g("menus.admin_force_elect_confirm.double_check_the_perks_above")
            )
        }
        val confirm = icon(
            Material.LIME_DYE,
            g("menus.common.confirm.name"),
            confirmLore
        )
        inv.setItem(15, confirm)
        setConfirm(15, confirm) { p -> confirmForceElect(p) }
    }

    private fun confirmForceElect(admin: Player) {
        val session = AdminForceElectFlow.get(admin.uniqueId) ?: run {
            plugin.gui.open(admin, AdminForceElectMenu(plugin))
            return
        }

        val blocked = blockedReason(mayorSystem.config.SystemGateOption.SCHEDULE)
        if (blocked != null) {
            denyMm(admin, blocked)
            return
        }

        val now = Instant.now()
        val electionTerm = plugin.termService.computeCached(now).second
        if (electionTerm != session.termIndex) {
            denyMsg(admin, "admin.election.term_changed")
            AdminForceElectFlow.clear(admin.uniqueId)
            plugin.gui.open(admin, AdminForceElectMenu(plugin))
            return
        }

        val allowed = plugin.settings.perksAllowed(session.termIndex)
        if (session.chosenPerks.size != allowed) {
            denyMsg(
                admin,
                "admin.perks.perk_exact",
                mapOf("limit" to allowed.toString(), "selected" to session.chosenPerks.size.toString())
            )
            plugin.gui.open(admin, AdminForceElectSectionsMenu(plugin))
            return
        }

        val violations = plugin.perks.sectionLimitViolations(session.chosenPerks)
        if (violations.isNotEmpty()) {
            val summary = violations.joinToString(", ") { "${it.first} (${it.second})" }
            denyMsg(admin, "admin.perks.section_limit_violation", mapOf("sections" to summary))
            plugin.gui.open(admin, AdminForceElectSectionsMenu(plugin))
            return
        }

        val name = session.targetName.ifBlank { "Unknown" }
        plugin.scope.launch(plugin.mainDispatcher) {
            val result = if (session.mode == AdminForceElectFlow.Mode.SET_FORCED) {
                plugin.adminUseCases.elections.setForcedMayorWithPerks(
                    admin,
                    session.termIndex,
                    session.target,
                    name,
                    session.chosenPerks
                )
            } else {
                plugin.adminUseCases.elections.forceElectNowWithPerks(
                    admin,
                    session.termIndex,
                    session.target,
                    name,
                    session.chosenPerks
                )
            }
            AdminForceElectFlow.clear(admin.uniqueId)
            if (result.isSuccess && session.mode == AdminForceElectFlow.Mode.SET_FORCED) {
                dispatchResult(admin, result)
                plugin.messages.msg(admin, "admin.election.forced_mayor_hint")
            } else {
                dispatchResult(admin, result, denyOnNonSuccess = true)
            }
            plugin.gui.open(admin, AdminElectionMenu(plugin))
        }
    }
}

