package mayorSystem.monitoring

import mayorSystem.MayorPlugin
import mayorSystem.config.Settings
import mayorSystem.config.SystemGateOption
import mayorSystem.data.CandidateStatus
import mayorSystem.domain.election.CandidateEligibilityInput
import mayorSystem.domain.election.CandidateEligibilityPolicy
import mayorSystem.domain.election.CandidateEligibilityResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mayorSystem.data.MayorStore
import mayorSystem.data.RequestStatus
import java.util.UUID
import mayorSystem.rewards.DisplayRewardPlanner
import mayorSystem.rewards.TagRewardSettings
import mayorSystem.rewards.TrackedDisplayReward
import mayorSystem.security.Perms
import org.bukkit.Statistic
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import java.time.Instant
import java.time.ZoneOffset

internal class PlayerEligibilityDoctor(private val plugin: MayorPlugin) {
    data class Line(val key: String, val placeholders: Map<String, String> = emptyMap())

    private val candidatePolicy = CandidateEligibilityPolicy()

    private data class Access(val vote: Boolean, val apply: Boolean, val rewards: Boolean)

    private fun access(sender: CommandSender, settings: Settings): Access {
        val reward = settings.displayReward
        return Access(
            !settings.anonymousVoting && sender.hasPermission(Perms.ADMIN_AUDIT_VIEW),
            sender.hasPermission(Perms.ADMIN_CANDIDATES_APPLYBAN),
            sender.hasPermission(reward.adminViewPermission) || sender.hasPermission(reward.adminEditPermission) ||
                sender.hasPermission(Perms.ADMIN_SETTINGS_EDIT)
        )
    }

    suspend fun inspect(sender: CommandSender, player: Player, now: Instant = Instant.now()): List<Line>? {
        val store = plugin.store
        val settings = plugin.settings
        val id = player.uniqueId
        val latest = withContext(Dispatchers.IO) { store.highestWinnerTermOrNull() }
        if (plugin.store !== store || plugin.settings !== settings || !player.isOnline) return null
        val (currentTerm, electionTerm) = plugin.termService.previewTimeline(now, latest)
        val access = access(sender, settings)
        val runoff = store.runoff(electionTerm)
        val actionBlock = when {
            settings.isDisabled(SystemGateOption.ACTIONS) -> "disabled"
            !settings.publicEnabled && !Perms.isAdmin(player) -> "public_closed"
            settings.isPaused(SystemGateOption.ACTIONS) -> "paused"
            !plugin.termService.isElectionOpen(now, electionTerm, persistPause = false) -> "closed"
            else -> null
        }

        val vote = when {
            !player.hasPermission(Perms.VOTE) -> Line("vote.permission")
            actionBlock != null -> Line("vote.$actionBlock")
            !access.vote -> Line("vote.restricted")
            else -> withContext(Dispatchers.IO) {
                checkVoting(store, id, electionTerm, settings.allowVoteChange, runoff != null, settings.consecutiveTermLimit)
            }
        }
        val apply = when {
            !player.hasPermission(Perms.APPLY) -> Line("apply.permission")
            actionBlock != null -> Line("apply.$actionBlock")
            !access.apply -> Line("apply.restricted")
            runoff != null -> Line("apply.runoff_closed")
            settings.consecutiveTermLimit > 0 && store.reachedTermLimit(electionTerm, id, settings.consecutiveTermLimit) -> Line("apply.term_limit")
            else -> checkApplication(player, electionTerm, settings, now, store)
        }
        val isMayor = access.rewards && currentTerm >= 0 && withContext(Dispatchers.IO) { store.winner(currentTerm) == id }
        if (plugin.store !== store || plugin.settings !== settings || !player.isOnline || !plugin.isReady()) return null
        if (access != access(sender, settings)) return null
        return listOf(
            Line("header", mapOf("name" to player.name, "term" to (electionTerm + 1).toString())),
            vote,
            apply
        ) + checkRewards(player, settings, access.rewards, isMayor)
    }

    private fun checkVoting(store: MayorStore, id: UUID, term: Int, allowChange: Boolean, runoff: Boolean, limit: Int): Line {
        val currentChoice = if (runoff) {
            store.roundChoice(term, id, runoff = true)
        } else {
            if (!allowChange && store.hasVoted(term, id)) return Line("vote.already_voted")
            if (allowChange) store.votedFor(term, id) else null
        }
        if (!allowChange && currentChoice != null) return Line("vote.already_voted")
        val available = if (runoff || limit > 0) {
            plugin.voteAccess.roundCandidates(term).any { it.status == CandidateStatus.ACTIVE && it.uuid != currentChoice }
        } else {
            store.hasActiveCandidate(term, currentChoice)
        }
        return if (available) {
            Line("vote.eligible")
        } else if (currentChoice != null) {
            Line("vote.no_other_candidates")
        } else {
            Line("vote.no_candidates")
        }
    }

