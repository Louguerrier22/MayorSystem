package mayorSystem.papi

import mayorSystem.MayorPlugin
import me.clip.placeholderapi.expansion.PlaceholderExpansion
import mayorSystem.data.CandidateEntry
import mayorSystem.messaging.DisplayTextParser
import mayorSystem.util.LeaderboardLimits
import java.time.Instant
import org.bukkit.Bukkit
import org.bukkit.entity.Player

class MayorPlaceholderExpansion(private val plugin: MayorPlugin) : PlaceholderExpansion() {
    private data class LeaderboardEntrySnapshot(
        val candidate: CandidateEntry,
        val votes: Int,
        val displayName: String
    )

    private data class LeaderboardSnapshot(
        val term: Int,
        val entries: List<LeaderboardEntrySnapshot>,
        val createdAt: Long
    )

    private val cacheTtlMs = 2000L
    @Volatile
    private var snapshot: LeaderboardSnapshot? = null
    private val lock = Any()

    override fun getIdentifier(): String = "mayorsystem"

    override fun getAuthor(): String = "MayorSystem"

    override fun getVersion(): String = plugin.pluginMeta.version

    override fun persist(): Boolean = true

    override fun onPlaceholderRequest(player: Player?, params: String): String? {
        if (!plugin.isReady()) return ""

        val key = params.lowercase()
        when (key) {
            "title_name" -> return plugin.settings.titleName
            "title_name_lower" -> return plugin.settings.titleNameLower()
            "title_display" -> return legacyTitle(plugin.settings.resolvedTitlePlayerPrefix())
            "title_tag" -> return "&6[${plugin.settings.titleName}]"
        }

        val (currentTerm, term) = plugin.termService.computeNow()
        when (key) {
            "current_term" -> return displayTerm(currentTerm)
            "election_term", "leaderboard_term" -> return displayTerm(term)
            "election_open" -> return (term >= 0 &&
                plugin.termService.isElectionOpen(Instant.now(), term, persistPause = false)).toString()
            "election_opens_at" -> return if (term >= 0) plugin.termService.timesFor(term).electionOpen.toString() else ""
            "election_closes_at" -> return if (term >= 0) plugin.termService.timesFor(term).electionClose.toString() else ""
        }

        val parts = params.split('_')
        if (parts.size >= 3 && parts[0].equals("leaderboard", ignoreCase = true)) {
            val pos = parts[1].toIntOrNull() ?: return ""
            if (pos <= 0) return ""
            val field = parts.drop(2).joinToString("_").lowercase()
            val entries = leaderboard(term, pos.coerceAtMost(LeaderboardLimits.MAX_ENTRIES))
            val entry = entries.getOrNull(pos - 1) ?: return ""
            if (!plugin.isReady() || rankingsHidden()) return ""
            return when (field) {
                "name" -> entry.candidate.lastKnownName
                "display_name" -> entry.displayName
                "votes" -> entry.votes.toString()
                "uuid" -> entry.candidate.uuid.toString()
                else -> ""
            }
        }

        return ""
    }

    private fun rankingsHidden() = plugin.settings.run { hideLiveResults || anonymousVoting }

    private fun displayTerm(term: Int): String = if (term >= 0) (term + 1).toString() else ""

    private fun leaderboard(term: Int, limit: Int): List<LeaderboardEntrySnapshot> {
        if (term < 0 || rankingsHidden()) return emptyList()
        val safeLimit = limit.coerceIn(1, LeaderboardLimits.MAX_ENTRIES)
        val now = System.currentTimeMillis()
        val runoff = plugin.store.runoff(term) != null
        val cached = snapshot
        if (!runoff && cached != null && cached.term == term && now - cached.createdAt < cacheTtlMs && cached.entries.size >= safeLimit) {
            return cached.entries
        }
        val previousDisplayNames = synchronized(lock) {
            val current = snapshot
            if (!runoff && current != null && current.term == term && now - current.createdAt < cacheTtlMs && current.entries.size >= safeLimit) {
                return current.entries
            }
            current?.entries
                ?.associateBy({ it.candidate.uuid }, { it.displayName })
                .orEmpty()
        }
        val entries = plugin.store.topCandidates(term, safeLimit, includeRemoved = false).map { (candidate, votes) ->
            LeaderboardEntrySnapshot(
                candidate = candidate,
                votes = votes,
                displayName = resolveDisplayName(candidate, previousDisplayNames[candidate.uuid])
            )
        }
        synchronized(lock) {
            val current = snapshot
            if (!runoff && current != null && current.term == term && now - current.createdAt < cacheTtlMs && current.entries.size >= safeLimit) {
                return current.entries
            }
            snapshot = if (runoff) null else LeaderboardSnapshot(term = term, entries = entries, createdAt = now)
            return entries
        }
    }

    private fun resolveDisplayName(candidate: CandidateEntry, cachedDisplay: String?): String {
        if (!Bukkit.isPrimaryThread()) {
            return cachedDisplay ?: candidate.lastKnownName
        }

        return runCatching {
            plugin.playerDisplayNames.resolve(candidate.uuid, candidate.lastKnownName).plain
        }.getOrElse {
            cachedDisplay ?: candidate.lastKnownName
        }
    }

    private fun legacyTitle(raw: String): String =
        DisplayTextParser.legacyAmpersand(raw)
}
