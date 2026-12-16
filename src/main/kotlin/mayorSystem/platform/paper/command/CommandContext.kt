package mayorSystem.platform.paper.command

import kotlinx.coroutines.launch
import mayorSystem.MayorPlugin
import mayorSystem.config.SystemGateOption
import mayorSystem.security.Perms
import mayorSystem.service.ActionResult
import mayorSystem.ui.Menu
import org.bukkit.Bukkit
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerQuitEvent
import org.incendo.cloud.Command
import org.incendo.cloud.paper.PaperCommandManager
import org.incendo.cloud.paper.util.sender.PlayerSource
import org.incendo.cloud.paper.util.sender.Source
import org.incendo.cloud.parser.standard.IntegerParser.integerParser
import org.incendo.cloud.parser.standard.StringParser.stringParser
import org.incendo.cloud.permission.Permission
import org.incendo.cloud.suggestion.SuggestionProvider
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class CommandContext(
    val plugin: MayorPlugin,
    val cm: PaperCommandManager<Source>
) {
    init {
        plugin.server.pluginManager.registerEvents(object : Listener {
            @EventHandler
            fun onQuit(e: PlayerQuitEvent) {
                plugin.actionCooldowns.clear(e.player.uniqueId)
            }
        }, plugin)
    }

    fun requireReady(sender: CommandSender): Boolean {
        if (plugin.isReady()) return true
        msg(sender, "public.loading")
        return false
    }

    fun msg(sender: CommandSender, key: String, placeholders: Map<String, String> = emptyMap()) {
        plugin.messages.msg(sender, key, placeholders)
    }

    fun dispatch(sender: CommandSender, result: ActionResult) {
        result.send(plugin, sender)
    }

    internal fun launchAction(sender: CommandSender, action: suspend () -> ActionResult) {
        plugin.scope.launch(plugin.mainDispatcher) {
            dispatch(sender, action())
        }
    }

    fun withPlayer(sender: CommandSender, block: (Player) -> Unit) {
        val player = sender as? Player
        if (player == null) {
            msg(sender, "errors.player_only")
            return
        }
        if (!requireReady(player)) return
        block(player)
    }

    fun registerMenuRoute(
        literals: List<String>,
        permission: Permission,
        menuFactory: (Player) -> Menu,
        requirePublicAccess: Boolean = false,
        cooldownKey: String? = null,
        cooldown: Duration? = null
    ) {
        cm.command(
            rootCommandBuilder().appendLiterals(literals)
                .permission(permission)
                .handler { command ->
                    withPlayer(command.sender().source()) { player ->
                        if (requirePublicAccess && !checkPublicAccess(player)) return@withPlayer
                        if (cooldownKey != null && cooldown != null && checkCooldown(player, cooldownKey, cooldown)) {
                            return@withPlayer
                        }
                        plugin.gui.open(player, menuFactory(player))
                    }
                }
        )
    }

    internal fun registerAdminMenu(
        vararg literals: String,
        permission: Permission,
        menuFactory: (Player) -> Menu
    ) {
        registerMenuRoute(listOf("admin") + literals, permission, menuFactory)
    }

    internal fun registerSettingsMenus(
        vararg names: String,
        permission: Permission = Permission.of(Perms.ADMIN_SETTINGS_EDIT),
        menuFactory: (Player) -> Menu
    ) {
        for (name in names) {
            registerAdminMenu("settings", name, permission = permission, menuFactory = menuFactory)
        }
    }

    internal fun adminCommand(
        vararg literals: String,
        permission: Permission
    ): Command.Builder<Source> =
        rootCommandBuilder().literal("admin").appendLiterals(literals.asList()).permission(permission)

    internal fun adminPlayerCommand(
        vararg literals: String,
        permission: Permission
    ): Command.Builder<PlayerSource> =
        adminCommand(*literals, permission = permission).senderType(PlayerSource::class.java)

    internal fun settingsCommand(
        vararg literals: String,
        permission: Permission = Permission.of(Perms.ADMIN_SETTINGS_EDIT)
    ): Command.Builder<PlayerSource> =
        adminPlayerCommand("settings", *literals, permission = permission)

    private fun Command.Builder<Source>.appendLiterals(literals: List<String>): Command.Builder<Source> =
        literals.fold(this) { builder, literal -> builder.literal(literal) }

    internal fun registerBooleanSetting(
        name: String,
        path: String,
        successKey: String,
        permission: Permission = Permission.of(Perms.ADMIN_SETTINGS_EDIT)
    ) {
        cm.command(
            settingsCommand(name, permission = permission)
                .required("value", stringParser())
                .handler { command ->
                    val admin = command.sender().source()
                    val value = parseBool(command.get("value")) ?: run {
                        msg(admin, "admin.settings.value_bool_invalid")
                        return@handler
                    }
                    saveSetting(admin, path, value, successKey)
                }
        )
    }

    internal fun registerIntegerSetting(
        name: String,
        path: String,
        successKey: String,
        minimum: Int,
        warnOnClamp: Boolean = false,
        permission: Permission = Permission.of(Perms.ADMIN_SETTINGS_EDIT)
    ) {
        cm.command(
            settingsCommand(name, permission = permission)
                .required("value", integerParser())
                .handler { command ->
                    val admin = command.sender().source()
                    val input = command.get<Int>("value")
                    val value = input.coerceAtLeast(minimum)
                    if (warnOnClamp && input != value) {
                        msg(admin, "admin.settings.value_min_adjusted", mapOf("value" to input.toString(), "adjusted" to value.toString()))
                    }
                    saveSetting(admin, path, value, successKey)
                }
        )
    }

    internal fun saveSetting(
        admin: Player,
        path: String,
        value: Any,
        successKey: String,
        placeholders: () -> Map<String, String> = { mapOf("value" to value.toString()) }
    ) {
        launchAction(admin) {
            plugin.adminUseCases.settings.updateSettingsConfig(admin, path, value, successKey, placeholders())
        }
    }

    fun checkPublicAccess(player: Player): Boolean {
        if (!requireReady(player)) return false
        if (plugin.settings.isDisabled(SystemGateOption.ACTIONS) && !Perms.isAdmin(player)) {
            msg(player, "public.disabled")
            return false
        }
        if (!plugin.settings.publicEnabled && !Perms.isAdmin(player)) {
            msg(player, "public.closed")
            return false
        }
        return true
    }

    fun blockIfActionsPaused(player: Player): Boolean {
        if (!requireReady(player)) return true
        if (plugin.settings.isDisabled(SystemGateOption.ACTIONS)) {
            msg(player, "public.disabled")
            return true
        }
        if (plugin.settings.isPaused(SystemGateOption.ACTIONS)) {
            msg(player, "public.paused")
            return true
        }
        return false
    }

    fun parseBool(input: String): Boolean? {
        return when (input.lowercase()) {
            "true", "on", "yes", "1" -> true
            "false", "off", "no", "0" -> false
            else -> null
        }
    }

    fun resolveToggle(input: String, current: Boolean): Boolean? {
        return when (input.lowercase()) {
            "toggle", "t" -> !current
            "on", "enable", "enabled", "true", "yes" -> true
            "off", "disable", "disabled", "false", "no" -> false
            else -> null
        }
    }

    fun findOnlinePlayer(name: String): Player? {
        return Bukkit.getPlayerExact(name)
            ?: Bukkit.getOnlinePlayers().firstOrNull { it.name.equals(name, ignoreCase = true) }
    }

    internal fun onlinePlayerNames(): List<String> =
        Bukkit.getOnlinePlayers().map { it.name }.sortedBy { it.lowercase() }

    internal val onlinePlayerSuggestions = SuggestionProvider.blockingStrings<Source> { _, _ -> onlinePlayerNames() }

    fun sendOnlinePlayers(to: Player) {
        val names = onlinePlayerNames()
        if (names.isEmpty()) {
            msg(to, "admin.online_players.none")
            return
        }

        val shown = names.take(25)
        val suffix = if (names.size > shown.size) " ... (+${names.size - shown.size})" else ""
        msg(to, "admin.online_players.list", mapOf("names" to shown.joinToString(", "), "suffix" to suffix))
    }

    fun optionListString(): String =
        SystemGateOption.values().joinToString(", ") { it.name }

    fun currentGateOptions(path: String): MutableSet<SystemGateOption> {
        val hasKey = plugin.config.contains(path)
        val raw = plugin.config.getStringList(path)
        if (raw.isEmpty()) {
            return if (hasKey) mutableSetOf() else SystemGateOption.all().toMutableSet()
        }
        val out = mutableSetOf<SystemGateOption>()
        for (entry in raw) {
            val opt = SystemGateOption.parse(entry) ?: continue
            out += opt
        }
        return out
    }

    fun checkCooldown(player: Player, key: String, duration: Duration): Boolean =
        plugin.actionCooldowns.checkCooldown(player, key, duration)

    fun rootCommandBuilder(): Command.Builder<Source> {
        val alias = dynamicRootAlias()
        return if (alias == null) {
            cm.commandBuilder("mayor")
        } else {
            cm.commandBuilder("mayor", alias)
        }
    }

    private fun dynamicRootAlias(): String? {
        if (!plugin.settings.titleCommandAliasEnabled) return null
        val alias = plugin.settings.titleCommand.lowercase().trim()
        if (alias.isBlank() || alias == "mayor") return null
        if (CommandAliasSafety.blockedReason(plugin, alias) != null) {
            return null
        }
        return alias
    }
}

internal class ActionCooldowns(private val plugin: MayorPlugin) {
    private val cooldowns = ConcurrentHashMap<String, ConcurrentHashMap<UUID, Long>>()

    fun clear(id: UUID) = cooldowns.values.forEach { it.remove(id) }

    fun endorsement(player: Player) = checkCooldown(player, "endorsements", Duration.ofSeconds(2))

    fun checkCooldown(player: Player, key: String, duration: Duration): Boolean {
        val now = System.currentTimeMillis()
        val durationMs = duration.toMillis()
        val bucket = cooldowns.computeIfAbsent(key) { ConcurrentHashMap() }
        var remainingMs = 0L

        bucket.compute(player.uniqueId) { _, last ->
            if (last != null) {
                val remaining = durationMs - (now - last)
                if (remaining > 0) {
                    remainingMs = remaining
                    return@compute last
                }
            }
            now
        }

        if (remainingMs > 0) {
            val seconds = (remainingMs / 1000.0).coerceAtLeast(0.1)
            plugin.messages.msg(player, "cooldown.wait", mapOf("seconds" to String.format(java.util.Locale.US, "%.1f", seconds)))
            return true
        }
        return false
    }
}
