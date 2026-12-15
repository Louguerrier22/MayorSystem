package mayorSystem.messaging

import mayorSystem.platform.paper.command.CommandContext
import mayorSystem.messaging.ui.AdminBroadcastSettingsMenu
import mayorSystem.messaging.ui.AdminMessagingMenu
import mayorSystem.messaging.ui.AdminSettingsChatPromptsMenu
import mayorSystem.security.Perms
import org.bukkit.entity.Player
import org.incendo.cloud.permission.Permission
import org.incendo.cloud.parser.standard.IntegerParser.integerParser
import org.incendo.cloud.parser.standard.StringParser.stringParser
import org.incendo.cloud.suggestion.SuggestionProvider

class MessagingCommands(private val ctx: CommandContext) {
    private val chatPromptKeySuggestions = SuggestionProvider.suggestingStrings<org.incendo.cloud.paper.util.sender.Source>(
        listOf("bio", "title", "description")
    )
    private val broadcastEventSuggestions = SuggestionProvider.suggestingStrings<org.incendo.cloud.paper.util.sender.Source>(
        listOf("vote", "apply")
    )
    private val broadcastModeSuggestions = SuggestionProvider.suggestingStrings<org.incendo.cloud.paper.util.sender.Source>(
        listOf("disabled", "chat", "title", "both")
    )
    private val lifecycleModeSuggestions = SuggestionProvider.suggestingStrings<org.incendo.cloud.paper.util.sender.Source>(
        listOf("chat", "title", "both")
    )

    fun register() {
        val plugin = ctx.plugin
        val cm = ctx.cm
        val messagingPerm = Permission.anyOf(
            Permission.of(Perms.ADMIN_MESSAGING_EDIT),
            Permission.of(Perms.ADMIN_SETTINGS_EDIT)
        )

        ctx.registerMenuRoute(
            literals = listOf("admin", "messaging"),
            permission = messagingPerm,
            menuFactory = { AdminMessagingMenu(plugin) }
        )

        ctx.registerSettingsMenus("chat_prompts", permission = messagingPerm) { AdminSettingsChatPromptsMenu(plugin) }
        ctx.registerSettingsMenus("broadcasts", permission = messagingPerm) { AdminBroadcastSettingsMenu(plugin) }

        // Settings commands
        cm.command(
            ctx.settingsCommand("chat_prompts", permission = messagingPerm)
                .required("field", stringParser(), chatPromptKeySuggestions)
                .required("value", integerParser())
                .handler { command ->
                    val admin: Player = command.sender().source()
                    val field = command.get<String>("field").lowercase()
                    val value = command.get<Int>("value").coerceIn(1, 500)
                    val path = when (field) {
                        "bio" -> "ux.chat_prompts.max_length.bio"
                        "title" -> "ux.chat_prompts.max_length.title"
                        "description" -> "ux.chat_prompts.max_length.description"
                        else -> null
                    }
                    if (path == null) {
                        ctx.msg(admin, "admin.settings.chat_prompts_invalid")
                        return@handler
                    }
                    ctx.saveSetting(admin, path, value, "admin.settings.chat_prompts_set") {
                        mapOf("field" to field, "value" to value.toString())
                    }
                }
        )

        ctx.registerIntegerSetting(
            "chat_prompt_timeout",
            "ux.chat_prompt_timeout_seconds",
            "admin.settings.chat_prompt_timeout_set",
            minimum = 30,
            permission = messagingPerm
        )

        cm.command(
            ctx.settingsCommand("broadcasts", "enabled", permission = messagingPerm)
                .required("value", stringParser())
                .handler { command ->
                    val admin: Player = command.sender().source()
                    val value = ctx.parseBool(command.get("value")) ?: run {
                        ctx.msg(admin, "admin.settings.value_bool_invalid")
                        return@handler
                    }
                    ctx.saveSetting(admin, "election.broadcast.enabled", value, "admin.settings.reloaded") { emptyMap() }
                }
        )

        cm.command(
            ctx.settingsCommand("broadcasts", "mode", permission = messagingPerm)
                .required("value", stringParser(), lifecycleModeSuggestions)
                .handler { command ->
                    val admin: Player = command.sender().source()
                    val mode = parseMode(command.get("value"), allowDisabled = false) ?: run {
                        ctx.msg(admin, "admin.settings.broadcast_mode_invalid")
                        return@handler
                    }
                    ctx.saveSetting(admin, "election.broadcast.mode", mode, "admin.settings.reloaded") { emptyMap() }
                }
        )

        cm.command(
            ctx.settingsCommand("broadcasts", "event", permission = messagingPerm)
                .required("event", stringParser(), broadcastEventSuggestions)
                .required("mode", stringParser(), broadcastModeSuggestions)
                .handler { command ->
                    val admin: Player = command.sender().source()
                    val event = command.get<String>("event").lowercase()
                    val mode = parseMode(command.get("mode"), allowDisabled = true) ?: run {
                        ctx.msg(admin, "admin.settings.broadcast_mode_invalid")
                        return@handler
                    }
                    val path = when (event) {
                        "vote" -> "election.broadcast.vote.mode"
                        "apply" -> "election.broadcast.apply.mode"
                        else -> null
                    }
                    if (path == null) {
                        ctx.msg(admin, "admin.settings.broadcast_event_invalid")
                        return@handler
                    }
                    ctx.saveSetting(admin, path, mode, "admin.settings.reloaded") { emptyMap() }
                }
        )
    }

    private fun parseMode(raw: String, allowDisabled: Boolean): String? {
        return when (raw.trim().uppercase()) {
            "CHAT" -> "CHAT"
            "TITLE" -> "TITLE"
            "BOTH" -> "BOTH"
            "DISABLED", "NONE", "OFF" -> if (allowDisabled) "DISABLED" else null
            else -> null
        }
    }
}

