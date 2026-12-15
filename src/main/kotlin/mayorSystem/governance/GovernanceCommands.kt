package mayorSystem.governance

import mayorSystem.platform.paper.command.CommandContext
import mayorSystem.config.MayorStepdownPolicy
import mayorSystem.config.TiePolicy
import mayorSystem.governance.ui.GovernanceSettingsMenu
import mayorSystem.security.Perms
import org.bukkit.entity.Player
import org.incendo.cloud.permission.Permission
import org.incendo.cloud.parser.standard.StringParser.stringParser
import org.incendo.cloud.suggestion.SuggestionProvider

class GovernanceCommands(private val ctx: CommandContext) {
    private val tiePolicySuggestions = SuggestionProvider.suggestingStrings<org.incendo.cloud.paper.util.sender.Source>(
        TiePolicy.values().map { it.name }
    )
    private val mayorStepdownSuggestions = SuggestionProvider.suggestingStrings<org.incendo.cloud.paper.util.sender.Source>(
        MayorStepdownPolicy.values().map { it.name }
    )

    fun register() {
        val plugin = ctx.plugin
        val cm = ctx.cm
        val governancePerm = Permission.anyOf(
            Permission.of(Perms.ADMIN_GOVERNANCE_EDIT),
            Permission.of(Perms.ADMIN_SETTINGS_EDIT)
        )

        ctx.registerMenuRoute(
            literals = listOf("admin", "governance"),
            permission = governancePerm,
            menuFactory = { GovernanceSettingsMenu(plugin) }
        )

        // Legacy settings menu route
        ctx.registerMenuRoute(
            literals = listOf("admin", "settings", "term_extras"),
            permission = governancePerm,
            menuFactory = { GovernanceSettingsMenu(plugin) }
        )

        // Bonus term settings
        ctx.registerBooleanSetting(
            "bonus_enabled",
            "term.bonus_term.enabled",
            "admin.settings.bonus_enabled_set",
            permission = governancePerm
        )

        ctx.registerIntegerSetting(
            "bonus_every",
            "term.bonus_term.every_x_terms",
            "admin.settings.bonus_every_set",
            minimum = 1,
            permission = governancePerm
        )

        ctx.registerIntegerSetting(
            "bonus_perks",
            "term.bonus_term.perks_per_bonus_term",
            "admin.settings.bonus_perks_set",
            minimum = 1,
            permission = governancePerm
        )

        // Tie policy
        cm.command(
            ctx.settingsCommand("tie_policy", permission = governancePerm)
                .required("policy", stringParser(), tiePolicySuggestions)
                .handler { command ->
                    val admin: Player = command.sender().source()
                    val raw = command.get<String>("policy")
                    val policy = runCatching { TiePolicy.valueOf(raw.uppercase()) }.getOrNull()
                    if (policy == null) {
                        ctx.msg(admin, "admin.settings.tie_policy_invalid")
                        return@handler
                    }
                    ctx.saveSetting(admin, "election.tie_policy", policy.name, "admin.settings.tie_policy_set")
                }
        )

        // Mayor stepdown policy
        cm.command(
            ctx.settingsCommand("mayor_stepdown", permission = governancePerm)
                .required("policy", stringParser(), mayorStepdownSuggestions)
                .handler { command ->
                    val admin: Player = command.sender().source()
                    val raw = command.get<String>("policy")
                    val policy = runCatching { MayorStepdownPolicy.valueOf(raw.uppercase()) }.getOrNull()
                    if (policy == null) {
                        ctx.msg(admin, "admin.settings.mayor_stepdown_invalid")
                        return@handler
                    }
                    ctx.saveSetting(admin, "election.mayor_stepdown", policy.name, "admin.settings.mayor_stepdown_set")
                }
        )
    }
}