    private suspend fun checkApplication(
        player: Player, term: Int, settings: Settings, now: Instant, store: MayorStore
    ): Line {
        val id = player.uniqueId
        val playTicks = player.getStatistic(Statistic.PLAY_ONE_MINUTE)
        val timestamp = now.atOffset(ZoneOffset.UTC)
        val result = withContext(Dispatchers.IO) {
            val candidate = store.candidateEntry(term, id)
            candidatePolicy.evaluate(
                CandidateEligibilityInput(
                    candidateId = id,
                    existingCandidate = candidate,
                    applyBan = store.peekActiveApplyBan(id, timestamp),
                    candidateSteppedDown = candidate?.status == CandidateStatus.REMOVED &&
                        settings.stepdownAllowReapply && store.candidateSteppedDown(term, id),
                    stepdownAllowReapply = settings.stepdownAllowReapply,
                    playTicks = playTicks,
                    requiredPlaytimeMinutes = settings.applyPlaytimeMinutes,
                    now = timestamp
                )
            )
        }
        return when (result) {
            CandidateEligibilityResult.AlreadyCandidate -> Line("apply.already_candidate")
            CandidateEligibilityResult.RemovedCandidate -> Line("apply.removed")
            CandidateEligibilityResult.PermanentlyBanned -> Line("apply.permanent_ban")
            CandidateEligibilityResult.MalformedApplyBan -> Line("apply.invalid_ban")
            is CandidateEligibilityResult.TemporarilyBanned ->
                Line("apply.temporary_ban", mapOf("minutes" to result.remainingMinutes.toString()))
            is CandidateEligibilityResult.InsufficientPlaytime ->
                Line("apply.playtime", mapOf("minutes" to result.requiredMinutes.toString()))
            CandidateEligibilityResult.Allowed -> checkApplicationRequirements(player, term, settings, store)
        }
    }

    private suspend fun checkApplicationRequirements(player: Player, term: Int, settings: Settings, store: MayorStore): Line {
        if (!player.isOnline || store !== plugin.store) return Line("apply.restricted")
        if (plugin.applyFlow.isPendingReview(player.uniqueId, term)) return Line("apply.pending_review")
        if (settings.applyCost > 0.0) {
            if (!plugin.economy.isAvailable()) return Line("apply.economy_unavailable")
            if (!plugin.economy.has(player, settings.applyCost)) return Line("apply.insufficient_funds")
        }
        val perks = settings.perksAllowed(term)
        val id = player.uniqueId
        val approved = if (perks == 0) 0 else withContext(Dispatchers.IO) {
            store.listRequestsForCandidate(term, id, RequestStatus.APPROVED).size
        }
        if (!plugin.perks.canSelectPerks(perks, approved)) return Line("apply.insufficient_perks")
        return if (perks > 0) Line("apply.eligible_with_perks", mapOf("perks" to perks.toString()))
        else Line("apply.eligible")
    }

    private fun checkRewards(player: Player, settings: Settings, canView: Boolean, isMayor: Boolean): List<Line> {
        val reward = settings.displayReward
        if (!canView) return listOf(Line("reward.restricted"))
        val id = player.uniqueId
        if (!isMayor) return listOf(Line("reward.not_mayor"))
        if (!reward.enabled) return listOf(Line("reward.disabled"))
        if (!plugin.hasMayorUsernamePrefix() || !plugin.permissionGroups.available) {
            return listOf(Line("reward.luckperms_unavailable"))
        }
        val mode = plugin.mayorUsernamePrefix.displayRewardModeForOnline(id)
            ?: return listOf(Line("reward.profile_unavailable"))
        val plan = DisplayRewardPlanner.forMayor(mode, reward, TrackedDisplayReward())

        return buildList {
            if (mode.includesRank()) {
                val group = plan.applyRankGroup
                add(when {
                    !reward.rank.enabled -> Line("reward.rank_disabled")
                    group == null -> Line("reward.rank_invalid")
                    !reward.rank.autoCreateGroup && !plugin.permissionGroups.groupExists(group) -> Line("reward.rank_missing")
                    else -> Line("reward.rank_eligible")
                })
            }
            if (mode.includesTag()) {
                add(checkTagReward(plan.applyTagId, reward.tag))
            }
        }
    }

    private fun checkTagReward(tagId: String?, settings: TagRewardSettings): Line {
        if (!settings.enabled) return Line("reward.tag_disabled")
        if (tagId == null) return Line("reward.tag_invalid")
        val deluxeTags = plugin.mayorUsernamePrefix.deluxeTags
        val capabilities = deluxeTags.capabilities()
        if (!capabilities.apiAvailable || !capabilities.canCheckTags) return Line("reward.tag_unavailable")
        if (!deluxeTags.hasTag(tagId) && !(settings.autoCreateIfSupported && capabilities.canCreateTags && deluxeTags.canAttemptCreation(tagId))) {
            return Line("reward.tag_missing")
        }
        if (settings.selectWhenApplied && !capabilities.canSelectTags) return Line("reward.tag_selection_unavailable")
        return Line("reward.tag_eligible")
    }
}
