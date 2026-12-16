package mayorSystem.data.store

import mayorSystem.data.ApplyBan
import mayorSystem.data.CandidateEntry
import mayorSystem.data.CandidateStatus
import mayorSystem.data.CustomPerkRequest
import mayorSystem.data.RequestStatus
import mayorSystem.config.TiePolicy
import mayorSystem.domain.election.BallotReceipt
import mayorSystem.domain.election.ElectionDecision
import mayorSystem.domain.election.RunoffRound
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

enum class RegistrationMode { NEW, REAPPLY, FORCE }

class RegistrationUncertain(cause: Throwable) : IllegalStateException("Registration needs verification", cause)

interface StoreBackend {
    val id: String
    val healthy: Boolean
    fun writeStats(): StoreWriteStats

    fun hasEverBeenMayor(uuid: UUID): Boolean

    fun winner(termIndex: Int): UUID?
    fun winnerName(termIndex: Int): String?
    fun highestWinnerTermOrNull(): Int?
    fun pastElections(beforeTerm: Int, vacantTerms: Set<Int>): List<PastElection>
    fun setWinner(termIndex: Int, uuid: UUID, lastKnownName: String)
    fun commitWinner(termIndex: Int, uuid: UUID, lastKnownName: String)
    fun commitElectionWinner(term: Int, winner: CandidateEntry, limit: Int, forced: Boolean): Boolean
    fun clearWinner(termIndex: Int)

    fun electionOpenAnnounced(termIndex: Int): Boolean
    fun setElectionOpenAnnounced(termIndex: Int, value: Boolean)
    fun mayorElectedAnnounced(termIndex: Int): Boolean
    fun setMayorElectedAnnounced(termIndex: Int, value: Boolean)

    fun candidates(termIndex: Int, includeRemoved: Boolean): List<CandidateEntry>
    fun hasActiveCandidate(termIndex: Int, excluding: UUID?): Boolean
    fun isCandidate(termIndex: Int, uuid: UUID): Boolean
    fun setCandidate(termIndex: Int, uuid: UUID, name: String)
    fun registerCandidate(term: Int, uuid: UUID, name: String, perks: Set<String>, mode: RegistrationMode, termLimit: Int = 0)
    fun reachedTermLimit(term: Int, candidate: UUID, limit: Int): Boolean
    fun runoff(term: Int): RunoffRound?
    fun latestVacantRunoff(): RunoffRound?
    fun pendingRunoff(afterTerm: Int): RunoffRound?
    fun startRunoff(round: RunoffRound)
    fun settleVacantRunoff(term: Int, limit: Int = 0)
    fun pendingCleanupTerm(): Int?
    fun claimPerkEnd(term: Int): Boolean
    fun finishTermCleanup(term: Int)
    fun displayedVoteCounts(term: Int): Map<UUID, Int>
    fun roundChoice(term: Int, voter: UUID, runoff: Boolean): UUID?
    fun castBallot(term: Int, voter: UUID, candidate: UUID, runoff: Boolean, allowChange: Boolean, limit: Int): BallotReceipt?
    fun endorse(term: Int, endorser: UUID, candidate: UUID, limit: Int): Boolean
    fun endorsementCount(term: Int, candidate: UUID): Int
    fun decideElection(
        term: Int, tiePolicy: TiePolicy, seed: Long, limit: Int, offerRunoff: Boolean, logDecision: ((String) -> Unit)?
    ): ElectionDecision

    fun candidateBio(termIndex: Int, candidate: UUID): String
    fun setCandidateBio(termIndex: Int, candidate: UUID, bio: String)
    fun candidateAppliedAt(termIndex: Int, candidate: UUID): Instant?
    fun setCandidateStatus(termIndex: Int, uuid: UUID, status: CandidateStatus)
    fun setCandidateStepdown(termIndex: Int, uuid: UUID)
    fun candidateSteppedDown(termIndex: Int, uuid: UUID): Boolean
    fun isPerksLocked(termIndex: Int, candidate: UUID): Boolean
    fun setPerksLocked(termIndex: Int, candidate: UUID, locked: Boolean)

    fun hasVoted(termIndex: Int, voter: UUID): Boolean
    fun votedFor(termIndex: Int, voter: UUID): UUID?
    fun vote(termIndex: Int, voter: UUID, candidate: UUID)
    fun realVoteCounts(termIndex: Int): Map<UUID, Int>
    fun fakeVoteAdjustments(termIndex: Int): Map<UUID, Int>
    fun fakeVoteAdjustment(termIndex: Int, candidate: UUID): Int
    fun setFakeVoteAdjustment(termIndex: Int, candidate: UUID, amount: Int)
    fun voteCounts(termIndex: Int): Map<UUID, Int>

    fun pickWinner(
        termIndex: Int,
        tiePolicy: TiePolicy,
        incumbent: UUID? = null,
        seededRngSeed: Long = termIndex.toLong(),
        logDecision: ((String) -> Unit)? = null
    ): CandidateEntry?

    fun topCandidates(term: Int, limit: Int = 3, includeRemoved: Boolean = false): List<Pair<CandidateEntry, Int>>

    fun chosenPerks(termIndex: Int, candidate: UUID): Set<String>
    fun setChosenPerks(termIndex: Int, candidate: UUID, perks: Set<String>)

    fun addRequest(termIndex: Int, candidate: UUID, title: String, description: String): Int
    fun addRequestIfUnderLimit(termIndex: Int, candidate: UUID, title: String, description: String, limit: Int): Int?
    fun listRequests(termIndex: Int, status: RequestStatus? = null): List<CustomPerkRequest>
    fun requestById(termIndex: Int, requestId: Int): CustomPerkRequest?
    fun listRequestsForCandidate(termIndex: Int, candidate: UUID, status: RequestStatus? = null): List<CustomPerkRequest>
    fun setRequestStatus(termIndex: Int, requestId: Int, status: RequestStatus)
    fun setRequestCommands(termIndex: Int, requestId: Int, onStart: List<String>, onEnd: List<String>)
    fun requestCountForCandidate(term: Int, candidate: UUID): Int
    fun removeRequests(termIndex: Int, requestIds: Set<Int>)
    fun clearRequests(termIndex: Int)
    fun clearUnapprovedRequests(termIndex: Int)

    fun activeApplyBan(uuid: UUID): ApplyBan?
    fun peekActiveApplyBan(uuid: UUID, now: OffsetDateTime): ApplyBan?
    fun setApplyBanPermanent(uuid: UUID, lastKnownName: String)
    fun setApplyBanTemp(uuid: UUID, lastKnownName: String, until: OffsetDateTime)
    fun clearApplyBan(uuid: UUID)
    fun listApplyBans(): List<ApplyBan>

    fun candidateEntry(termIndex: Int, uuid: UUID): CandidateEntry?

    /** Wipe all term-scoped election data (winners, candidates, votes, requests, flags). */
    fun resetTermData()

    fun shutdown()
}
interface WarmupStore {
    fun load()
}

