package mayorSystem.system.ui

import mayorSystem.MayorPlugin
import mayorSystem.candidates.ui.AdminSettingsApplyMenu
import mayorSystem.elections.ui.AdminElectionSettingsMenu
import mayorSystem.elections.ui.AdminSettingsTermMenu
import mayorSystem.governance.ui.GovernanceSettingsMenu
import mayorSystem.messaging.ui.AdminBroadcastSettingsMenu
import mayorSystem.messaging.ui.AdminSettingsChatPromptsMenu
import mayorSystem.perks.ui.AdminPerkCatalogMenu
import mayorSystem.perks.ui.AdminSettingsCustomRequestsMenu
import mayorSystem.security.Perms
import mayorSystem.system.ui.AdminDisplayMenu
import mayorSystem.system.ui.AdminMenu
import mayorSystem.system.ui.AdminSettingsMayorGroupMenu
import mayorSystem.ui.Menu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory

class AdminSettingsMenu(plugin: MayorPlugin) : Menu(plugin, "admin_settings") {

    override val title: Component get() = gc("menus.admin_settings.title")
    override val rows: Int = 5

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val canSystem = player.hasPermission(Perms.ADMIN_SETTINGS_EDIT)
                || player.hasPermission(Perms.ADMIN_SYSTEM_TOGGLE)
        val canGovernance = player.hasPermission(Perms.ADMIN_GOVERNANCE_EDIT)
                || player.hasPermission(Perms.ADMIN_SETTINGS_EDIT)
        val canTerm = player.hasPermission(Perms.ADMIN_SETTINGS_EDIT)
        val canElectionRules = player.hasPermission(Perms.ADMIN_SETTINGS_EDIT)
        val canApply = player.hasPermission(Perms.ADMIN_SETTINGS_EDIT)
        val canCustomRequests = player.hasPermission(Perms.ADMIN_SETTINGS_EDIT)
        val canMessaging = player.hasPermission(Perms.ADMIN_MESSAGING_EDIT)
                || player.hasPermission(Perms.ADMIN_SETTINGS_EDIT)
        val canMayorGroup = Perms.hasAny(player, Perms.ADMIN_REWARD_PERMS)
        val canCatalog = player.hasPermission(Perms.ADMIN_PERKS_CATALOG)
        val canDisplay = player.hasPermission(Perms.ADMIN_SETTINGS_EDIT)
                || player.hasPermission(Perms.ADMIN_NPC_MAYOR)
                || player.hasPermission(Perms.ADMIN_HOLOGRAM_LEADERBOARD)

        val canAccess = canSystem
                || canGovernance
                || canTerm
                || canElectionRules
                || canApply
                || canCustomRequests
                || canMessaging
                || canMayorGroup
                || canCatalog
                || canDisplay

        if (!canAccess) {
            inv.setItem(
                13,
                icon(
                    Material.BARRIER,
                    g("menus.admin_settings.no_permission"),
                    listOf(g("menus.admin_settings.you_do_not_have_permission_to_access"))
                )
            )
            val back = icon(Material.ARROW, g("menus.admin_settings.back"))
            inv.setItem(36, back)
            set(36, back) { p -> plugin.gui.open(p, AdminMenu(plugin)) }
            return
        }

        if (canSystem) {
            val general = icon(
                Material.REDSTONE_TORCH,
                g("menus.admin_settings.system"),
                listOf(g("menus.admin_settings.enable_disable_core_features"))
            )
            inv.setItem(10, general)
            set(10, general) { p -> plugin.gui.open(p, AdminSettingsGeneralMenu(plugin)) }
        }

        if (canGovernance) {
            val governance = icon(
                Material.BELL,
                g("menus.admin_settings.governance"),
                listOf(g("menus.admin_settings.tie_policy_stepdown_bonus_terms"))
            )
            inv.setItem(12, governance)
            set(12, governance) { p -> plugin.gui.open(p, GovernanceSettingsMenu(plugin)) }
        }

        if (canTerm) {
            val term = icon(
                Material.CLOCK,
                g("menus.admin_settings.term_schedule"),
                listOf(g("menus.admin_settings.term_length_vote_window_start_time"))
            )
            inv.setItem(14, term)
            set(14, term) { p -> plugin.gui.open(p, AdminSettingsTermMenu(plugin)) }
        }

        if (canElectionRules) {
            val electionRules = icon(
                Material.TARGET,
                g("menus.admin_settings.election_rules"),
                listOf(g("menus.admin_settings.vote_change_rules_and_stepdown_re_apply"))
            )
            inv.setItem(16, electionRules)
            set(16, electionRules) { p -> plugin.gui.open(p, AdminElectionSettingsMenu(plugin)) }
        }

        if (canApply) {
            val apply = icon(
                Material.EMERALD,
                g("menus.admin_settings.apply_requirements"),
                listOf(g("menus.admin_settings.playtime_requirements_and_application_cost"))
            )
            inv.setItem(19, apply)
            set(19, apply) { p -> plugin.gui.open(p, AdminSettingsApplyMenu(plugin)) }
        }

        if (canCustomRequests) {
            val customReq = icon(
                Material.COMPARATOR,
                g("menus.admin_settings.custom_requests"),
                listOf(g("menus.admin_settings.who_can_request_perks_and_how_many"))
            )
            inv.setItem(21, customReq)
            set(21, customReq) { p -> plugin.gui.open(p, AdminSettingsCustomRequestsMenu(plugin)) }
        }

        if (canMessaging) {
            val prompts = icon(
                Material.WRITABLE_BOOK,
                g("menus.admin_settings.chat_prompts"),
                listOf(g("menus.admin_settings.max_lengths_for_bio_and_request_fields"))
            )
            inv.setItem(23, prompts)
            set(23, prompts) { p -> plugin.gui.open(p, AdminSettingsChatPromptsMenu(plugin)) }

            val broadcasts = icon(
                Material.BELL,
                g("menus.admin_settings.election_broadcasts"),
                listOf(g("menus.admin_settings.toggle_election_announcements"))
            )
            inv.setItem(25, broadcasts)
            set(25, broadcasts) { p -> plugin.gui.open(p, AdminBroadcastSettingsMenu(plugin)) }
        }

        if (canMayorGroup) {
            val mayorGroup = icon(
                Material.NAME_TAG,
                g("menus.admin_settings.display_reward"),
                listOf(g("menus.admin_settings.manage_rank_and_tag_rewards"))
            )
            inv.setItem(28, mayorGroup)
            set(28, mayorGroup) { p -> plugin.gui.open(p, AdminSettingsMayorGroupMenu(plugin)) }
        }

        if (canCatalog) {
            val catalog = icon(
                Material.CHEST,
                g("menus.admin_settings.perk_catalog"),
                listOf(g("menus.admin_settings.enable_disable_sections_and_perks"))
            )
            inv.setItem(30, catalog)
            set(30, catalog) { p -> plugin.gui.open(p, AdminPerkCatalogMenu(plugin)) }
        }

        if (canDisplay) {
            val display = icon(
                Material.ARMOR_STAND,
                g("menus.admin_settings.display_holograms"),
                listOf(g("menus.admin_settings.npc_leaderboard_hologram_controls"))
            )
            inv.setItem(32, display)
            set(32, display) { p -> plugin.gui.open(p, AdminDisplayMenu(plugin)) }
        }

        val back = icon(Material.ARROW, g("menus.admin_settings.back"))
        inv.setItem(36, back)
        set(36, back) { p -> plugin.gui.open(p, AdminMenu(plugin)) }
    }
}

