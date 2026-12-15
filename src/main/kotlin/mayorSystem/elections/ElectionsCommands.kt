package mayorSystem.elections

import mayorSystem.platform.paper.command.CommandContext
import mayorSystem.elections.ui.AdminElectionMenu
import mayorSystem.elections.ui.AdminFakeVotesMenu
import mayorSystem.elections.ui.AdminElectionSettingsMenu
import mayorSystem.elections.ui.AdminForceElectFlow
import mayorSystem.elections.ui.AdminForceElectMenu
import mayorSystem.elections.ui.AdminForceElectSectionsMenu
import mayorSystem.elections.ui.AdminSettingsTermMenu
import mayorSystem.security.Perms
import mayorSystem.util.ProfileResolver
import org.bukkit.entity.Player
import org.incendo.cloud.permission.Permission
import org.incendo.cloud.parser.standard.StringParser.greedyStringParser
import org.incendo.cloud.parser.standard.StringParser.stringParser
import org.incendo.cloud.suggestion.SuggestionProvider
import java.time.Duration
import java.time.OffsetDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ElectionsCommands(private val ctx: CommandContext) {
    private val electionTimingSuggestions = SuggestionProvider.suggestingStrings<org.incendo.cloud.paper.util.sender.Source>(
        listOf("while_term", "after_term")
    )

    private fun startForceElectFlow(admin: Player, name: String, mode: AdminForceElectFlow.Mode) {
        val plugin = ctx.plugin
        ProfileResolver.resolve(
            plugin,
            name,
            onError = { ctx.msg(admin, "admin.candidate.profile_lookup_failed", mapOf("name" to name)) },
            callback = { uuid, resolvedName ->
                plugin.scope.launch(plugin.mainDispatcher) {
                    val electionTerm = plugin.termService.computeNow().second
                    val preselected = withContext(Dispatchers.IO) {
                        val availableIds = plugin.perks.availablePerksForCandidate(electionTerm, uuid)
                            .map { it.id }
                            .toSet()
                        if (plugin.store.isCandidate(electionTerm, uuid)) {
                            plugin.store.chosenPerks(electionTerm, uuid).filter { it in availableIds }.toSet()
                        } else {
                            emptySet()
                        }
                    }
                    AdminForceElectFlow.start(
                        admin.uniqueId,
                        electionTerm,
                        uuid,
                        resolvedName,
                        preselected,
                        mode
                    )
                    plugin.gui.open(admin, AdminForceElectSectionsMenu(plugin))
                }
            }
        )
    }

    fun register() {
        val plugin = ctx.plugin
        val cm = ctx.cm

        ctx.registerAdminMenu(
            "election",
            permission = Permission.anyOf(
                Permission.of(Perms.ADMIN_ELECTION_START),
                Permission.of(Perms.ADMIN_ELECTION_END),
                Permission.of(Perms.ADMIN_ELECTION_CLEAR),
                Permission.of(Perms.ADMIN_ELECTION_ELECT),
                Permission.of(Perms.ADMIN_ELECTION_FAKE_VOTES)
            )
        ) { AdminElectionMenu(plugin) }

        // Election start/end/clear
        cm.command(
            ctx.adminCommand("election", "start", permission = Permission.of(Perms.ADMIN_ELECTION_START))
                .handler { command ->
                    val sender = command.sender().source()
                    ctx.launchAction(sender) {
                        plugin.adminUseCases.elections.forceStartElectionNow(sender as? Player)
                    }
                }
        )

        cm.command(
            ctx.adminCommand("election", "end", permission = Permission.of(Perms.ADMIN_ELECTION_END))
                .handler { command ->
                    val sender = command.sender().source()
                    ctx.launchAction(sender) {
                        plugin.adminUseCases.elections.forceEndElectionNow(sender as? Player)
                    }
                }
        )

        cm.command(
            ctx.adminCommand("election", "clear", permission = Permission.of(Perms.ADMIN_ELECTION_CLEAR))
                .handler { command ->
                    val sender = command.sender().source()
                    val term = plugin.termService.computeNow().second
                    ctx.launchAction(sender) {
                        plugin.adminUseCases.elections.clearAllOverridesForTerm(sender as? Player, term)
                    }
                }
        )

        // Elect menu routes
        ctx.registerAdminMenu(
            "election", "elect",
            permission = Permission.of(Perms.ADMIN_ELECTION_ELECT)
        ) { AdminForceElectMenu(plugin) }
        ctx.registerAdminMenu(
            "election", "elect", "set",
            permission = Permission.of(Perms.ADMIN_ELECTION_ELECT)
        ) { AdminForceElectMenu(plugin) }
        ctx.registerAdminMenu(
            "election", "elect", "now",
            permission = Permission.of(Perms.ADMIN_ELECTION_ELECT)
        ) { AdminForceElectMenu(plugin) }
        ctx.registerAdminMenu(
            "election", "fakevotes",
            permission = Permission.of(Perms.ADMIN_ELECTION_FAKE_VOTES)
        ) { AdminFakeVotesMenu(plugin, plugin.termService.computeNow().second) }

        cm.command(
            ctx.adminPlayerCommand("election", "elect", "set", permission = Permission.of(Perms.ADMIN_ELECTION_ELECT))
                .required("player", stringParser(), ctx.onlinePlayerSuggestions)
                .handler { command ->
                    val admin = command.sender().source()
                    val name = command.get<String>("player")
                    startForceElectFlow(admin, name, AdminForceElectFlow.Mode.SET_FORCED)
                }
        )

        cm.command(
            ctx.adminPlayerCommand("election", "elect", "clear", permission = Permission.of(Perms.ADMIN_ELECTION_ELECT))
                .handler { command ->
                    val admin = command.sender().source()
                    val electionTerm = plugin.termService.computeNow().second
                    ctx.launchAction(admin) {
                        plugin.adminUseCases.elections.clearForcedMayor(admin, electionTerm)
                    }
                }
        )

        cm.command(
            ctx.adminPlayerCommand("election", "elect", "now", permission = Permission.of(Perms.ADMIN_ELECTION_ELECT))
                .required("player", stringParser(), ctx.onlinePlayerSuggestions)
                .handler { command ->
                    val admin = command.sender().source()
                    val name = command.get<String>("player")
                    startForceElectFlow(admin, name, AdminForceElectFlow.Mode.ELECT_NOW)
                }
        )

        // Settings menu routes
        ctx.registerSettingsMenus(
            "term_length", "vote_window", "first_term_start", "perks_per_term", "election_timing"
        ) { AdminSettingsTermMenu(plugin) }
        ctx.registerSettingsMenus(
            "allow_vote_change", "stepdown_reapply", "election"
        ) { AdminElectionSettingsMenu(plugin) }

        // Settings commands
        registerDurationSetting("term_length", "term.length", "admin.settings.term_length_set", "P14D")
        registerDurationSetting("vote_window", "term.vote_window", "admin.settings.vote_window_set", "P3D")

        cm.command(
            ctx.settingsCommand("first_term_start")
                .required("value", greedyStringParser())
                .handler { command ->
                    val admin = command.sender().source()
                    val raw = command.get<String>("value").trim().removeSurrounding("\"")
                    val dt = runCatching { OffsetDateTime.parse(raw) }.getOrNull()
                    if (dt == null) {
                        ctx.msg(admin, "admin.settings.datetime_invalid")
                        return@handler
                    }
                    ctx.saveSetting(admin, "term.first_term_start", dt.toString(), "admin.settings.first_term_start_set")
                }
        )

        ctx.registerIntegerSetting(
            "perks_per_term",
            "term.perks_per_term",
            "admin.settings.perks_per_term_set",
            minimum = 0,
            warnOnClamp = true
        )

        cm.command(
            ctx.settingsCommand("election_timing")
                .required("value", stringParser(), electionTimingSuggestions)
                .handler { command ->
                    val admin = command.sender().source()
                    val raw = command.get<String>("value").trim().lowercase()
                    val after = when (raw) {
                        "after_term", "after_term_end", "after_term_ends", "after" -> true
                        "while_term", "during_term", "while", "before_term" -> false
                        else -> null
                    }
                    if (after == null) {
                        ctx.msg(admin, "admin.settings.election_timing_invalid")
                        return@handler
                    }
                    val value = if (after) "AFTER_TERM" else "WHILE_TERM"
                    ctx.saveSetting(admin, "term.election_after_term_end", after, "admin.settings.election_timing_set") {
                        mapOf("value" to value)
                    }
                }
        )

        ctx.registerBooleanSetting(
            "allow_vote_change",
            "election.allow_vote_change",
            "admin.settings.allow_vote_change_set"
        )

        ctx.registerBooleanSetting(
            "stepdown_reapply",
            "election.stepdown.allow_reapply",
            "admin.settings.stepdown_reapply_set"
        )
    }

    private fun registerDurationSetting(name: String, path: String, successKey: String, example: String) {
        ctx.cm.command(
            ctx.settingsCommand(name)
                .required("value", stringParser())
                .handler { command ->
                    val admin = command.sender().source()
                    val raw = command.get<String>("value").trim().removeSurrounding("\"")
                    val duration = runCatching { Duration.parse(raw) }.getOrNull()
                    if (duration == null) {
                        ctx.msg(admin, "admin.settings.duration_invalid", mapOf("example" to example))
                        return@handler
                    }
                    ctx.saveSetting(admin, path, duration.toString(), successKey)
                }
        )
    }
}

