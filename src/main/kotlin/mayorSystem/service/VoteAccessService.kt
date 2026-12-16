package mayorSystem.service

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mayorSystem.MayorPlugin
import mayorSystem.config.SystemGateOption
import mayorSystem.data.CandidateEntry
import mayorSystem.data.CandidateStatus
import mayorSystem.domain.election.BallotReceipt
import mayorSystem.security.Perms
import org.bukkit.entity.Player
import java.time.Instant
import java.util.UUID

class VoteAccessService(private val plugin: MayorPlugin) {

    data class Denial(
        val messageKey: String,
        val placeholders: Map<String, String> = emptyMap()
    )

    internal data class BallotResult(val receipt: BallotReceipt? = null, val denial: String? = null)

    fun currentElectionTerm(now: Instant = Instant.now()): Int =
        plugin.termService.computeCached(now).second

    fun isElectionOpen(now: Instant, term: Int): Boolean = plugin.termService.isElectionOpen(now, term)

    fun voteAccessDenial(term: Int, voter: UUID, now: Instant = Instant.now()): Denial? {
        if (!isElectionOpen(now, term)) return Denial("public.vote_closed")
        if (!plugin.settings.allowVoteChange && currentChoice(term, voter) != null) return Denial("public.vote_already")
        return null
    }

    internal fun applicationRuleDenial(term: Int, candidate: UUID): String? = when {
        plugin.store.runoff(term) != null -> "public.apply_runoff_closed"
        reachedTermLimit(term, candidate) -> "public.apply_term_limit"
        else -> null
    }

    private fun reachedTermLimit(term: Int, candidate: UUID): Boolean =
        plugin.settings.consecutiveTermLimit > 0 &&
            plugin.store.reachedTermLimit(term, candidate, plugin.settings.consecutiveTermLimit)

    internal fun currentChoice(term: Int, voter: UUID): UUID? =
        if (plugin.store.runoff(term) != null) plugin.store.roundChoice(term, voter, runoff = true)
        else plugin.store.votedFor(term, voter)

    internal fun roundCandidates(term: Int): List<CandidateEntry> {
        val round = plugin.store.runoff(term)
        return plugin.store.candidates(term, includeRemoved = false).filter {
            (round == null || it.uuid in round.finalists) && !reachedTermLimit(term, it.uuid)
        }
    }

    fun findCandidateByName(term: Int, candidateName: String): CandidateEntry? =
        roundCandidates(term).firstOrNull { it.lastKnownName.equals(candidateName, ignoreCase = true) }

    fun availableCandidateNames(term: Int): List<String> =
        roundCandidates(term).filter { it.status == CandidateStatus.ACTIVE }.map { it.lastKnownName }

    fun activeCandidate(term: Int, candidateId: UUID): CandidateEntry? {
        val round = plugin.store.runoff(term)
        if (round != null && candidateId !in round.finalists || reachedTermLimit(term, candidateId)) return null
        return plugin.store.candidateEntry(term, candidateId)?.takeIf { it.status == CandidateStatus.ACTIVE }
    }

    internal suspend fun castBallot(player: Player, term: Int, candidate: UUID, runoff: Boolean): BallotResult =
        plugin.termService.withElectionWrite {
            val settings = plugin.settings
            val store = plugin.store
            if (!player.isOnline || !player.hasPermission(Perms.VOTE)) return@withElectionWrite BallotResult(denial = "errors.no_permission")
            if ((!settings.publicEnabled && !Perms.isAdmin(player)) || settings.isBlocked(SystemGateOption.ACTIONS)) {
                return@withElectionWrite BallotResult(denial = "public.vote_not_allowed")
            }
            val now = Instant.now()
            if (currentElectionTerm(now) != term || runoff != (store.runoff(term) != null)) {
                return@withElectionWrite BallotResult(denial = "public.vote_term_changed")
            }
            val voter = player.uniqueId
            voteAccessDenial(term, voter, now)?.let { return@withElectionWrite BallotResult(denial = it.messageKey) }
            val receipt = withContext(Dispatchers.IO) {
                store.castBallot(term, voter, candidate, runoff, settings.allowVoteChange, settings.consecutiveTermLimit)
            }
            if (receipt == null) BallotResult(denial = "public.vote_candidate_ineligible") else BallotResult(receipt)
        }

    internal suspend fun endorse(player: Player, term: Int, candidate: UUID): ActionResult =
        plugin.termService.withElectionWrite {
            val settings = plugin.settings
            val store = plugin.store
            if (!player.isOnline || !player.hasPermission(Perms.VOTE)) return@withElectionWrite ActionResult.Rejected("errors.no_permission")
            if (!settings.endorsementsEnabled || (!settings.publicEnabled && !Perms.isAdmin(player)) ||
                settings.isBlocked(SystemGateOption.ACTIONS)) {
                return@withElectionWrite ActionResult.Rejected("public.endorse_disabled")
            }
            val now = Instant.now()
            if (currentElectionTerm(now) != term || !isElectionOpen(now, term) || store.runoff(term) != null) {
                return@withElectionWrite ActionResult.Rejected("public.endorse_closed")
            }
            val entry = activeCandidate(term, candidate)
                ?: return@withElectionWrite ActionResult.Rejected("public.vote_candidate_ineligible")
            val endorser = player.uniqueId
            if (endorser == candidate) return@withElectionWrite ActionResult.Rejected("public.endorse_self")
            val saved = withContext(Dispatchers.IO) { store.endorse(term, endorser, candidate, settings.consecutiveTermLimit) }
            if (!saved) ActionResult.Rejected("public.vote_candidate_ineligible")
            else ActionResult.Success("public.endorse_saved", mapOf("name" to entry.lastKnownName))
        }
}
