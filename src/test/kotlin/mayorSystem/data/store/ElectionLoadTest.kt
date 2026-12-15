package mayorSystem.data.store

import io.mockk.every
import io.mockk.mockk
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import mayorSystem.MayorPlugin
import mayorSystem.config.TiePolicy
import mayorSystem.data.CandidateEntry
import mayorSystem.data.CandidateStatus
import org.bukkit.configuration.file.YamlConfiguration

class ElectionLoadTest {
    @Test
    fun `synthetic election preserves tallies ranking and candidate visibility`() {
        withSyntheticElection(100) { store, election -> election.verify(store) }
    }
}

internal fun withSyntheticElection(
    candidateCount: Int,
    action: (SqliteMayorStore, SyntheticElection) -> Unit
) {
    val folder = createTempDirectory("mayorsystem-election-load-").toFile()
    val config = YamlConfiguration().apply {
        set("data.store.sqlite.async_writes", false)
        set("data.store.sqlite.strict", true)
    }
    val plugin = mockk<MayorPlugin> {
        every { this@mockk.config } returns config
        every { this@mockk.dataFolder } returns folder
    }
    val store = SqliteMayorStore(plugin)
    try {
        store.load()
        val election = SyntheticElection(candidateCount)
        election.populate(store)
        action(store, election)
    } finally {
        store.shutdown()
        folder.deleteRecursively()
    }
}

internal class SyntheticElection(candidateCount: Int) {
    val term = 1
    val rankingLimit = 10

    private val ids = java.util.Random(1729)
    private val candidates = (1..candidateCount).associateWith { index ->
        val status = when {
            index == 3 || (index > 6 && index % 10 == 1) -> CandidateStatus.PROCESS
            index == 4 || index % 10 == 0 -> CandidateStatus.REMOVED
            else -> CandidateStatus.ACTIVE
        }
        val prefix = if (index % 2 == 0) "Candidate" else "candidate"
        val id = when (index) {
            1 -> UUID(1, 2)
            2 -> UUID(1, 1)
            else -> UUID(ids.nextLong(), ids.nextLong())
        }
        CandidateEntry(id, prefix + index.toString().padStart(5, '0'), status)
    }

    fun populate(store: SqliteMayorStore) {
        for ((index, candidate) in candidates.entries.reversed()) {
            store.setCandidate(term, candidate.uuid, candidate.lastKnownName)
            if (index != 6) store.vote(term, UUID(2, index.toLong()), candidate.uuid)
            if (index > 6) repeat(index % 3) { extra ->
                store.vote(term, UUID(3L + extra, index.toLong()), candidate.uuid)
            }
            if (candidate.status != CandidateStatus.ACTIVE) {
                store.setCandidateStatus(term, candidate.uuid, candidate.status)
            }
            if (index > 6 && candidate.status == CandidateStatus.REMOVED) {
                store.setFakeVoteAdjustment(term, candidate.uuid, 2)
            }
        }
        val voter = UUID(2, 0)
        store.vote(term, voter, candidates.getValue(2).uuid)
        store.vote(term, voter, candidates.getValue(1).uuid)
        store.vote(term, voter, candidates.getValue(1).uuid)
        for ((index, adjustment) in mapOf(1 to 2, 2 to 3, 3 to 4, 4 to 6, 5 to -2)) {
            store.setFakeVoteAdjustment(term, candidates.getValue(index).uuid, adjustment)
        }
    }

    fun verify(store: SqliteMayorStore) {
        val visible = candidates.values.filter { it.status != CandidateStatus.REMOVED }
        val visibleIds = visible.map { it.uuid }.toSet()
        val ordinary = candidates.filterKeys { it > 6 }
        val scores = ordinary.map { (index, entry) ->
            entry to if (entry.status == CandidateStatus.REMOVED) 2 else 1 + index % 3
        }
        fun candidate(index: Int) = candidates.getValue(index)

        val realCounts = mapOf(
            candidate(1).uuid to 2,
            candidate(2).uuid to 1,
            candidate(3).uuid to 1,
            candidate(5).uuid to 1
        ) + scores.filter { it.first.uuid in visibleIds }.associate { it.first.uuid to it.second }
        val fullRanking = listOf(candidate(4) to 6, candidate(3) to 5, candidate(1) to 4, candidate(2) to 4) +
            scores.sortedByDescending { it.second } +
            listOf(candidate(5) to 0, candidate(6) to 0)
        val visibleRanking = fullRanking.filter { it.first.uuid in visibleIds }

        assertEquals(realCounts, store.realVoteCounts(term))
        assertEquals(fullRanking.filter { it.second > 0 }.associate { it.first.uuid to it.second }, store.voteCounts(term))
        assertEquals(candidates.values.toList(), store.candidates(term, includeRemoved = true).sortedBy { it.lastKnownName.lowercase() })
        assertEquals(visible, store.candidates(term, includeRemoved = false).sortedBy { it.lastKnownName.lowercase() })
        assertEquals(fullRanking, store.topCandidates(term, candidates.size, includeRemoved = true))
        assertEquals(visibleRanking, store.topCandidates(term, candidates.size, includeRemoved = false))
        assertEquals(visibleRanking.take(rankingLimit), store.topCandidates(term, rankingLimit, includeRemoved = false))
        assertEquals(candidate(1), store.pickWinner(term, TiePolicy.ALPHABETICAL, null, 0))
    }
}
