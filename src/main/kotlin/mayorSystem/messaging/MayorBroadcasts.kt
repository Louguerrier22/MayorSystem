package mayorSystem.messaging

import mayorSystem.platform.paper.command.CommandAliasSafety
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.OfflinePlayer
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import java.lang.reflect.Method

/**
 * Centralized chat-broadcast formatting used by MayorSystem.
 *
 * Goals:
 * - Never leak raw MiniMessage tags like <gold> into chat.
 * - If PlaceholderAPI is installed, apply placeholders per-player.
 * - Make broadcasts visually distinct (header/footer + padding).
 */
object MayorBroadcasts {

    private val mini = DisplayTextParser.miniMessage()
    @Volatile
    private var titleName: String = "Mayor"
    @Volatile
    private var commandRoot: String = "mayor"

    // Very loose tag detector: if it looks like MiniMessage tags, parse as MiniMessage.
    private val miniTagRegex = Regex("</?[a-zA-Z0-9_:#-]+[^>]*>")

    // Optional dependency: PlaceholderAPI
    private val papiSetPlaceholders: Method? = runCatching {
        val cls = Class.forName("me.clip.placeholderapi.PlaceholderAPI")
        // Prefer the most common signature:
        //   setPlaceholders(Player, String)
        runCatching {
            cls.getMethod("setPlaceholders", Player::class.java, String::class.java)
        }.getOrElse {
            // Alternate signature.
            cls.getMethod("setPlaceholders", OfflinePlayer::class.java, String::class.java)
        }
    }.getOrNull()

    fun hasPapi(): Boolean = papiSetPlaceholders != null

    fun setTitleName(name: String) {
        val cleaned = name.trim()
        titleName = if (cleaned.isEmpty()) "Mayor" else cleaned
    }

    fun setCommandRoot(plugin: Plugin, root: String, aliasEnabled: Boolean = true) {
        if (!aliasEnabled) {
            commandRoot = "mayor"
            return
        }
        val cleaned = root.trim().lowercase().replace(Regex("[^a-z]"), "")
        commandRoot = if (cleaned.isEmpty() || CommandAliasSafety.blockedReason(plugin, cleaned) != null) {
            "mayor"
        } else {
            cleaned
        }
    }

    private fun footerText(): String {
        return mayorBroadcastFooter(commandRoot)
    }

    private fun applyPapi(p: Player, raw: String): String {
        val m = papiSetPlaceholders ?: return raw
        return MiniMessageSafety.applyPlaceholderApiSafely(raw) { input ->
            runCatching { m.invoke(null, p, input) as? String }.getOrNull() ?: input
        }
    }

    /**
     * Deserialize a MiniMessage-formatted string. If no MiniMessage tags are present,
     * return a plain-text component to avoid accidental tag parsing.
     */
    fun deserialize(raw: String): Component {
        val trimmed = raw.trimEnd()
        return if (miniTagRegex.containsMatchIn(trimmed)) {
            runCatching { mini.deserialize(trimmed) }.getOrElse { Component.text(trimmed) }
        } else {
            Component.text(trimmed)
        }
    }

    /**
     * Broadcast a "Mayor"-styled chat message to all online players.
     *
     * Layout:
     *   Mayor Broadcast (bold + gold)
     *
     *   <message lines>
     *
     *   Use /mayor for more info! (bold + gold)
     */
    fun broadcastChat(messageLines: List<String>) =
        broadcastChat(messageLines) { _, raw -> raw }

    /**
     * Same as [broadcastChat] but lets the caller generate per-player strings
     * (useful for built-in placeholders like %term% / %mayor_name%).
     */
    fun broadcastChat(messageLines: List<String>, perPlayerTransform: (Player, String) -> String) {
        val header = Component.text("$titleName Broadcast", NamedTextColor.GOLD).decorate(TextDecoration.BOLD)
        val footer = Component.text(footerText(), NamedTextColor.GOLD).decorate(TextDecoration.BOLD)

        Bukkit.getOnlinePlayers().forEach { p ->
            p.sendMessage(header)
            p.sendMessage(Component.text(" "))

            for (raw in messageLines) {
                if (raw.isBlank()) continue
                val built = perPlayerTransform(p, raw)
                val withPapi = if (hasPapi()) applyPapi(p, built) else built
                p.sendMessage(deserialize(withPapi))
            }

            p.sendMessage(Component.text(" "))
            p.sendMessage(footer)
        }
    }
}

internal fun mayorBroadcastFooter(commandRoot: String): String =
    "Use /$commandRoot for more info!"
