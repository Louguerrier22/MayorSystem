package mayorSystem.elections

import mayorSystem.MayorPlugin
import mayorSystem.api.events.ElectionExtendedEvent
import mayorSystem.api.events.ElectionFinalizedEvent
import mayorSystem.api.events.ElectionLifecycleEvent
import mayorSystem.api.events.ElectionOpenedEvent
import mayorSystem.data.store.RegistrationMode
import mayorSystem.config.Settings
import mayorSystem.data.MayorStore
import mayorSystem.domain.election.MAX_CURRENT_TERM
import mayorSystem.domain.election.RunoffRound
import mayorSystem.domain.election.termAtAnchor
import mayorSystem.data.CandidateEntry
import mayorSystem.data.CandidateStatus
import mayorSystem.data.CustomPerkRequest
import mayorSystem.data.RequestStatus
import net.kyori.adventure.text.Component
import net.kyori.adventure.title.Title
import mayorSystem.messaging.MayorBroadcasts
import mayorSystem.messaging.MiniMessageSafety
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.logging.Level
import mayorSystem.config.MayorStepdownPolicy
import mayorSystem.config.SystemGateOption

private data class TermStartOverrideResolution(
    val start: Instant,
    val adjusted: Boolean,
    val note: String? = null
)

private data class ScheduleRecoveryState(
    val currentTerm: Int,
    val nextElectionTerm: Int,
    val latestWinnerTerm: Int?
)

data class TermTimes(
    val termStart: Instant,
    val termEnd: Instant,
    val electionOpen: Instant,
    val electionClose: Instant
)

/**
 * Term timeline + election finalization.
 *
 * Core idea:
 * - Terms normally begin at settings.firstTermStart, then repeat every settings.termLength.
 * - Admins can *shift the schedule* by setting term start overrides for specific terms:
 *   admin.term_start_override.<termIndex> = ISO-8601 instant string
 *   When an override exists for term K, all terms >= K follow from that start time by termLength steps,
 *   until another override appears.
 *
 * - Admins can also "hard override" election open/closed:
 *   admin.election_override.<termIndex> = OPEN/CLOSED
 *
 * The goal is: no matter what admins do, every component reads from the same source of truth.
 */
