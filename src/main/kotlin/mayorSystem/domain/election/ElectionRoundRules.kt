package mayorSystem.domain.election

import mayorSystem.data.CandidateEntry
import java.time.Instant
import java.util.UUID

data class RunoffRound(
    val term: Int,
    val opensAt: Instant,
    val closesAt: Instant,
    val finalists: Set<UUID>
) {
    init {
        require(term >= 0 && opensAt < closesAt && finalists.size >= 2)
    }

    fun isOpen(now: Instant): Boolean = now >= opensAt && now < closesAt
}

data class ElectionDecision(val winner: CandidateEntry? = null, val finalists: Set<UUID> = emptySet())

data class BallotReceipt(val candidate: CandidateEntry, val previous: UUID?)

internal fun reachedConsecutiveTermLimit(term: Int, candidate: UUID, limit: Int, winnerAt: (Int) -> UUID?): Boolean {
    if (limit <= 0 || term < limit) return false
    for (prior in (term - 1) downTo (term - limit)) {
        if (winnerAt(prior) != candidate) return false
    }
    return true
}

internal fun electionLeaders(eligible: List<CandidateEntry>, counts: Map<UUID, Int>): List<CandidateEntry> {
    val highest = eligible.maxOfOrNull { counts[it.uuid] ?: 0 } ?: return emptyList()
    if (highest <= 0) return eligible
    return eligible.filter { (counts[it.uuid] ?: 0) == highest }
}
