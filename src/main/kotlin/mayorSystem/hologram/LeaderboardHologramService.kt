package mayorSystem.hologram

import mayorSystem.MayorPlugin
import mayorSystem.data.CandidateEntry
import mayorSystem.elections.TermTimes
import mayorSystem.messaging.MiniMessageSafety
import mayorSystem.showcase.ShowcaseMode
import mayorSystem.util.LeaderboardLimits
import mayorSystem.util.loggedTask
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.server.PluginDisableEvent
import org.bukkit.event.server.PluginEnableEvent
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import kotlin.math.abs
import kotlin.math.roundToLong

class LeaderboardHologramService(private val plugin: MayorPlugin) : Listener {

    private var provider: LeaderboardHologramProvider = DisabledLeaderboardHologramProvider()
    private var active: Boolean = false
    private var updateTaskId: Int = -1
    private var lastRenderedKey: String? = null

    fun onEnable() {
        plugin.server.pluginManager.registerEvents(this, plugin)
        reloadProvider()
        if (shouldBeActive()) {
            setActive(true)
        }
    }

    fun onDisable() {
        setActive(false)
    }

    fun onReload() {
        reloadProvider()
        if (shouldBeActive()) {
            setActive(true)
        } else {
            setActive(false)
        }
    }

    fun isAvailable(): Boolean = provider.id != "disabled" && provider.isAvailable(plugin)

    fun backendId(): String = provider.id

    fun setActive(enabled: Boolean) {
        if (!provider.isAvailable(plugin)) {
            active = false
            stopUpdater()
            return
        }

        if (enabled) {
            active = true
            refreshNow()
            startUpdater()
        } else {
            active = false
            stopUpdater()
            lastRenderedKey = null
            removeHologram()
        }
    }

    fun spawnHere(actor: Player) {
        if (!provider.isAvailable(plugin)) {
            plugin.messages.msg(actor, "admin.hologram.not_available")
            return
        }

        val mode = plugin.showcase.mode()
        if (mode == ShowcaseMode.SWITCHING) {
            plugin.messages.msg(actor, "admin.hologram.switching_hint")
        }

        val baseLoc = actor.location
        val loc = toHologramAnchor(baseLoc)
        if (mode == ShowcaseMode.SWITCHING) {
            persistNpcLocation(baseLoc)
        }
        persistLocation(loc)
        plugin.config.set("hologram.leaderboard.enabled", true)
        plugin.saveConfig()

        if (plugin.hasShowcase()) {
            plugin.showcase.sync()
        } else {
            setActive(true)
        }
        plugin.messages.msg(actor, "admin.hologram.spawned")
    }

    fun remove(actor: Player) {
        setActive(false)
        plugin.config.set("hologram.leaderboard.enabled", false)
        plugin.saveConfig()
        if (plugin.hasShowcase()) {
            plugin.showcase.sync()
        }
        plugin.messages.msg(actor, "admin.hologram.removed")
    }

    fun forceUpdate(actor: Player) {
        plugin.reloadDisplaySettingsFromDisk()
        lastRenderedKey = null
        refreshNow()
        plugin.messages.msg(actor, "admin.hologram.updated")
    }

    fun refreshIfActive() {
        if (!active) return
        if (Bukkit.isPrimaryThread()) {
            refreshNow()
            return
        }
        plugin.server.scheduler.runTask(plugin, plugin.loggedTask("leaderboard hologram refresh") { refreshNow() })
    }

    private fun shouldBeActive(): Boolean {
        if (!plugin.config.getBoolean("hologram.leaderboard.enabled", false)) return false
        return true
    }

    private fun refreshNow() {
        if (!active) return
        if (!provider.isAvailable(plugin)) return
        if (!plugin.isReady()) return

        val name = hologramName()
        val loc = resolveLocation() ?: return
        val lines = buildLines()

        val existing = provider.get(name)
        val renderKey = renderKey(name, loc, lines)
        if (existing != null && renderKey == lastRenderedKey) return

        if (existing == null) {
            if (provider.create(name, loc, false, lines) != null) {
                lastRenderedKey = renderKey
            }
            return
        }

        provider.move(existing, name, loc)
        provider.setLines(existing, lines)
        lastRenderedKey = renderKey
    }