class TermService internal constructor(
    private val plugin: MayorPlugin,
    private val publishLifecycle: (ElectionLifecycleEvent) -> Unit,
    private val refreshAnalytics: () -> Unit = {}
) {
    constructor(plugin: MayorPlugin) : this(plugin, { Bukkit.getPluginManager().callEvent(it) })

    private val plain = PlainTextComponentSerializer.plainText()
    private fun mmSafe(input: String): String = MiniMessageSafety.escapeUntrustedPlayerText(input)

    /**
     * Hard guardrail: any admin action or scheduled tick that mutates
     * election/term state must run "one at a time".
     *
     * Why: admins can spam-click menu buttons, multiple staff can use menus
     * at the same time, and the scheduled tick can fire mid-action.
     * This lock prevents race-y double-finalizes or partially written state.
     */
    private val stateLock = Mutex()
    private val tickRunning = AtomicBoolean(false)

    internal suspend fun <T> withElectionWrite(action: suspend () -> T): T = stateLock.withLock { action() }

    // ---------------------------------------------------------------------
    // Election-open broadcast (optional UX)
    // ---------------------------------------------------------------------

    private enum class BroadcastMode { DISABLED, CHAT, TITLE, BOTH }

    internal fun replaceBuiltins(
        raw: String,
        termHuman: Int,
        mayorUuid: UUID? = null,
        mayorName: String? = null,
        extraPlaceholders: Map<String, String> = emptyMap(),
        resolvePlaceholder: (String) -> String = { it }
    ): String {
        val rawMayorName = mayorRawName(mayorName)
        val titledMayor = mayorDisplayName(mayorUuid, mayorName)
        val built = raw
            .replace("%term%", termHuman.toString())
            .replace("%title_name%", plugin.settings.titleName)
            .replace("%title_name_lower%", plugin.settings.titleNameLower())
            .replace("%title_command%", plugin.settings.titleCommand)
            .replace("%title_player_prefix%", plugin.settings.resolvedTitlePlayerPrefix())
        return MiniMessageSafety.replaceTextPlaceholders(built) { token ->
            when (token) {
                "%mayor_name%" -> rawMayorName
                "%mayor_display_name%" -> titledMayor
                else -> extraPlaceholders[token.substring(1, token.lastIndex)] ?: resolvePlaceholder(token)
            }
        }
    }

    private fun mayorRawName(mayorName: String?): String {
        val baseName = mayorName?.trim()?.takeIf { it.isNotBlank() } ?: "None"
        return MiniMessageSafety.sanitizeUntrustedMiniMessage(baseName)
    }

    private fun rawPlayerName(name: String?): String {
        val baseName = name?.trim()?.takeIf { it.isNotBlank() } ?: "Unknown"
        return MiniMessageSafety.sanitizeUntrustedMiniMessage(baseName)
    }

    private fun mayorDisplayName(mayorUuid: UUID?, mayorName: String?): String {
        val baseName = mayorRawName(mayorName)
        if (baseName.equals("None", ignoreCase = true)) return baseName
        return if (mayorUuid == null) baseName else plugin.playerDisplayNames.resolveMayor(mayorUuid, mayorName).mini
    }

    private fun parseBroadcastMode(raw: String?, default: BroadcastMode): BroadcastMode {
        return when (raw?.uppercase()) {
            "DISABLED", "NONE", "OFF" -> BroadcastMode.DISABLED
            "CHAT" -> BroadcastMode.CHAT
            "BOTH" -> BroadcastMode.BOTH
            "TITLE" -> BroadcastMode.TITLE
            else -> default
        }
    }

    private fun broadcastMode(
        path: String = "election.broadcast.mode",
        default: BroadcastMode = BroadcastMode.TITLE
    ): BroadcastMode = parseBroadcastMode(plugin.config.getString(path, default.name), default)

    private fun sendAnnouncement(
        event: String,
        mode: BroadcastMode,
        termHuman: Int,
        chatLines: List<String> = plugin.config.getStringList("election.broadcast.$event.chat_lines"),
        mayorUuid: UUID? = null,
        mayorName: String? = null,
        extraPlaceholders: Map<String, String> = emptyMap()
    ) {
        if (mode == BroadcastMode.DISABLED) return
        val config = plugin.config
        val title = config.getString("election.broadcast.$event.title").orEmpty()
        val subtitle = config.getString("election.broadcast.$event.subtitle").orEmpty()
        val times = Title.Times.times(
            Duration.ofMillis(config.getLong("election.broadcast.title.fade_in_ms", 500L)),
            Duration.ofMillis(config.getLong("election.broadcast.title.stay_ms", 4000L)),
            Duration.ofMillis(config.getLong("election.broadcast.title.fade_out_ms", 800L))
        )

        fun render(player: Player, raw: String) =
            replaceBuiltins(raw, termHuman, mayorUuid, mayorName, extraPlaceholders) { token ->
                MayorBroadcasts.applyPapi(player, token)
            }

        if (mode != BroadcastMode.TITLE && chatLines.isNotEmpty()) {
            MayorBroadcasts.broadcastResolvedChat(chatLines, ::render)
        }
        if (mode == BroadcastMode.CHAT) return

        for (player in Bukkit.getOnlinePlayers()) {
            fun component(raw: String) = MayorBroadcasts.deserialize(render(player, raw))
            player.showTitle(Title.title(component(title), component(subtitle), times))
        }
    }

    fun broadcastVoteActivity(
        termIndex: Int,
        voterUuid: UUID,
        voterName: String,
        candidateUuid: UUID,
        candidateName: String
    ) {
        if (plugin.settings.isBlocked(SystemGateOption.BROADCASTS)) return
        if (termIndex < 0) return
        if (!plugin.config.getBoolean("election.broadcast.enabled", true)) return

        if (plugin.settings.anonymousVoting || plugin.settings.hideLiveResults) return
        val mode = broadcastMode("election.broadcast.vote.mode", BroadcastMode.CHAT)
        if (mode == BroadcastMode.DISABLED) return

        val termHuman = termIndex + 1
        val rawVoterName = rawPlayerName(voterName)
        val rawCandidateName = rawPlayerName(candidateName)
        val placeholders = mapOf(
            "player_name" to rawVoterName,
            "player_display_name" to plugin.playerDisplayNames.resolve(voterUuid, voterName).mini,
            "candidate_name" to rawCandidateName,
            "candidate_display_name" to plugin.playerDisplayNames.resolve(candidateUuid, candidateName).mini
        )

        sendAnnouncement("vote", mode, termHuman, extraPlaceholders = placeholders)
    }

    fun broadcastApplyActivity(termIndex: Int, playerUuid: UUID, playerName: String) {
        if (plugin.settings.isBlocked(SystemGateOption.BROADCASTS)) return
        if (termIndex < 0) return
        if (!plugin.config.getBoolean("election.broadcast.enabled", true)) return

        val mode = broadcastMode("election.broadcast.apply.mode", BroadcastMode.DISABLED)
        if (mode == BroadcastMode.DISABLED) return

        val termHuman = termIndex + 1
        val rawPlayerName = rawPlayerName(playerName)
        val placeholders = mapOf(
            "player_name" to rawPlayerName,
            "player_display_name" to plugin.playerDisplayNames.resolve(playerUuid, playerName).mini
        )

        sendAnnouncement("apply", mode, termHuman, extraPlaceholders = placeholders)
    }

    private suspend fun observeElectionOpen(now: Instant, electionTermIndex: Int) {
        if (electionTermIndex < 0) return
        if (!isElectionOpen(now, electionTermIndex)) return
        if (plugin.store.electionOpenAnnounced(electionTermIndex)) return

        val observed = plugin.config.getInt("admin.last_open_event", -1) == electionTermIndex
        val broadcast = !plugin.settings.isBlocked(SystemGateOption.BROADCASTS) &&
            plugin.config.getBoolean("election.broadcast.enabled", true)
        if (broadcast) {
            withContext(Dispatchers.IO) {
                plugin.store.setElectionOpenAnnounced(electionTermIndex, true)
            }
        } else if (!observed) {
            plugin.config.set("admin.last_open_event", electionTermIndex)
            plugin.saveConfig()
        }
        if (!observed) publishLifecycle(ElectionOpenedEvent(electionTermIndex))
        if (!broadcast) return

        val termHuman = electionTermIndex + 1
        val mode = broadcastMode()

        sendAnnouncement("open", mode, termHuman)
    }

    private suspend fun maybeBroadcastMayorElected(termIndex: Int, mayorUuid: UUID, mayorName: String) {
        if (plugin.settings.isBlocked(SystemGateOption.BROADCASTS)) return
        if (termIndex < 0) return
        if (!plugin.config.getBoolean("election.broadcast.enabled", true)) return
        if (termActivationComplete(termIndex)) return

        val termHuman = termIndex + 1
        val mode = broadcastMode()

        val baseChatLines = plugin.config.getStringList("election.broadcast.elected.chat_lines")
        if (baseChatLines.isEmpty() && mode == BroadcastMode.CHAT) return

        val perkLine = buildPerkSummaryLine(termIndex, mayorUuid)
        val chatLines = if (perkLine == null) baseChatLines else baseChatLines + perkLine

        sendAnnouncement("elected", mode, termHuman, chatLines, mayorUuid, mayorName)
    }

    private fun buildPerkSummaryLine(termIndex: Int, mayorUuid: UUID): String? {
        val chosen = plugin.store.chosenPerks(termIndex, mayorUuid)
        if (chosen.isEmpty()) return null

        return perkSummaryLine(chosen.map { plugin.perks.displayNameFor(termIndex, it, null) })
    }


    // -------------------------------------------------------------------------
    // Schedule / timeline
    // -------------------------------------------------------------------------

    /**
     * Compute (currentTermIndex, electionTermIndex) from "now".
     * - currentTermIndex starts at 0 for term #1, -1 if first term hasn't started yet
     * - electionTermIndex is always currentTermIndex + 1
     *
     * IMPORTANT: This respects admin term_start_override shifts.
     */
    fun compute(now: Instant): Pair<Int, Int> = resolveTimeline(computeTimeline(now), latestPersistedWinnerTerm())

    private fun resolveTimeline(timeline: Pair<Int, Int>, persistedWinnerTerm: Int?): Pair<Int, Int> {
        val (current, electionTerm) = timeline
        val terminalVacantTerm = latestTerminalVacantTerm()
        val resolvedTerm = listOfNotNull(persistedWinnerTerm, terminalVacantTerm).maxOrNull()?.coerceAtMost(MAX_CURRENT_TERM)
        if (resolvedTerm != null && resolvedTerm > current) {
            return resolvedTerm to (resolvedTerm + 1)
        }

        return current to electionTerm
    }

    private fun computeTimeline(now: Instant, persistPause: Boolean = true): Pair<Int, Int> {
        val effectiveNow = effectiveNow(now, persistPause)
        pendingRunoff()?.let { return (it.term - 1) to it.term }
        val anchor0 = termStart(0)

        // before term #1 begins
        if (effectiveNow.isBefore(anchor0)) return -1 to 0

        val termLen = cycleLength()

        // We treat the schedule as segments. Each segment is defined by an anchor:
        // (termIndex -> startInstant). The base anchor is term 0.
        // Admin overrides introduce new anchors.
        val anchors = buildAnchors()

        // Find the active segment for "now".
        // Walk anchors in order: if there's a next anchor and now >= next.start, move forward.
        var activeAnchorIndex = 0
        while (activeAnchorIndex + 1 < anchors.size && !effectiveNow.isBefore(anchors[activeAnchorIndex + 1].second)) {
            activeAnchorIndex++
        }

        val (segmentTermIndex, segmentStart) = anchors[activeAnchorIndex]
        val current = termAtAnchor(
            segmentTermIndex, segmentStart, effectiveNow, termLen, anchors.getOrNull(activeAnchorIndex + 1)?.first
        )
        return current to (current + 1)
    }

    @Volatile
    private var cachedComputeAtMs: Long = 0L
    @Volatile
    private var cachedComputeInstant: Instant? = null
    @Volatile
    private var cachedComputeResult: Pair<Int, Int>? = null

    fun computeCached(now: Instant): Pair<Int, Int> {
        val nowMs = System.currentTimeMillis()
        val cachedInstant = cachedComputeInstant
        val cached = cachedComputeResult
        if (cached != null && cachedInstant == now && nowMs - cachedComputeAtMs < 1000L) {
            return cached
        }
        val result = compute(now)
        cachedComputeAtMs = nowMs
        cachedComputeInstant = now
        cachedComputeResult = result
        return result
    }

    fun computeNow(): Pair<Int, Int> = computeCached(Instant.now())

    fun invalidateScheduleCache() {
        cachedComputeAtMs = 0L
        cachedComputeInstant = null
        cachedComputeResult = null
    }

    /**
     * Compute term timeline for a specific term index (0-based).
     * IMPORTANT: respects term_start_override schedule shifts.
     */
    internal fun pendingRunoff(): RunoffRound? = if (plugin.hasStore() && plugin.store.isReady()) {
        plugin.store.pendingRunoff(latestTerminalVacantTerm() ?: -1)
    } else null

    fun timesFor(termIndex: Int): TermTimes {
        pendingRunoff()?.takeIf { it.term == termIndex }?.let {
            return TermTimes(it.closesAt, it.closesAt.plus(plugin.settings.termLength), it.opensAt, it.closesAt)
        }
        val termLen = plugin.settings.termLength
        val termStart = termStart(termIndex)
        val termEnd = termStart.plus(termLen)
        val electionClose = termStart
        val electionOpen = electionClose.minus(plugin.settings.voteWindow)
        return TermTimes(termStart, termEnd, electionOpen, electionClose)
    }

    /**
     * Timeline-based election window + admin open/closed override.
     *
     * This is the *single* method every page/command should use.
     */
    fun isElectionOpen(now: Instant, electionTermIndex: Int): Boolean =
        isElectionOpen(now, electionTermIndex, persistPause = true)

    internal fun isElectionOpen(now: Instant, electionTermIndex: Int, persistPause: Boolean): Boolean {
        val runoff = pendingRunoff()
        if (runoff != null) return runoff.term == electionTermIndex && runoff.isOpen(effectiveNow(now, persistPause))
        if (plugin.hasStore() && plugin.store.isReady() && plugin.store.runoff(electionTermIndex) != null) return false
        return when (getElectionOverride(electionTermIndex)) {
            "OPEN" -> true
            "CLOSED" -> false
            else -> {
                val t = timesFor(electionTermIndex)
                val effectiveNow = effectiveNow(now, persistPause)
                !effectiveNow.isBefore(t.electionOpen) && effectiveNow.isBefore(t.electionClose)
            }
        }
    }

    internal fun electionTimeLeft(now: Instant, term: Int, open: Boolean): Duration? {
        if (term < 0 || plugin.settings.isBlocked(SystemGateOption.SCHEDULE)) return null
        if (getElectionOverride(term) != null && pendingRunoff()?.term != term) return null
        val times = timesFor(term)
        val boundary = if (open) times.electionClose else times.electionOpen
        return Duration.between(effectiveNow(now, persistPause = false), boundary).takeIf { it > Duration.ZERO }
    }

    private fun effectiveNow(now: Instant, persistPause: Boolean = true): Instant {
        val totalMs = plugin.config.getLong("admin.pause.total_ms", 0L).coerceAtLeast(0)
        val startedRaw = plugin.config.getString("admin.pause.started_at")
        val startedAt = startedRaw?.let { runCatching { Instant.parse(it) }.getOrNull() }
        val pauseEnabled = plugin.settings.pauseEnabled &&
            plugin.settings.pauseOptions.contains(SystemGateOption.SCHEDULE)

        val primary = Bukkit.isPrimaryThread()
        val pausedMs = if (startedAt != null && (pauseEnabled || primary)) {
            Duration.between(startedAt, now).toMillis().coerceAtLeast(0)
        } else 0L

        if (primary && persistPause && pauseEnabled != (startedAt != null)) {
            if (!pauseEnabled) plugin.config.set("admin.pause.total_ms", totalMs + pausedMs)
            plugin.config.set("admin.pause.started_at", if (pauseEnabled) now.toString() else null)
            plugin.saveConfig()
        }
        return now.minusMillis(totalMs + pausedMs)
    }

    private fun normalizePauseState(now: Instant): Boolean {
        var changed = false
        var totalMs = plugin.config.getLong("admin.pause.total_ms", 0L)
        if (totalMs < 0L) {
            plugin.config.set("admin.pause.total_ms", 0L)
            plugin.logger.warning("Recovered stale pause state: clamped negative admin.pause.total_ms to 0.")
            totalMs = 0L
            changed = true
        }

        val pauseEnabled = plugin.settings.pauseEnabled &&
            plugin.settings.pauseOptions.contains(SystemGateOption.SCHEDULE)
        val startedRaw = plugin.config.getString("admin.pause.started_at")
        val startedAt = startedRaw?.let { runCatching { Instant.parse(it) }.getOrNull() }

        if (!startedRaw.isNullOrBlank() && startedAt == null) {
            plugin.config.set("admin.pause.started_at", null)
            plugin.logger.warning("Recovered stale pause state: cleared invalid admin.pause.started_at='$startedRaw'.")
            changed = true
        }

        if (startedAt != null && startedAt.isAfter(now)) {
            plugin.config.set("admin.pause.started_at", now.toString())
            plugin.logger.warning("Recovered stale pause state: clamped future admin.pause.started_at to now.")
            changed = true
            return true
        }

        if (pauseEnabled && startedAt == null) {
            plugin.config.set("admin.pause.started_at", now.toString())
            plugin.logger.info("Recovered paused schedule state: restored missing admin.pause.started_at.")
            changed = true
        }

        if (!pauseEnabled && startedAt != null) {
            val deltaMs = Duration.between(startedAt, now).toMillis().coerceAtLeast(0)
            plugin.config.set("admin.pause.total_ms", totalMs.coerceAtLeast(0L) + deltaMs)
            plugin.config.set("admin.pause.started_at", null)
            plugin.logger.info("Recovered stale pause state: folded running pause into admin.pause.total_ms and cleared started_at.")
            changed = true
        }

        return changed
    }

    // -------------------------------------------------------------------------
    // Admin controls (instant actions)
    // -------------------------------------------------------------------------

    /**
     * Start the election NOW in a way that keeps a logical schedule:
     * - election opens now
     * - election closes at (now + voteWindow)
     * - next term starts at (now + voteWindow)
     *
     * This shifts the schedule earlier/later by creating an anchor at the upcoming term start.
     */
    suspend fun forceStartElectionNow(): Boolean {
        if (plugin.settings.isBlocked(SystemGateOption.SCHEDULE)) return false

        return stateLock.withLock {
            val now = Instant.now()
            selfHealScheduleState(now, allowActivationRecovery = false)
            val electionTerm = compute(now).second
            if (electionTerm < 0 || pendingRunoff() != null) return@withLock false
            forceStartElectionNowInternal(now, electionTerm)
        }
    }

    suspend fun forceMayorStepdownNow(mayorUuid: UUID, policy: MayorStepdownPolicy): Boolean {
        val livePolicy = plugin.settings.mayorStepdownPolicy
        if (policy == MayorStepdownPolicy.OFF || livePolicy == MayorStepdownPolicy.OFF) return false
        if (plugin.settings.isBlocked(SystemGateOption.SCHEDULE)) return false

        return stateLock.withLock {
            val effectivePolicy = plugin.settings.mayorStepdownPolicy
            if (effectivePolicy == MayorStepdownPolicy.OFF) return@withLock false
            val now = Instant.now()
            selfHealScheduleState(now, allowActivationRecovery = false)
            val (currentTerm, electionTerm) = compute(now)
            if (currentTerm < 0) return@withLock false

            val currentMayor = plugin.store.winner(currentTerm)
            if (currentMayor == null || currentMayor != mayorUuid) return@withLock false

            val opened = pendingRunoff() != null || forceStartElectionNowInternal(now, electionTerm)
            if (!opened) return@withLock false

            if (effectivePolicy == MayorStepdownPolicy.NO_MAYOR) {
                if (!plugin.settings.isBlocked(SystemGateOption.PERKS)) {
                    try {
                        plugin.perks.clearPerks(currentTerm)
                    } catch (t: Throwable) {
                        plugin.logger.log(Level.SEVERE, "Failed to clear perks for term=$currentTerm", t)
                    }
                }
                withContext(Dispatchers.IO) {
                    plugin.store.clearWinner(currentTerm)
                }
                setMayorVacant(currentTerm, true)
                plugin.saveConfig()
                if (!plugin.settings.isBlocked(SystemGateOption.MAYOR_NPC) && plugin.hasMayorNpc()) {
                    plugin.mayorNpc.forceUpdateMayorForTerm(currentTerm)
                }
                if (plugin.hasMayorUsernamePrefix()) {
                    plugin.mayorUsernamePrefix.syncKnownMayor(null, mayorUuid)
                }
            }

            true
        }
    }

    /**
     * End the election NOW and start the new term instantly.
     *
     * This:
     * - finalizes the election for the upcoming term
     * - clears previous term perks + publishes winning custom perks + purges old custom requests
     * - elects winner (or forced mayor) and applies perks
     * - shifts schedule: upcoming term starts NOW
     */
    
    suspend fun forceEndElectionNow(): Boolean {
        if (plugin.settings.isBlocked(SystemGateOption.SCHEDULE)) return false

        return stateLock.withLock {
            val now = Instant.now()
            selfHealScheduleState(now, allowActivationRecovery = false)
            val (currentTerm, nextTerm) = compute(now)
            if (pendingRunoff()?.let { effectiveNow(now) < it.closesAt } == true) return@withLock false
            val electionTerm = resolutionTerm(currentTerm, nextTerm, latestPersistedWinnerTerm())
            if (electionTerm < 0) return@withLock false
            safeFinalizeElectionForTerm(
                electionTerm = electionTerm,
                currentTermAtCall = electionTerm - 1,
                forcedTermStart = now
            )
        }
    }

    /**
     * Force-elect a specific player and start the new term immediately.
     * This is the "big red button" for admins.
     */
    
    suspend fun forceElectNow(uuid: UUID, name: String, perks: Set<String> = emptySet()): Boolean {
        if (plugin.settings.isBlocked(SystemGateOption.SCHEDULE)) return false

        return stateLock.withLock {
            val now = Instant.now()
            selfHealScheduleState(now, allowActivationRecovery = false)
            val (currentTerm, electionTerm) = compute(now)
            if (electionTerm < 0) return@withLock false
            val round = plugin.store.runoff(electionTerm)
            if (round != null && (uuid !in round.finalists || plugin.store.candidateEntry(electionTerm, uuid)?.status != CandidateStatus.ACTIVE)) {
                return@withLock false
            }

            val termLimit = plugin.settings.consecutiveTermLimit
            if (termLimit > 0 && plugin.store.reachedTermLimit(electionTerm, uuid, termLimit)) return@withLock false
            withContext(Dispatchers.IO) {
                if (termLimit == 0) {
                    plugin.store.registerCandidate(electionTerm, uuid, name, perks, RegistrationMode.FORCE)
                } else {
                    plugin.store.registerEligibleCandidate(electionTerm, uuid, name, perks, RegistrationMode.FORCE, termLimit)
                }
            }

            // Store forced mayor for audit / UI visibility (optional, but nice).
            plugin.config.set("admin.forced_mayor.$electionTerm.uuid", uuid.toString())
            plugin.config.set("admin.forced_mayor.$electionTerm.name", name)
            plugin.saveConfig()

            // Force-start the upcoming term right now.
            safeFinalizeElectionForTerm(
                electionTerm = electionTerm,
                currentTermAtCall = currentTerm,
                forcedTermStart = now
            )
        }
    }

    /**
     * Wipe every admin override related to a specific election term.
     *
     * This exists for the Admin UI “Clear overrides” button.
     *
     * What it clears:
     * - admin.election_override.<term>
     * - admin.forced_mayor.<term>
     * - admin.term_start_override.<term>
     * - admin.mayor_vacant.<term>
     */
    suspend fun clearAllOverridesForTerm(term: Int): Boolean {
        if (term < 0) return false
        return stateLock.withLock {
            val terminalCleared = isTerminalVacant(term)
            if (terminalCleared && plugin.hasStore() && plugin.store.isReady() && plugin.store.runoff(term) != null) {
                return@withLock false
            }
            plugin.config.set("admin.election_override.$term", null)
            plugin.config.set("admin.forced_mayor.$term", null)
            plugin.config.set("admin.term_start_override.$term", null)
            plugin.config.set("admin.mayor_vacant.$term", null)
            plugin.config.set("admin.election_terminal_vacant.$term", null)
            plugin.saveConfig()
            invalidateScheduleCache()
            selfHealScheduleState(Instant.now(), allowActivationRecovery = false)
            if (terminalCleared) refreshAnalytics()
            terminalCleared
        }
    }

    // -------------------------------------------------------------------------
    // Main loop (scheduled tick)
    // -------------------------------------------------------------------------

    /**
     * Called on a repeating task.
     * - finalizes the election when the voting window closes (or admin forces CLOSE)
     * - clears previous term perks
     * - elects the next mayor (or admin-forced mayor)
     * - applies the new term perks
     * - after a term ends: publishes winning custom perk(s) into perks.sections.public_perks,
     *   and deletes any non-approved custom perk requests from that ended term.
     */
    fun tick() {
        if (plugin.settings.isBlocked(SystemGateOption.SCHEDULE)) return
        if (!tickRunning.compareAndSet(false, true)) return
        plugin.scope.launch(plugin.mainDispatcher) {
            try {
                stateLock.withLock {
                    tickInternal()
                }
            } catch (t: Throwable) {
                plugin.logger.log(Level.SEVERE, "Scheduled term tick failed", t)
            } finally {
                tickRunning.set(false)
            }
        }
    }

    suspend fun tickNow() {
        if (plugin.settings.isBlocked(SystemGateOption.SCHEDULE)) return
        stateLock.withLock {
            tickInternal()
        }
    }

    private suspend fun tickInternal() {
        try {
            val now = Instant.now()
            val recovered = selfHealScheduleState(now, allowActivationRecovery = true)
            val currentTerm = recovered.currentTerm
            val nextElectionTerm = recovered.nextElectionTerm
            val runoff = pendingRunoff()
            if (runoff != null) {
                val electionNow = effectiveNow(now)
                if (electionNow >= runoff.closesAt) {
                    safeFinalizeElectionForTerm(runoff.term, runoff.term - 1, electionNow)
                }
                return
            }

            observeElectionOpen(now, nextElectionTerm)

            // -----------------------------------------------------------------
            // 1) Catch-up guardrail (startup + normal runtime)
            // -----------------------------------------------------------------
            // If the schedule says we're already inside a term but no winner was
            // ever recorded for that term (e.g., server was offline at term start),
            // we MUST finalize that term immediately so perks + mayor actually apply.
            if (currentTerm >= 0) {
                val needsStart = !isTermResolved(currentTerm)
                if (needsStart && !isMayorVacant(currentTerm)) {
                    // Starting term K ends term K-1.
                    safeFinalizeElectionForTerm(
                        electionTerm = currentTerm,
                        currentTermAtCall = currentTerm - 1,
                        forcedTermStart = null
                    )
                    return
                }
            }

            // -----------------------------------------------------------------
            // 2) Admin “force close” on the upcoming election term
            // -----------------------------------------------------------------
            // Some admin UIs toggle an override to close the election early.
            // In that case, we interpret it as “start the next term now”
            // (same semantics as forceEndElectionNow).
            if (nextElectionTerm >= 0) {
                val forcedCloseNext = getElectionOverride(nextElectionTerm) == "CLOSED"
                if (forcedCloseNext && !isTermResolved(nextElectionTerm)) {
                    safeFinalizeElectionForTerm(
                        electionTerm = nextElectionTerm,
                        currentTermAtCall = currentTerm,
                        forcedTermStart = now
                    )
                    return
                }
            }
        } finally {
            if (plugin.hasShowcase()) {
                plugin.showcase.sync()
            }
        }
    }

    private suspend fun selfHealScheduleState(now: Instant, allowActivationRecovery: Boolean): ScheduleRecoveryState {
        var configChanged = false

        if (normalizePauseState(now)) {
            configChanged = true
        }

        val recovering = if (plugin.hasStore() && plugin.store.isReady()) plugin.store.pendingCleanupTerm() else null
        if (recovering != null) endPreviousTerm(recovering, settled = true)
        if (plugin.hasStore() && plugin.store.isReady()) {
            val vacancy = plugin.store.latestVacantRunoff()
            if (vacancy != null && !isTerminalVacant(vacancy.term) &&
                vacancy.term > (latestPersistedWinnerTerm() ?: -1) && vacancy.term > (latestTerminalVacantTerm() ?: -1)
            ) {
                applyVacantRunoff(vacancy)
                refreshAnalytics()
            }
        }

        var provisionalCurrent = computeTimeline(now).first
        var latestWinnerTerm = latestPersistedWinnerTerm()
        var latestTerminalVacantTerm = latestTerminalVacantTerm()
        var latestResolvedTerm = listOfNotNull(latestWinnerTerm, latestTerminalVacantTerm).maxOrNull()

        if (sanitizeTermStartOverrideConfig(provisionalCurrent, latestResolvedTerm)) {
            configChanged = true
            invalidateScheduleCache()
            provisionalCurrent = computeTimeline(now).first
        }

        var (currentTerm, nextElectionTerm) = computeTimeline(now)

        if (sanitizeElectionOverrideConfig(nextElectionTerm)) {
            configChanged = true
        }
        if (sanitizeForcedMayorConfig(nextElectionTerm)) {
            configChanged = true
        }
        if (sanitizeMayorVacancyConfig(currentTerm)) {
            configChanged = true
        }
        if (sanitizeTerminalVacancyConfig()) {
            configChanged = true
        }

        if (configChanged) {
            plugin.saveConfig()
            invalidateScheduleCache()
            val recomputed = computeTimeline(now)
            currentTerm = recomputed.first
            nextElectionTerm = recomputed.second
            latestWinnerTerm = latestPersistedWinnerTerm()
            latestTerminalVacantTerm = latestTerminalVacantTerm()
            latestResolvedTerm = listOfNotNull(latestWinnerTerm, latestTerminalVacantTerm).maxOrNull()
        }

        if (latestResolvedTerm != null && latestResolvedTerm > currentTerm) {
            if (latestWinnerTerm != null && latestWinnerTerm == latestResolvedTerm) {
                reconcileScheduleToLatestWinner(
                    now = now,
                    currentTerm = currentTerm,
                    latestWinnerTerm = latestWinnerTerm,
                    cleanedTerm = recovering
                )
            } else {
                reconcileScheduleToTerminalVacant(
                    now = now,
                    currentTerm = currentTerm,
                    terminalTerm = latestResolvedTerm
                )
                if (recovering != null) acknowledgeCleanup(recovering)
            }
            val recomputed = computeTimeline(now)
            return ScheduleRecoveryState(
                currentTerm = recomputed.first,
                nextElectionTerm = recomputed.second,
                latestWinnerTerm = latestWinnerTerm
            )
        }

        if (recovering != null) acknowledgeCleanup(recovering)
        if (allowActivationRecovery && currentTerm >= 0) {
            recoverCurrentTermActivationIfNeeded(currentTerm)
        }

        return ScheduleRecoveryState(
            currentTerm = currentTerm,
            nextElectionTerm = nextElectionTerm,
            latestWinnerTerm = latestWinnerTerm
        )
    }

    private suspend fun sanitizeElectionOverrideConfig(activeElectionTerm: Int): Boolean {
        val section = plugin.config.getConfigurationSection("admin.election_override") ?: return false
        var changed = false
        for (key in section.getKeys(false)) {
            val term = key.toIntOrNull()
            val value = plugin.config.getString("admin.election_override.$key")?.uppercase()
            val resolved = term?.let { isTermResolved(it) } ?: false
            val shouldRemove = when {
                term == null -> true
                value !in setOf("OPEN", "CLOSED") -> true
                term < activeElectionTerm -> true
                resolved -> true
                else -> false
            }
            if (!shouldRemove) continue
            plugin.config.set("admin.election_override.$key", null)
            plugin.logger.info("Recovered stale election override: cleared admin.election_override.$key.")
            changed = true
        }
        return changed
    }

    private suspend fun sanitizeForcedMayorConfig(activeElectionTerm: Int): Boolean {
        val section = plugin.config.getConfigurationSection("admin.forced_mayor") ?: return false
        var changed = false
        for (key in section.getKeys(false)) {
            val term = key.toIntOrNull()
            val forced = term?.let { getForcedMayor(it) }
            val resolved = term?.let { isTermResolved(it) } ?: false
            val shouldRemove = when {
                term == null -> true
                forced == null -> true
                term < activeElectionTerm -> true
                resolved -> true
                else -> false
            }
            if (!shouldRemove) continue
            plugin.config.set("admin.forced_mayor.$key", null)
            plugin.logger.info("Recovered stale forced mayor override: cleared admin.forced_mayor.$key.")
            changed = true
        }
        return changed
    }

    private suspend fun sanitizeMayorVacancyConfig(currentTerm: Int): Boolean {
        val section = plugin.config.getConfigurationSection("admin.mayor_vacant") ?: return false
        var changed = false
        for (key in section.getKeys(false)) {
            val term = key.toIntOrNull()
            val winner = term?.let { withContext(Dispatchers.IO) { plugin.store.winner(it) } }
            val shouldRemove = when {
                term == null -> true
                term != currentTerm -> true
                winner != null -> true
                else -> false
            }
            if (!shouldRemove) continue
            plugin.config.set("admin.mayor_vacant.$key", null)
            plugin.logger.info("Recovered stale vacancy flag: cleared admin.mayor_vacant.$key.")
            changed = true
        }
        return changed
    }

    private suspend fun sanitizeTerminalVacancyConfig(): Boolean {
        val section = plugin.config.getConfigurationSection("admin.election_terminal_vacant") ?: return false
        var changed = false
        for (key in section.getKeys(false)) {
            val term = key.toIntOrNull()
            val value = plugin.config.getBoolean("admin.election_terminal_vacant.$key", false)
            val winner = term?.let { withContext(Dispatchers.IO) { plugin.store.winner(it) } }
            val shouldRemove = when {
                term == null -> true
                term < 0 -> true
                !value -> true
                winner != null -> true
                else -> false
            }
            if (!shouldRemove) continue
            plugin.config.set("admin.election_terminal_vacant.$key", null)
            plugin.logger.info("Recovered stale terminal vacant flag: cleared admin.election_terminal_vacant.$key.")
            changed = true
        }
        return changed
    }

    private fun sanitizeTermStartOverrideConfig(currentTerm: Int, latestWinnerTerm: Int?): Boolean {
        val section = plugin.config.getConfigurationSection("admin.term_start_override") ?: return false
        if (section.getKeys(false).isEmpty()) return false

        val rawEntries = linkedMapOf<String, String?>()
        val validEntries = linkedMapOf<Int, Instant>()
        var changed = false
        for (key in section.getKeys(false)) {
            val rawValue = plugin.config.getString("admin.term_start_override.$key")
            rawEntries[key] = rawValue
            val term = key.toIntOrNull()
            val instant = rawValue?.let { runCatching { Instant.parse(it) }.getOrNull() }
            if (term == null || term < 0 || instant == null) {
                plugin.config.set("admin.term_start_override.$key", null)
                plugin.logger.info("Recovered invalid term start override: cleared admin.term_start_override.$key.")
                changed = true
                continue
            }
            validEntries[term] = instant
        }

        val normalized = normalizeTermStartOverrides(validEntries)
        val referenceTerm = maxOf(currentTerm, latestWinnerTerm ?: -1)
        val keepAnchor = if (referenceTerm >= 0) normalized.keys.filter { it <= referenceTerm }.maxOrNull() else null
        val keepTerms = normalized.keys.filterTo(linkedSetOf()) { term ->
            term == keepAnchor || term > referenceTerm
        }

        for ((term, instant) in normalized) {
            val rawValue = rawEntries[term.toString()]
            if (term !in keepTerms) {
                plugin.config.set("admin.term_start_override.$term", null)
                plugin.logger.info("Recovered obsolete term start override: cleared admin.term_start_override.$term.")
                changed = true
                continue
            }
            if (rawValue != instant.toString()) {
                plugin.config.set("admin.term_start_override.$term", instant.toString())
                plugin.logger.info("Recovered normalized term start override: rewrote admin.term_start_override.$term to ${instant}.")
                changed = true
            }
        }

        for (term in validEntries.keys) {
            if (term !in normalized.keys && plugin.config.contains("admin.term_start_override.$term")) {
                plugin.config.set("admin.term_start_override.$term", null)
                plugin.logger.info("Recovered invalid term start override ordering: cleared admin.term_start_override.$term.")
                changed = true
            }
        }

        return changed
    }

    private suspend fun recoverCurrentTermActivationIfNeeded(currentTerm: Int): Boolean {
        val winnerUuid = plugin.store.winner(currentTerm) ?: return false
        if (termActivationComplete(currentTerm) && !isMayorVacant(currentTerm) &&
            getElectionOverride(currentTerm) == null && getForcedMayor(currentTerm) == null
        ) {
            return false
        }

        val winnerName = plugin.store.winnerName(currentTerm)
            ?: plugin.playerIdentities.displayName(winnerUuid, winnerUuid.toString())
        plugin.logger.warning(
            "Recovered partial term activation for term=$currentTerm: winner exists but activation state was incomplete. " +
                "Re-applying safe term activation steps."
        )

        setMayorVacant(currentTerm, false)
        clearElectionOverride(currentTerm)
        clearForcedMayor(currentTerm)
        plugin.saveConfig()
        invalidateScheduleCache()

        completeTermActivation(
            termIndex = currentTerm,
            winnerUuid = winnerUuid,
            winnerName = winnerName,
            previousMayorUuid = if (currentTerm > 0) plugin.store.winner(currentTerm - 1) else null,
            allowBroadcast = false
        )
        return true
    }

    // -------------------------------------------------------------------------
    // Internals: election finalization
    // -------------------------------------------------------------------------

    /**
     * Finalize the election for [electionTerm], and start that term at [startNow].
     *
     * [currentTermAtCall] should usually be compute(startNow).first *before* any overrides are changed.
     * (We pass it in so forced schedule shifts don't confuse which "previous term" we are ending.)
     */
    
    
    /**
     * Wrapper around [finalizeElectionForTerm] that guarantees we never explode the server thread
     * if a perk command or store read misbehaves.
     */
    private suspend fun safeFinalizeElectionForTerm(
        electionTerm: Int,
        currentTermAtCall: Int,
        forcedTermStart: Instant?
    ): Boolean {
        return try {
            finalizeElectionForTerm(
                electionTerm = electionTerm,
                currentTermAtCall = currentTermAtCall,
                forcedTermStart = forcedTermStart
            )
            true
        } catch (t: kotlinx.coroutines.CancellationException) {
            throw t
        } catch (t: Exception) {
            plugin.logger.log(Level.SEVERE, "Failed to finalize election for term=$electionTerm", t)
            false
        }
    }

    internal data class ElectionPreview(
        val term: Int,
        val winner: CandidateEntry?,
        val forced: Boolean,
        val finalists: Set<UUID> = emptySet(),
        val runoffOpen: Boolean = false
    )

    internal fun previewTimeline(now: Instant, latest: Int?): Pair<Int, Int> =
        resolveTimeline(computeTimeline(now, persistPause = false), latest)

    internal suspend fun previewElection(now: Instant = Instant.now()): ElectionPreview? {
        val store = plugin.store
        val latest = withContext(Dispatchers.IO) { store.highestWinnerTermOrNull() }
        if (store !== plugin.store) return null
        val runoff = pendingRunoff()
        val (current, next) = previewTimeline(now, latest)
        val term = resolutionTerm(current, next, latest)
        val settings = plugin.settings
        val forced = getForcedMayor(term)
        val openRunoff = runoff?.isOpen(effectiveNow(now, persistPause = false)) == true
        val result = withContext(Dispatchers.IO) {
            selectWinner(term, store, settings, forced).copy(runoffOpen = openRunoff)
        }
        return result.takeIf { store === plugin.store && settings === plugin.settings }
    }

    private fun resolutionTerm(current: Int, next: Int, latest: Int?): Int {
        val unresolved = (plugin.settings.runoffEnabled || plugin.settings.consecutiveTermLimit > 0) &&
            current >= 0 && (latest == null || current > latest) && !isTerminalVacant(current) && !isMayorVacant(current)
        return pendingRunoff()?.term ?: if (unresolved) current else next
    }

    private fun selectWinner(
        electionTerm: Int,
        store: MayorStore,
        settings: Settings,
        forced: Pair<UUID, String>?,
        logDecision: ((String) -> Unit)? = null
    ): ElectionPreview {
        forced?.let { (id, name) ->
            val round = store.runoff(electionTerm)
            val finalist = round == null || (id in round.finalists && store.candidateEntry(electionTerm, id)?.status == CandidateStatus.ACTIVE)
            if (finalist && (settings.consecutiveTermLimit == 0 || !store.reachedTermLimit(electionTerm, id, settings.consecutiveTermLimit))) {
                return ElectionPreview(electionTerm, CandidateEntry(id, name, CandidateStatus.ACTIVE), forced = true)
            }
        }
        val seed = (electionTerm.toLong() * 1000003L) xor settings.firstTermStart.toEpochSecond()
        if (!settings.runoffEnabled && settings.consecutiveTermLimit == 0 && store.runoff(electionTerm) == null) {
            val incumbent = if (electionTerm > 0) store.winner(electionTerm - 1) else null
            return ElectionPreview(electionTerm, store.pickWinner(electionTerm, settings.tiePolicy, incumbent, seed, logDecision), forced = false)
        }
        val decision = store.decideElection(
            electionTerm, settings.tiePolicy, seed, settings.consecutiveTermLimit, settings.runoffEnabled, logDecision
        )
        return ElectionPreview(electionTerm, decision.winner, forced = false, finalists = decision.finalists)
    }

    private suspend fun openRunoff(term: Int, finalists: Set<UUID>) {
        val now = effectiveNow(Instant.now())
        val round = RunoffRound(term, now, now.plus(plugin.settings.runoffDuration), finalists)
        withContext(Dispatchers.IO) { plugin.store.startRunoff(round) }
        clearElectionOverride(term)
        clearForcedMayor(term)
        plugin.saveConfig()
        invalidateScheduleCache()
        publishLifecycle(ElectionExtendedEvent(term))
        if (plugin.settings.isBlocked(SystemGateOption.BROADCASTS)) return
        if (!plugin.config.getBoolean("election.broadcast.enabled", true)) return
        val names = plugin.store.candidates(term, includeRemoved = false)
            .filter { it.uuid in finalists }.map { rawPlayerName(it.lastKnownName) }.sorted()
        sendAnnouncement(
            "runoff", broadcastMode("election.broadcast.runoff.mode", BroadcastMode.CHAT), term + 1,
            extraPlaceholders = mapOf("finalists" to names.joinToString(", "))
        )
    }

    private suspend fun endPreviousTerm(term: Int, settled: Boolean) {
        if (!plugin.settings.isBlocked(SystemGateOption.PERKS)) {
            val runEnd = !settled || withContext(Dispatchers.IO) { plugin.store.claimPerkEnd(term) }
            if (runEnd) {
                try {
                    plugin.perks.clearPerks(term)
                } catch (failure: Exception) {
                    plugin.logger.log(Level.SEVERE, "Failed to clear perks for term=$term", failure)
                }
            } else {
                plugin.logger.warning("Interrupted perk cleanup for term=$term. Check external effects. End commands will not be replayed.")
                plugin.perks.rebuildActiveEffectsForTerm(term + 1)
            }
        }
        publishWinnerCustomPerksToPublic(term)
        withContext(Dispatchers.IO) { plugin.store.clearUnapprovedRequests(term) }
    }

    private suspend fun acknowledgeCleanup(term: Int) {
        if (term >= 0) withContext(Dispatchers.IO) { plugin.store.finishTermCleanup(term) }
    }

    private suspend fun finalizeElectionForTerm(
        electionTerm: Int,
        currentTermAtCall: Int,
        forcedTermStart: Instant?
    ) {
        val selection = selectWinner(electionTerm, plugin.store, plugin.settings, getForcedMayor(electionTerm)) {
            plugin.logger.info(it)
        }
        if (selection.finalists.isNotEmpty()) {
            openRunoff(electionTerm, selection.finalists)
            return
        }
        val runoff = plugin.store.runoff(electionTerm)
        val previousTerm = electionTerm - 1
        val previousMayorUuid = if (currentTermAtCall >= 0) plugin.store.winner(currentTermAtCall) else null

        val winnerEntry = selection.winner
        if (selection.forced && winnerEntry != null && runoff == null) {
            withContext(Dispatchers.IO) {
                plugin.store.setCandidate(electionTerm, winnerEntry.uuid, winnerEntry.lastKnownName)
            }
        }

        if (winnerEntry != null) {
            val committed = withContext(Dispatchers.IO) {
                val limit = plugin.settings.consecutiveTermLimit
                if (runoff == null && !plugin.settings.runoffEnabled && limit == 0) {
                    plugin.store.commitWinner(electionTerm, winnerEntry.uuid, winnerEntry.lastKnownName)
                    true
                } else {
                    plugin.store.commitElectionWinner(electionTerm, winnerEntry, limit, selection.forced)
                }
            }
            check(committed) { "Winner eligibility changed before the election was committed" }
        } else if (runoff != null) {
            val limit = plugin.settings.consecutiveTermLimit
            withContext(Dispatchers.IO) { plugin.store.settleVacantRunoff(electionTerm, limit) }
        }

        val settled = winnerEntry != null || runoff != null
        if (previousTerm >= 0 && (settled || previousTerm == currentTermAtCall)) {
            endPreviousTerm(previousTerm, settled)
        }

        if (winnerEntry == null) {
            val termHuman = electionTerm + 1
            val mode = broadcastMode()
            if (runoff != null) {
                applyVacantRunoff(runoff)
                acknowledgeCleanup(previousTerm)
                publishLifecycle(ElectionFinalizedEvent(electionTerm, ElectionFinalizedEvent.Outcome.VACANT))
                if (!plugin.settings.isBlocked(SystemGateOption.BROADCASTS) && plugin.config.getBoolean("election.broadcast.enabled", true)) {
                    sendAnnouncement("runoff_vacant", broadcastMode("election.broadcast.runoff.mode", BroadcastMode.CHAT), termHuman)
                }
                return
            }
            val chatLines = plugin.config.getStringList("election.broadcast.no_candidates.chat_lines").ifEmpty {
                plugin.config.getString("election.broadcast.no_candidates.chat")?.let { listOf(it) } ?: emptyList()
            }
            sendAnnouncement("no_candidates", mode, termHuman, chatLines)

            val now = Instant.now()
            val requestedStart = now.plus(plugin.settings.voteWindow)
            val resolvedStart = resolveTermStartOverride(electionTerm, requestedStart)
            if (resolvedStart == null) {
                plugin.logger.warning("Rejected reopen election after no candidates: no valid schedule slot remained.")
                setTerminalVacant(electionTerm, true)
                if (computeTimeline(now).first == electionTerm) {
                    setMayorVacant(electionTerm, true)
                }
                plugin.logger.warning(
                    "Marked admin.election_terminal_vacant.$electionTerm=true after no-candidate election could not reopen."
                )
            } else {
                if (resolvedStart.adjusted) {
                    plugin.logger.info(
                        "Adjusted reopened election schedule for term=$electionTerm " +
                            "from $requestedStart to ${resolvedStart.start}. ${resolvedStart.note.orEmpty()}".trim()
                    )
                }
                setTermStartOverride(electionTerm, resolvedStart.start)
                withContext(Dispatchers.IO) {
                    // Suppress the "election open" broadcast after an extension.
                    plugin.store.setElectionOpenAnnounced(electionTerm, true)
                }
            }

            clearElectionOverride(electionTerm)
            clearForcedMayor(electionTerm)
            plugin.saveConfig()
            invalidateScheduleCache()
            if (resolvedStart == null) {
                publishLifecycle(ElectionFinalizedEvent(electionTerm, ElectionFinalizedEvent.Outcome.VACANT))
            } else {
                publishLifecycle(ElectionExtendedEvent(electionTerm))
            }
            return
        }

        setTerminalVacant(electionTerm, false)
        setMayorVacant(electionTerm, false)

        // 4) Start the new term:
        // - If forcedTermStart is provided, we shift the schedule to that instant.
        // - Otherwise we DO NOT touch the schedule (prevents drift on normal ticks).
        if (forcedTermStart != null) {
            val resolvedStart = resolveTermStartOverride(electionTerm, forcedTermStart)
            if (resolvedStart == null) {
                plugin.logger.warning("Rejected forced term start for term=$electionTerm: no valid schedule slot remained.")
            } else {
                if (resolvedStart.adjusted) {
                    plugin.logger.info(
                        "Adjusted forced term start for term=$electionTerm " +
                            "from $forcedTermStart to ${resolvedStart.start}. ${resolvedStart.note.orEmpty()}".trim()
                    )
                }
                setTermStartOverride(electionTerm, resolvedStart.start)
                syncPauseForForcedStart(resolvedStart.start)
                if (electionTerm == 0 && currentTermAtCall < 0) {
                    val offset = plugin.settings.firstTermStart.offset
                    val newStartOdt = OffsetDateTime.ofInstant(resolvedStart.start, offset)
                    plugin.config.set("term.first_term_start", newStartOdt.toString())
                    plugin.reloadSettingsOnly()
                }
            }
        }

        clearElectionOverride(electionTerm)
        clearForcedMayor(electionTerm)
        plugin.saveConfig()
        invalidateScheduleCache()

        acknowledgeCleanup(previousTerm)
        publishLifecycle(ElectionFinalizedEvent(electionTerm, ElectionFinalizedEvent.Outcome.ELECTED))
        completeTermActivation(
            termIndex = electionTerm,
            winnerUuid = winnerEntry.uuid,
            winnerName = winnerEntry.lastKnownName,
            previousMayorUuid = previousMayorUuid,
            allowBroadcast = true
        )
    }

    private suspend fun completeTermActivation(
        termIndex: Int,
        winnerUuid: UUID,
        winnerName: String,
        previousMayorUuid: UUID?,
        allowBroadcast: Boolean
    ) {
        if (!plugin.settings.isBlocked(SystemGateOption.PERKS)) {
            try {
                // Recovery/reconciliation should restore state without replaying public perk announcements.
                val suppressSay = !allowBroadcast || (
                    plugin.config.getBoolean("election.broadcast.enabled", true) &&
                        broadcastMode() != BroadcastMode.TITLE
                    )
                plugin.perks.applyPerks(termIndex, suppressSayBroadcast = suppressSay)
            } catch (t: Throwable) {
                plugin.logger.log(Level.SEVERE, "Failed to apply perks for term $termIndex", t)
            }
        }

        if (allowBroadcast) {
            maybeBroadcastMayorElected(termIndex, winnerUuid, winnerName)
        }

        val refreshNpcAfterDisplayReward = {
            if (!plugin.settings.isBlocked(SystemGateOption.MAYOR_NPC) && plugin.hasMayorNpc()) {
                plugin.mayorNpc.forceUpdateMayorForTerm(termIndex)
            }
        }
        if (plugin.hasMayorUsernamePrefix()) {
            plugin.mayorUsernamePrefix.syncKnownMayor(winnerUuid, previousMayorUuid, refreshNpcAfterDisplayReward)
        } else {
            refreshNpcAfterDisplayReward()
        }

        withContext(Dispatchers.IO) {
            plugin.store.setMayorElectedAnnounced(termIndex, true)
        }

        if (plugin.hasShowcase()) {
            plugin.showcase.sync()
        }
    }

    /**
     * If the schedule is paused, pin the effective timeline to the forced start
     * so the new term is visible immediately (even while paused).
     */
    private fun syncPauseForForcedStart(forcedTermStart: Instant) {
        if (!plugin.settings.pauseEnabled || !plugin.settings.pauseOptions.contains(SystemGateOption.SCHEDULE)) return
        val now = Instant.now()
        val offsetMs = Duration.between(forcedTermStart, now).toMillis().coerceAtLeast(0)
        plugin.config.set("admin.pause.total_ms", offsetMs)
        plugin.config.set("admin.pause.started_at", now.toString())
    }

    // -------------------------------------------------------------------------
    // Admin config helpers
    // -------------------------------------------------------------------------

    private fun getElectionOverride(term: Int): String? =
        plugin.config.getString("admin.election_override.$term")?.uppercase()

    private fun clearElectionOverride(term: Int) {
        if (plugin.config.contains("admin.election_override.$term")) {
            plugin.config.set("admin.election_override.$term", null)
        }
    }

    private fun getForcedMayor(term: Int): Pair<UUID, String>? {
        val uuidStr = plugin.config.getString("admin.forced_mayor.$term.uuid") ?: return null
        val name = plugin.config.getString("admin.forced_mayor.$term.name") ?: "Unknown"
        val uuid = runCatching { UUID.fromString(uuidStr) }.getOrNull() ?: return null
        return uuid to name
    }

    private fun clearForcedMayor(term: Int) {
        if (plugin.config.contains("admin.forced_mayor.$term")) {
            plugin.config.set("admin.forced_mayor.$term", null)
        }
    }

    // -------------------------------------------------------------------------
    // Schedule overrides
    // -------------------------------------------------------------------------

    /**
     * Read "admin.term_start_override" section into a map.
     * Keys are term indices, values are Instants.
     */
    private fun termStartOverrides(): Map<Int, Instant> {
        val sec = plugin.config.getConfigurationSection("admin.term_start_override") ?: return emptyMap()
        val raw = mutableMapOf<Int, Instant>()
        for (k in sec.getKeys(false)) {
            val idx = k.toIntOrNull() ?: continue
            val rawValue = sec.getString(k) ?: continue
            val inst = runCatching { Instant.parse(rawValue) }.getOrNull() ?: continue
            raw[idx] = inst
        }
        return normalizeTermStartOverrides(raw)
    }

    private fun normalizeTermStartOverrides(raw: Map<Int, Instant>): Map<Int, Instant> {
        if (raw.isEmpty()) return emptyMap()

        val baseStart = plugin.settings.firstTermStart.toInstant()
        val accepted = linkedMapOf<Int, Instant>()
        raw[0]?.let { accepted[0] = it }

        raw.entries
            .filter { it.key > 0 }
            .sortedBy { it.key }
            .forEach { (termIndex, start) ->
                val previousTermStart = termStart(
                    termIndex = termIndex - 1,
                    overrides = accepted,
                    baseStart = accepted[0] ?: baseStart
                )
                if (start.isAfter(previousTermStart)) {
                    accepted[termIndex] = start
                }
            }

        return accepted
    }

    /**
     * Build sorted anchors: base (0, start0) + admin overrides (sorted).
     */
    private fun buildAnchors(): List<Pair<Int, Instant>> {
        val baseStart = plugin.settings.firstTermStart.toInstant()

        val overrides = termStartOverrides()
        val anchors = mutableListOf<Pair<Int, Instant>>()

        // base anchor is term 0, unless overridden directly
        anchors += (0 to (overrides[0] ?: baseStart))

        overrides.entries
            .filter { it.key != 0 }
            .sortedBy { it.key }
            .forEach { anchors += (it.key to it.value) }

        return anchors
    }

    /**
     * Compute the start instant for a term index using the most recent anchor <= termIndex.
     */
    private fun termStart(termIndex: Int): Instant {
        return termStart(
            termIndex = termIndex,
            overrides = termStartOverrides(),
            baseStart = plugin.settings.firstTermStart.toInstant()
        )
    }

    private fun termStart(termIndex: Int, overrides: Map<Int, Instant>, baseStart: Instant): Instant {
        if (termIndex <= 0) {
            val override0 = overrides[0]
            return override0 ?: baseStart
        }

        val termLen = cycleLength()

        // Pick the latest override <= termIndex (excluding 0 handled above)
        val best = overrides.keys.filter { it in 1..termIndex }.maxOrNull()
        if (best == null) {
            return baseStart.plus(termLen.multipliedBy(termIndex.toLong()))
        }

        val anchorStart = overrides[best]!!
        val deltaTerms = termIndex - best
        return anchorStart.plus(termLen.multipliedBy(deltaTerms.toLong()))
    }

    private fun cycleLength(): Duration {
        val base = plugin.settings.termLength
        return if (plugin.settings.electionAfterTermEnd) base.plus(plugin.settings.voteWindow) else base
    }

    /**
     * Validate a term start override so an admin can't accidentally create
     * a "time travel" timeline that breaks term math.
     *
     * Rules (intentionally simple and strict):
     * - Only allow overrides for the current term or future terms.
     * - New start must be AFTER the start of the previous term.
     */
    private fun validateTermStartOverride(termIndex: Int, newStart: Instant): String? {
        if (termIndex < 0) return "Invalid term index."

        val now = Instant.now()
        val (currentTerm, _) = compute(now)
        val overrides = termStartOverrides()

        // Don't allow rewriting history (it causes non-obvious state bugs).
        if (termIndex < currentTerm) {
            return "You can only change the current/upcoming term schedule (termIndex >= $currentTerm)."
        }

        if (termIndex > 0) {
            val prevStart = termStart(
                termIndex = termIndex - 1,
                overrides = overrides,
                baseStart = plugin.settings.firstTermStart.toInstant()
            )
            if (!newStart.isAfter(prevStart)) {
                return "Term start must be after the previous term start."
            }
        }

        return null
    }

    private fun resolveTermStartOverride(termIndex: Int, requestedStart: Instant): TermStartOverrideResolution? {
        val validation = validateTermStartOverride(termIndex, requestedStart)
        if (validation != null) return null

        val overrides = termStartOverrides()
        val nextOverride = overrides.entries
            .filter { it.key > termIndex }
            .minByOrNull { it.key }
            ?: return TermStartOverrideResolution(start = requestedStart, adjusted = false)

        val termsUntilNext = nextOverride.key - termIndex - 1
        val latestExclusiveStart = if (termsUntilNext <= 0) {
            nextOverride.value
        } else {
            nextOverride.value.minus(cycleLength().multipliedBy(termsUntilNext.toLong()))
        }

        if (requestedStart.isBefore(latestExclusiveStart)) {
            return TermStartOverrideResolution(start = requestedStart, adjusted = false)
        }

        val clampedStart = latestExclusiveStart.minusMillis(1)
        val previousStart = if (termIndex > 0) {
            termStart(
                termIndex = termIndex - 1,
                overrides = overrides,
                baseStart = plugin.settings.firstTermStart.toInstant()
            )
        } else {
            null
        }

        if (previousStart != null && !clampedStart.isAfter(previousStart)) {
            return null
        }

        return TermStartOverrideResolution(
            start = clampedStart,
            adjusted = true,
            note = "Clamped to stay before term ${nextOverride.key + 1}."
        )
    }

    private fun setTermStartOverride(termIndex: Int, start: Instant) {
        plugin.config.set("admin.term_start_override.$termIndex", start.toString())
    }

    private fun isMayorVacant(termIndex: Int): Boolean =
        plugin.config.getBoolean("admin.mayor_vacant.$termIndex", false)

    private fun setMayorVacant(termIndex: Int, value: Boolean) {
        if (value) {
            plugin.config.set("admin.mayor_vacant.$termIndex", true)
        } else if (plugin.config.contains("admin.mayor_vacant.$termIndex")) {
            plugin.config.set("admin.mayor_vacant.$termIndex", null)
        }
    }

    private fun isTerminalVacant(termIndex: Int): Boolean =
        plugin.config.getBoolean("admin.election_terminal_vacant.$termIndex", false)

    private fun setTerminalVacant(termIndex: Int, value: Boolean) {
        if (value) {
            plugin.config.set("admin.election_terminal_vacant.$termIndex", true)
        } else if (plugin.config.contains("admin.election_terminal_vacant.$termIndex")) {
            plugin.config.set("admin.election_terminal_vacant.$termIndex", null)
        }
    }

    private fun latestTerminalVacantTerm(): Int? {
        val section = plugin.config.getConfigurationSection("admin.election_terminal_vacant") ?: return null
        return section.getKeys(false)
            .mapNotNull { key ->
                key.toIntOrNull()
                    ?.takeIf { it >= 0 && plugin.config.getBoolean("admin.election_terminal_vacant.$key", false) }
            }
            .maxOrNull()
    }

    private suspend fun isTermResolved(termIndex: Int): Boolean {
        if (termIndex < 0) return false
        if (isTerminalVacant(termIndex)) return true
        return withContext(Dispatchers.IO) {
            plugin.store.winner(termIndex) != null
        }
    }

    private fun termActivationComplete(termIndex: Int): Boolean =
        plugin.store.mayorElectedAnnounced(termIndex)

    private fun latestPersistedWinnerTerm(): Int? =
        runCatching { plugin.store.highestWinnerTermOrNull() }.getOrNull()

    internal fun latestFinalizedElection(): Pair<Int, ElectionFinalizedEvent.Outcome>? {
        val winner = latestPersistedWinnerTerm()
        val vacant = latestTerminalVacantTerm()
        if (winner != null && (vacant == null || winner >= vacant)) {
            return winner to ElectionFinalizedEvent.Outcome.ELECTED
        }
        return vacant?.let { it to ElectionFinalizedEvent.Outcome.VACANT }
    }

    private suspend fun reconcileScheduleToLatestWinner(
        now: Instant,
        currentTerm: Int,
        latestWinnerTerm: Int,
        cleanedTerm: Int?
    ) {
        val rebased = alignScheduleToResolvedTerm(now, latestWinnerTerm)
        if (currentTerm != cleanedTerm) clearPerksForScheduleRecovery(currentTerm, latestWinnerTerm) {
            "Failed to clear perks while reconciling stale term state"
        }
        setMayorVacant(latestWinnerTerm, false)
        saveReconciledSchedule(latestWinnerTerm, rebased)
        if (cleanedTerm != null) acknowledgeCleanup(cleanedTerm)

        val winnerUuid = plugin.store.winner(latestWinnerTerm)
        if (winnerUuid != null) {
            val winnerName = plugin.store.winnerName(latestWinnerTerm)
                ?: plugin.playerIdentities.displayName(winnerUuid, winnerUuid.toString())
            val previousMayorUuid = if (latestWinnerTerm > 0) plugin.store.winner(latestWinnerTerm - 1) else null
            completeTermActivation(
                termIndex = latestWinnerTerm,
                winnerUuid = winnerUuid,
                winnerName = winnerName,
                previousMayorUuid = previousMayorUuid,
                allowBroadcast = false
            )
        }

        plugin.logger.warning(
            "Detected stale schedule state: computed currentTerm=$currentTerm but winner already exists for term=$latestWinnerTerm. " +
                "Fast-forwarded schedule to the latest persisted winner" +
                if (rebased) " by rebasing the schedule anchor." else "."
        )
    }

    private fun reconcileScheduleToTerminalVacant(
        now: Instant,
        currentTerm: Int,
        terminalTerm: Int
    ) {
        val rebased = alignScheduleToResolvedTerm(now, terminalTerm)
        clearPerksForScheduleRecovery(currentTerm, terminalTerm) {
            "Failed to clear perks while reconciling terminal vacant term state"
        }
        saveReconciledSchedule(terminalTerm, rebased)

        plugin.logger.warning(
            "Detected stale schedule state: computed currentTerm=$currentTerm but terminal vacant state exists for term=$terminalTerm. " +
                "Fast-forwarded schedule to the terminal vacant term" +
                if (rebased) " by rebasing the schedule anchor." else "."
        )
    }

    private fun applyVacantRunoff(round: RunoffRound) {
        setTerminalVacant(round.term, true)
        setMayorVacant(round.term, true)
        val rebased = alignScheduleToResolvedTerm(round.closesAt, round.term, round.closesAt)
        saveReconciledSchedule(round.term, rebased)
    }

    private fun alignScheduleToResolvedTerm(
        now: Instant,
        resolvedTerm: Int,
        requestedStart: Instant = effectiveNow(now).minusMillis(1)
    ): Boolean {
        val resolvedStart = resolveTermStartOverride(resolvedTerm, requestedStart)
        val appliedStart = resolvedStart?.start ?: requestedStart
        val rebased = if (resolvedStart != null) {
            setTermStartOverride(resolvedTerm, resolvedStart.start)
            false
        } else {
            rebaseScheduleToCurrentTerm(resolvedTerm, requestedStart)
            true
        }

        if (plugin.settings.pauseEnabled && plugin.settings.pauseOptions.contains(SystemGateOption.SCHEDULE)) {
            syncPauseForForcedStart(appliedStart)
        }
        return rebased
    }

    private inline fun clearPerksForScheduleRecovery(currentTerm: Int, resolvedTerm: Int, failureMessage: () -> String) {
        if (currentTerm >= 0 && currentTerm != resolvedTerm && !plugin.settings.isBlocked(SystemGateOption.PERKS)) {
            try {
                plugin.perks.clearPerks(currentTerm)
            } catch (t: Throwable) {
                plugin.logger.log(Level.SEVERE, failureMessage(), t)
            }
        }
    }

    private fun saveReconciledSchedule(resolvedTerm: Int, rebased: Boolean) {
        clearElectionOverride(resolvedTerm)
        clearForcedMayor(resolvedTerm)
        plugin.saveConfig()
        invalidateScheduleCache()
        if (rebased) {
            plugin.reloadSettingsOnly()
        }
    }

    private fun rebaseScheduleToCurrentTerm(termIndex: Int, requestedStart: Instant) {
        val cycle = cycleLength()
        val baseStart = requestedStart.minus(cycle.multipliedBy(termIndex.toLong()))
        val offset = plugin.settings.firstTermStart.offset
        val newStartOdt = OffsetDateTime.ofInstant(baseStart, offset)
        plugin.config.set("admin.term_start_override", null)
        plugin.config.set("term.first_term_start", newStartOdt.toString())
        invalidateScheduleCache()
    }

    private suspend fun forceStartElectionNowInternal(now: Instant, electionTerm: Int): Boolean {
        // Set term start so electionOpen == now (because electionOpen = termStart - voteWindow).
        val wasPreTerm = compute(now).first < 0
        val requestedStart = now.plus(plugin.settings.voteWindow)
        val resolvedStart = resolveTermStartOverride(electionTerm, requestedStart)
        if (resolvedStart == null) {
            plugin.logger.warning("Rejected forceStartElectionNow: no valid schedule slot remained.")
            return false
        }
        if (resolvedStart.adjusted) {
            plugin.logger.info(
                "Adjusted forceStartElectionNow for term=$electionTerm " +
                    "from $requestedStart to ${resolvedStart.start}. ${resolvedStart.note.orEmpty()}".trim()
            )
        }
        setTermStartOverride(electionTerm, resolvedStart.start)

        // Clear hard overrides to avoid confusing UI.
        clearElectionOverride(electionTerm)

        // If we just force-started the very first election, keep the base schedule
        // aligned with the new start so menus/seeded tie-breaks stay consistent.
        val shouldUpdateFirstStart = electionTerm == 0 && wasPreTerm
        if (shouldUpdateFirstStart) {
            val offset = plugin.settings.firstTermStart.offset
            val newStartOdt = OffsetDateTime.ofInstant(resolvedStart.start, offset)
            plugin.config.set("term.first_term_start", newStartOdt.toString())
        }

        plugin.saveConfig()
        invalidateScheduleCache()
        if (shouldUpdateFirstStart) {
            plugin.reloadSettingsOnly()
        }

        // Make sure the live state reflects the change immediately.
        // (no-op most of the time, but makes admin actions feel instant)
        tickInternal()
        return true
    }

    // -------------------------------------------------------------------------
    // Custom perk publishing
    // -------------------------------------------------------------------------

    private fun ensurePublicPerksSectionExists() {
        val base = "perks.sections.public_perks"
        if (!plugin.config.contains(base)) {
            plugin.config.set("$base.enabled", true)
            plugin.config.set("$base.display_name", "<gradient:#56ab2f:#a8e063>🌿 Public Perks</gradient>")
            plugin.config.set("$base.icon", "EMERALD")
            plugin.config.createSection("$base.perks")
        } else if (!plugin.config.contains("$base.perks")) {
            plugin.config.createSection("$base.perks")
        }
    }

    private suspend fun publishWinnerCustomPerksToPublic(endedTerm: Int) {
        val snapshot = withContext(Dispatchers.IO) {
            val winnerUuid = plugin.store.winner(endedTerm) ?: return@withContext null

            val chosen = plugin.store.chosenPerks(endedTerm, winnerUuid)
            val customIds = chosen.asSequence()
                .filter { it.startsWith("custom:", ignoreCase = true) }
                .mapNotNull { it.substringAfter(':').toIntOrNull() }
                .toSet()

            if (customIds.isEmpty()) return@withContext null

            val requests = plugin.store.listRequestsForCandidate(endedTerm, winnerUuid, RequestStatus.APPROVED)
                .filter { it.id in customIds }

            if (requests.isEmpty()) return@withContext null
            WinnerCustomPerksSnapshot(winnerUuid, requests)
        } ?: return

        ensurePublicPerksSectionExists()

        val winnerUuid = snapshot.winnerUuid
        val requests = snapshot.requests
        val winnerName = plugin.playerIdentities.displayName(winnerUuid)
        val base = "perks.sections.public_perks.perks"

        for (req in requests) {
            // Unique, deterministic key to avoid collisions
            val key = "public_custom_t${endedTerm + 1}_${req.id}"

            val perkBase = "$base.$key"
            if (plugin.config.contains(perkBase)) continue

            val safeTitle = mmSafe(req.title)
            val safeDesc = mmSafe(req.description)

            plugin.config.set("$perkBase.enabled", true)
            plugin.config.set("$perkBase.display_name", "<aqua>$safeTitle</aqua>")
            plugin.config.set(
                "$perkBase.lore",
                listOf(
                    "<gray>Community perk (winner custom).</gray>",
                    "<gray>Originally proposed by:</gray> <white>$winnerName</white>",
                    "<dark_gray>$safeDesc</dark_gray>",
                    "<gray>From term #${endedTerm + 1}</gray>"
                )
            )
            plugin.config.set("$perkBase.on_start", req.onStart)
            plugin.config.set("$perkBase.on_end", req.onEnd)

            // Optional metadata (harmless, but nice for debugging)
            plugin.config.set("$perkBase.source_term", endedTerm)
            plugin.config.set("$perkBase.source_request_id", req.id)
            plugin.config.set("$perkBase.source_candidate", winnerUuid.toString())
        }

        plugin.saveConfig()
        withContext(Dispatchers.IO) {
            plugin.store.removeRequests(endedTerm, requests.map { it.id }.toSet())
        }
    }

    private data class WinnerCustomPerksSnapshot(
        val winnerUuid: UUID,
        val requests: List<CustomPerkRequest>
    )
}

/**
 * Joins perk display names into one broadcast line. The plain-text round trip drops the names' own
 * MiniMessage escapes, so the text is escaped again before the broadcast parses the line.
 */
internal fun perkSummaryLine(displayNames: List<String>): String? {
    val plainSerializer = PlainTextComponentSerializer.plainText()
    val names = displayNames
        .map { plainSerializer.serialize(MayorBroadcasts.deserialize(it)).trim() }
        .filter { it.isNotBlank() }
        .map { MiniMessageSafety.escapeUntrustedPlayerText(it) }
    if (names.isEmpty()) return null
    return "<gray>Perks:</gray> <yellow>${names.joinToString(", ")}"
}
