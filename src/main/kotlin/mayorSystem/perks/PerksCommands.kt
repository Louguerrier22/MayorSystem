package mayorSystem.perks

import mayorSystem.platform.paper.command.CommandContext
import mayorSystem.data.RequestStatus
import mayorSystem.perks.ui.AdminPerkCatalogMenu
import mayorSystem.perks.ui.AdminPerkRefreshMenu
import mayorSystem.perks.ui.AdminPerkRequestsMenu
import mayorSystem.perks.ui.AdminPerksMenu
import mayorSystem.perks.ui.AdminSettingsCustomRequestsMenu
import mayorSystem.security.Perms
import org.incendo.cloud.permission.Permission
import org.incendo.cloud.parser.standard.IntegerParser.integerParser
import org.incendo.cloud.parser.standard.StringParser.stringParser
import org.incendo.cloud.suggestion.SuggestionProvider

class PerksCommands(private val ctx: CommandContext) {
    private val perkSectionSuggestions = SuggestionProvider.blockingStrings<org.incendo.cloud.paper.util.sender.Source> { _, _ ->
        ctx.plugin.config.getConfigurationSection("perks.sections")
            ?.getKeys(false)
            ?.toList()
            ?: emptyList()
    }

    private val perkSuggestions = SuggestionProvider.blockingStrings<org.incendo.cloud.paper.util.sender.Source> { context, _ ->
        val section = runCatching { context.get<String>("section") }.getOrNull()
        val base = if (section.isNullOrBlank()) "perks.sections" else "perks.sections.$section.perks"
        val sec = ctx.plugin.config.getConfigurationSection(base) ?: return@blockingStrings emptyList()
        if (section.isNullOrBlank()) {
            sec.getKeys(false).flatMap { sectionId ->
                ctx.plugin.config.getConfigurationSection("perks.sections.$sectionId.perks")
                    ?.getKeys(false)
                    ?.toList()
                    ?: emptyList()
            }
        } else {
            sec.getKeys(false).toList()
        }
    }

    private val stateSuggestions = SuggestionProvider.suggestingStrings<org.incendo.cloud.paper.util.sender.Source>("toggle", "on", "off")

    private val requestIdSuggestions = SuggestionProvider.blockingStrings<org.incendo.cloud.paper.util.sender.Source> { _, _ ->
        val term = ctx.plugin.termService.computeNow().second
        ctx.plugin.store.listRequests(term, RequestStatus.PENDING).map { it.id.toString() }
    }

    private val approveDenySuggestions = SuggestionProvider.suggestingStrings<org.incendo.cloud.paper.util.sender.Source>("approve", "deny")

    private val refreshTargetSuggestions = SuggestionProvider.blockingStrings<org.incendo.cloud.paper.util.sender.Source> { _, _ ->
        listOf("--all") + ctx.onlinePlayerNames()
    }

    private val customConditionSuggestions = SuggestionProvider.suggestingStrings<org.incendo.cloud.paper.util.sender.Source>(
        mayorSystem.config.CustomRequestCondition.values().map { it.name }
    )