    private fun removeHologram(targetProvider: LeaderboardHologramProvider = provider) {
        val name = hologramName()
        targetProvider.remove(name)
        if (targetProvider.id == provider.id) {
            lastRenderedKey = null
        }
    }

    private fun renderKey(name: String, loc: Location, lines: List<String>): String =
        listOf(
            provider.id,
            name,
            loc.world?.name.orEmpty(),
            loc.x.scaled(),
            loc.y.scaled(),
            loc.z.scaled(),
            loc.yaw.toDouble().scaled(),
            loc.pitch.toDouble().scaled(),
            stableLinesHash(lines)
        ).joinToString(KEY_SEPARATOR)

    private fun stableLinesHash(lines: List<String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(lines.joinToString("\u0000").toByteArray(Charsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    private fun hologramName(): String {
        val raw = plugin.config.getString("hologram.leaderboard.name")?.trim()
        return if (raw.isNullOrBlank()) "mayorsystem_leaderboard" else raw
    }

    private fun resolveLocation(): Location? {
        val mode = plugin.showcase.mode()
        return if (mode == ShowcaseMode.SWITCHING) {
            val base = readNpcLocation() ?: readHologramLocation() ?: return null
            toHologramAnchor(base)
        } else {
            readHologramLocation()
        }
    }

    private fun buildLines(): List<String> {
        val openTemplate = if (plugin.messages.hasCustomValue("hologram.leaderboard.lines")) {
            plugin.messages.getList("hologram.leaderboard.lines")?.takeIf { it.isNotEmpty() }
        } else {
            null
        } ?: plugin.config.getStringList("hologram.leaderboard.lines").ifEmpty { defaultLines() }

        val closedTemplate = if (plugin.messages.hasCustomValue("hologram.leaderboard.closed_lines")) {
            plugin.messages.getList("hologram.leaderboard.closed_lines")?.takeIf { it.isNotEmpty() }
        } else {
            null
        } ?: plugin.config.getStringList("hologram.leaderboard.closed_lines").ifEmpty { defaultClosedLines() }

        val now = Instant.now()
        val (_, electionTerm) = plugin.termService.computeCached(now)
        val term = if (electionTerm < 0) -1 else electionTerm
        val isOpen = term >= 0 && plugin.termService.isElectionOpen(now, term)
        val times = if (term >= 0) plugin.termService.timesFor(term) else null
        val maxEntries = plugin.config.getInt("hologram.leaderboard.max_entries", 3)
            .coerceIn(1, LeaderboardLimits.MAX_ENTRIES)
        val entries = if (isOpen && term >= 0) {
            plugin.store.topCandidates(term, maxEntries, includeRemoved = false)
        } else {
            emptyList()
        }
        val template = if (isOpen) openTemplate else closedTemplate

        return provider.formatLines(
            template.map { line -> applyMayorPlaceholders(line, term, entries, maxEntries, times) }
        )
    }

    private fun applyMayorPlaceholders(
        raw: String,
        term: Int,
        entries: List<Pair<CandidateEntry, Int>>,
        maxEntries: Int,
        times: TermTimes?
    ): String {
        var out = raw
        val termHuman = if (term >= 0) (term + 1).toString() else ""
        out = out.replace("%title_name%", plugin.settings.titleName)
        out = out.replace("%title_name_lower%", plugin.settings.titleNameLower())
        out = out.replace("%mayorsystem_leaderboard_term%", termHuman)
        out = out.replace("%mayorsystem_election_open%", formatInstant(times?.electionOpen))
        out = out.replace("%mayorsystem_election_close%", formatInstant(times?.electionClose))
        out = out.replace("%mayorsystem_term_start%", formatInstant(times?.termStart))
        out = out.replace("%mayorsystem_term_end%", formatInstant(times?.termEnd))

        val names = mutableMapOf<String, String>()
        for (i in 1..maxEntries) {
            val entry = entries.getOrNull(i - 1)
            val name = entry?.first?.lastKnownName ?: ""
            val displayName = entry?.first?.let { candidate ->
                plugin.playerDisplayNames.resolve(candidate.uuid, candidate.lastKnownName).mini
            } ?: ""
            val votes = entry?.second?.toString() ?: ""
            val uuid = entry?.first?.uuid?.toString() ?: ""
            names["%mayorsystem_leaderboard_${i}_name%"] = MiniMessageSafety.escapeUntrustedMiniMessage(name)
            names["%mayorsystem_leaderboard_${i}_display_name%"] = displayName
            out = out.replace("%mayorsystem_leaderboard_${i}_votes%", votes)
            out = out.replace("%mayorsystem_leaderboard_${i}_uuid%", uuid)
        }

        return MiniMessageSafety.replaceTextPlaceholders(out, names::get)
    }

    private fun resolveSwitchingYOffset(): Double {
        val key = "hologram.leaderboard.switching_y_offset"
        if (!plugin.config.contains(key)) return DEFAULT_SWITCHING_Y_OFFSET

        val configured = plugin.config.getDouble(key)
        return if (LEGACY_SWITCHING_Y_OFFSETS.any { abs(configured - it) < 0.0001 }) {
            DEFAULT_SWITCHING_Y_OFFSET
        } else {
            configured
        }
    }

    private fun toHologramAnchor(base: Location): Location =
        base.clone().add(0.0, resolveSwitchingYOffset(), 0.0)

    private fun defaultLines(): List<String> = listOf(
        "<gold><bold>%title_name% Election Leaderboard</bold></gold>",
        "<gray>Term #%mayorsystem_leaderboard_term%</gray>",
        "<gray>Voting closes:</gray> <white>%mayorsystem_election_close%</white>",
        "",
        "<yellow>#1</yellow> %mayorsystem_leaderboard_1_display_name% <dark_gray>-</dark_gray> <gold>%mayorsystem_leaderboard_1_votes%</gold>",
        "<yellow>#2</yellow> %mayorsystem_leaderboard_2_display_name% <dark_gray>-</dark_gray> <gold>%mayorsystem_leaderboard_2_votes%</gold>",
        "<yellow>#3</yellow> %mayorsystem_leaderboard_3_display_name% <dark_gray>-</dark_gray> <gold>%mayorsystem_leaderboard_3_votes%</gold>"
    )

    private fun defaultClosedLines(): List<String> = listOf(
        "<gold><bold>%title_name% Elections</bold></gold>",
        "<red>Voting is closed</red>",
        "",
        "<gray>Next term:</gray> <white>#%mayorsystem_leaderboard_term%</white>",
        "<gray>Next election opens:</gray> <white>%mayorsystem_election_open%</white>",
        "<gray>Come back during the vote window.</gray>"
    )

    private fun formatInstant(instant: Instant?): String {
        if (instant == null) return ""
        val zdt = instant.atZone(ZoneId.systemDefault())
        return DATE_FMT.format(zdt)
    }

    private fun startUpdater() {
        if (updateTaskId != -1) return
        val interval = plugin.config.getLong("hologram.leaderboard.update_interval_ticks", 100L).coerceAtLeast(0L)
        if (interval <= 0L) return
        updateTaskId = Bukkit.getScheduler().scheduleSyncRepeatingTask(
            plugin,
            plugin.loggedTask("leaderboard hologram updater") { refreshNow() },
            interval,
            interval
        )
    }

    private fun stopUpdater() {
        if (updateTaskId == -1) return
        runCatching { Bukkit.getScheduler().cancelTask(updateTaskId) }
        updateTaskId = -1
    }

    private fun persistLocation(loc: Location) {
        val world = loc.world ?: return
        plugin.config.set("hologram.leaderboard.world", world.name)
        plugin.config.set("hologram.leaderboard.x", loc.x)
        plugin.config.set("hologram.leaderboard.y", loc.y)
        plugin.config.set("hologram.leaderboard.z", loc.z)
        plugin.config.set("hologram.leaderboard.yaw", loc.yaw.toDouble())
        plugin.config.set("hologram.leaderboard.pitch", loc.pitch.toDouble())
    }

    private fun persistNpcLocation(loc: Location) {
        val world = loc.world ?: return
        plugin.config.set("npc.mayor.world", world.name)
        plugin.config.set("npc.mayor.x", loc.x)
        plugin.config.set("npc.mayor.y", loc.y)
        plugin.config.set("npc.mayor.z", loc.z)
        plugin.config.set("npc.mayor.yaw", loc.yaw.toDouble())
        plugin.config.set("npc.mayor.pitch", loc.pitch.toDouble())
    }

    private fun readNpcLocation(): Location? {
        val worldName = plugin.config.getString("npc.mayor.world") ?: return null
        val world = Bukkit.getWorld(worldName) ?: return null
        val x = plugin.config.getDouble("npc.mayor.x")
        val y = plugin.config.getDouble("npc.mayor.y")
        val z = plugin.config.getDouble("npc.mayor.z")
        val yaw = plugin.config.getDouble("npc.mayor.yaw").toFloat()
        val pitch = plugin.config.getDouble("npc.mayor.pitch").toFloat()
        return Location(world, x, y, z, yaw, pitch)
    }

    private fun readHologramLocation(): Location? {
        val worldName = plugin.config.getString("hologram.leaderboard.world") ?: return null
        val world = Bukkit.getWorld(worldName) ?: return null
        val x = plugin.config.getDouble("hologram.leaderboard.x")
        val y = plugin.config.getDouble("hologram.leaderboard.y")
        val z = plugin.config.getDouble("hologram.leaderboard.z")
        val yaw = plugin.config.getDouble("hologram.leaderboard.yaw").toFloat()
        val pitch = plugin.config.getDouble("hologram.leaderboard.pitch").toFloat()
        return Location(world, x, y, z, yaw, pitch)
    }

    @EventHandler
    fun onPluginEnable(e: PluginEnableEvent) {
        val name = e.plugin.name.lowercase()
        if (name !in LeaderboardHologramProviderFactory.watchedPluginNames()) return
        reloadProvider()
        if (plugin.hasShowcase()) {
            plugin.showcase.sync()
        }
    }

    @EventHandler
    fun onPluginDisable(e: PluginDisableEvent) {
        val name = e.plugin.name.lowercase()
        if (name !in LeaderboardHologramProviderFactory.watchedPluginNames()) return
        reloadProvider()
        if (plugin.hasShowcase()) {
            plugin.showcase.sync()
        }
    }

    private fun reloadProvider() {
        val previous = provider
        val selected = LeaderboardHologramProviderFactory.select(plugin)
        if (active && previous.id != selected.id && previous.id != "disabled" && previous.isAvailable(plugin)) {
            removeHologram(previous)
        }
        provider = selected
        if (previous.id != selected.id) {
            lastRenderedKey = null
        }

        if (plugin.config.getString("hologram.leaderboard.backend") != selected.id) {
            plugin.config.set("hologram.leaderboard.backend", selected.id)
            plugin.saveConfig()
        }

        plugin.logger.info("[LeaderboardHologram] Using provider: ${selected.id}")
    }

    private companion object {
        private const val KEY_SEPARATOR: String = "\u0000"
        private val DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z")
        private const val DEFAULT_SWITCHING_Y_OFFSET: Double = 0.9
        private val LEGACY_SWITCHING_Y_OFFSETS: Set<Double> = setOf(2.15, 2.8)
    }
}

private fun Double.scaled(): Long = (this * 1000.0).roundToLong()
