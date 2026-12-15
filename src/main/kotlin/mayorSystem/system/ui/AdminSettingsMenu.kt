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
            inv.info(13, Material.BARRIER,
                g("menus.admin_settings.no_permission"),
                g("menus.admin_settings.you_do_not_have_permission_to_access")
            )
            inv.link(36, Material.ARROW, g("menus.admin_settings.back")) { AdminMenu(plugin) }
            return
        }

        if (canSystem) {
            inv.link(10, Material.REDSTONE_TORCH,
                g("menus.admin_settings.system"),
                g("menus.admin_settings.enable_disable_core_features")
            ) { AdminSettingsGeneralMenu(plugin) }
        }

        if (canGovernance) {
            inv.link(12, Material.BELL,
                g("menus.admin_settings.governance"),
                g("menus.admin_settings.tie_policy_stepdown_bonus_terms")
            ) { GovernanceSettingsMenu(plugin) }
        }

        if (canTerm) {
            inv.link(14, Material.CLOCK,
                g("menus.admin_settings.term_schedule"),
                g("menus.admin_settings.term_length_vote_window_start_time")
            ) { AdminSettingsTermMenu(plugin) }
        }

        if (canElectionRules) {
            inv.link(16, Material.TARGET,
                g("menus.admin_settings.election_rules"),
                g("menus.admin_settings.vote_change_rules_and_stepdown_re_apply")
            ) { AdminElectionSettingsMenu(plugin) }
        }

        if (canApply) {
            inv.link(19, Material.EMERALD,
                g("menus.admin_settings.apply_requirements"),
                g("menus.admin_settings.playtime_requirements_and_application_cost")
            ) { AdminSettingsApplyMenu(plugin) }
        }

        if (canCustomRequests) {
            inv.link(21, Material.COMPARATOR,
                g("menus.admin_settings.custom_requests"),
                g("menus.admin_settings.who_can_request_perks_and_how_many")
            ) { AdminSettingsCustomRequestsMenu(plugin) }
        }

        if (canMessaging) {
            inv.link(23, Material.WRITABLE_BOOK,
                g("menus.admin_settings.chat_prompts"),
                g("menus.admin_settings.max_lengths_for_bio_and_request_fields")
            ) { AdminSettingsChatPromptsMenu(plugin) }

            inv.link(25, Material.BELL,
                g("menus.admin_settings.election_broadcasts"),
                g("menus.admin_settings.toggle_election_announcements")
            ) { AdminBroadcastSettingsMenu(plugin) }
        }

        if (canMayorGroup) {
            inv.link(28, Material.NAME_TAG,
                g("menus.admin_settings.display_reward"),
                g("menus.admin_settings.manage_rank_and_tag_rewards")
            ) { AdminSettingsMayorGroupMenu(plugin) }
        }

        if (canCatalog) {
            inv.link(30, Material.CHEST,
                g("menus.admin_settings.perk_catalog"),
                g("menus.admin_settings.enable_disable_sections_and_perks")
            ) { AdminPerkCatalogMenu(plugin) }
        }

        if (canDisplay) {
            inv.link(32, Material.ARMOR_STAND,
                g("menus.admin_settings.display_holograms"),
                g("menus.admin_settings.npc_leaderboard_hologram_controls")
            ) { AdminDisplayMenu(plugin) }
        }

        inv.link(36, Material.ARROW, g("menus.admin_settings.back")) { AdminMenu(plugin) }
    }
}