    fun register() {
        val plugin = ctx.plugin
        val cm = ctx.cm

        ctx.registerAdminMenu(
            "perks",
            permission = Permission.anyOf(
                Permission.of(Perms.ADMIN_PERKS_CATALOG),
                Permission.of(Perms.ADMIN_PERKS_REQUESTS),
                Permission.of(Perms.ADMIN_PERKS_REFRESH)
            )
        ) { AdminPerksMenu(plugin) }

        // Refresh menu route
        ctx.registerAdminMenu(
            "perks", "refresh",
            permission = Permission.of(Perms.ADMIN_PERKS_REFRESH)
        ) { AdminPerkRefreshMenu(plugin) }

        cm.command(
            ctx.adminPlayerCommand("perks", "refresh", permission = Permission.of(Perms.ADMIN_PERKS_REFRESH))
                .required("target", stringParser(), refreshTargetSuggestions)
                .handler { command ->
                    val admin = command.sender().source()
                    val target = command.get<String>("target")

                    val normalizedTarget = target.removePrefix("--")
                    if (normalizedTarget.equals("all", ignoreCase = true)) {
                        ctx.launchAction(admin) {
                            plugin.adminUseCases.perks.refreshPerksAll(admin)
                        }
                        return@handler
                    }

                    val p = ctx.findOnlinePlayer(target)
                    if (p == null) {
                        ctx.msg(admin, "admin.perks.refresh_player_not_found", mapOf("name" to target))
                        ctx.sendOnlinePlayers(admin)
                        return@handler
                    }

                    ctx.launchAction(admin) {
                        plugin.adminUseCases.perks.refreshPerksPlayer(admin, p)
                    }
                }
        )

        // Requests menu routes
        ctx.registerAdminMenu(
            "perks", "requests",
            permission = Permission.of(Perms.ADMIN_PERKS_REQUESTS)
        ) { AdminPerkRequestsMenu(plugin) }
        ctx.registerAdminMenu(
            "perks", "requests", "approve",
            permission = Permission.of(Perms.ADMIN_PERKS_REQUESTS)
        ) { AdminPerkRequestsMenu(plugin) }
        ctx.registerAdminMenu(
            "perks", "requests", "deny",
            permission = Permission.of(Perms.ADMIN_PERKS_REQUESTS)
        ) { AdminPerkRequestsMenu(plugin) }

        for ((action, status) in listOf("approve" to RequestStatus.APPROVED, "deny" to RequestStatus.DENIED)) {
            cm.command(
                ctx.adminPlayerCommand("perks", "requests", action, permission = Permission.of(Perms.ADMIN_PERKS_REQUESTS))
                    .required("id", integerParser(), requestIdSuggestions)
                    .handler { command ->
                        val admin = command.sender().source()
                        val id = command.get<Int>("id")
                        val term = plugin.termService.computeNow().second
                        ctx.launchAction(admin) {
                            plugin.adminUseCases.perks.setRequestStatus(admin, term, id, status)
                        }
                    }
            )
        }

        // /mayor admin customperk <id> <approve|deny>
        cm.command(
            ctx.adminPlayerCommand("customperk", permission = Permission.of(Perms.ADMIN_PERKS_REQUESTS))
                .required("id", integerParser(), requestIdSuggestions)
                .required("action", stringParser(), approveDenySuggestions)
                .handler { command ->
                    val admin = command.sender().source()
                    val id = command.get<Int>("id")
                    val action = command.get<String>("action").lowercase()
                    val term = plugin.termService.computeNow().second
                    val status = when (action) {
                        "approve" -> RequestStatus.APPROVED
                        "deny" -> RequestStatus.DENIED
                        else -> null
                    }
                    if (status == null) {
                        ctx.msg(admin, "admin.perks.request_action_invalid")
                        return@handler
                    }
                    ctx.launchAction(admin) {
                        plugin.adminUseCases.perks.setRequestStatus(admin, term, id, status)
                    }
                }
        )

        // Catalog menu routes
        ctx.registerAdminMenu(
            "perks", "catalog",
            permission = Permission.of(Perms.ADMIN_PERKS_CATALOG)
        ) { AdminPerkCatalogMenu(plugin) }
        ctx.registerAdminMenu(
            "perks", "catalog", "section",
            permission = Permission.of(Perms.ADMIN_PERKS_CATALOG)
        ) { AdminPerkCatalogMenu(plugin) }
        ctx.registerAdminMenu(
            "perks", "catalog", "perk",
            permission = Permission.of(Perms.ADMIN_PERKS_CATALOG)
        ) { AdminPerkCatalogMenu(plugin) }
        ctx.registerAdminMenu(
            "customperk",
            permission = Permission.of(Perms.ADMIN_PERKS_REQUESTS)
        ) { AdminPerkRequestsMenu(plugin) }

        cm.command(
            ctx.adminPlayerCommand("perks", "catalog", "section", permission = Permission.of(Perms.ADMIN_PERKS_CATALOG))
                .required("section", stringParser(), perkSectionSuggestions)
                .required("state", stringParser(), stateSuggestions)
                .handler { command ->
                    val admin = command.sender().source()
                    val section = command.get<String>("section")
                    val state = command.get<String>("state")

                    val base = "perks.sections.$section"
                    if (!plugin.config.contains(base)) {
                        ctx.msg(admin, "admin.perks.section_not_found", mapOf("section" to section))
                        return@handler
                    }

                    val current = plugin.config.getBoolean("$base.enabled", true)
                    val next = ctx.resolveToggle(state, current) ?: run {
                        ctx.msg(admin, "admin.perks.state_invalid")
                        return@handler
                    }

                    ctx.launchAction(admin) {
                        plugin.adminUseCases.perks.setPerkSectionEnabled(admin, section, next)
                    }
                }
        )

        cm.command(
            ctx.adminPlayerCommand("perks", "catalog", "perk", permission = Permission.of(Perms.ADMIN_PERKS_CATALOG))
                .required("section", stringParser(), perkSectionSuggestions)
                .required("perk", stringParser(), perkSuggestions)
                .required("state", stringParser(), stateSuggestions)
                .handler { command ->
                    val admin = command.sender().source()
                    val section = command.get<String>("section")
                    val perk = command.get<String>("perk")
                    val state = command.get<String>("state")

                    val base = "perks.sections.$section.perks.$perk"
                    if (!plugin.config.contains(base)) {
                        ctx.msg(admin, "admin.perks.perk_not_found", mapOf("section" to section, "perk" to perk))
                        return@handler
                    }

                    val current = plugin.config.getBoolean("$base.enabled", true)
                    val next = ctx.resolveToggle(state, current) ?: run {
                        ctx.msg(admin, "admin.perks.state_invalid")
                        return@handler
                    }

                    ctx.launchAction(admin) {
                        plugin.adminUseCases.perks.setPerkEnabled(admin, section, perk, next)
                    }
                }
        )

        // Settings menu routes
        ctx.registerSettingsMenus("custom_limit", "custom_condition") { AdminSettingsCustomRequestsMenu(plugin) }

        // Settings commands
        ctx.registerIntegerSetting(
            "custom_limit",
            "custom_requests.limit_per_term",
            "admin.settings.custom_limit_set",
            minimum = 0,
            warnOnClamp = true
        )

        cm.command(
            ctx.settingsCommand("custom_condition")
                .required("condition", stringParser(), customConditionSuggestions)
                .handler { command ->
                    val admin = command.sender().source()
                    val raw = command.get<String>("condition")
                    val cond = runCatching { mayorSystem.config.CustomRequestCondition.valueOf(raw.uppercase()) }.getOrNull()
                    if (cond == null) {
                        ctx.msg(admin, "admin.settings.custom_condition_invalid")
                        return@handler
                    }
                    ctx.saveSetting(admin, "custom_requests.request_condition", cond.name, "admin.settings.custom_condition_set")
                }
        )
    }
}

