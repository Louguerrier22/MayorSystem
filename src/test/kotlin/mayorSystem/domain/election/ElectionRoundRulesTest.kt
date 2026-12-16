package mayorSystem.domain.election

import mayorSystem.data.CandidateEntry
import mayorSystem.data.CandidateStatus
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ElectionRoundRulesTest {
    private val a = UUID.randomUUID()
    private val b = UUID.randomUUID()
    private val c = UUID.randomUUID()

    @Test
    fun `consecutive wins stop at a gap or another winner`() {
        val history = mapOf(1 to a, 3 to a, 4 to a, 5 to b)
        assertTrue(reachedConsecutiveTermLimit(5, a, 2, history::get))
        assertFalse(reachedConsecutiveTermLimit(5, a, 3, history::get))
        assertFalse(reachedConsecutiveTermLimit(6, a, 2, history::get))
        assertFalse(reachedConsecutiveTermLimit(5, a, 0, history::get))
    }

    @Test
    fun `only eligible leaders are tied and zero ballots tie every eligible candidate`() {
        val eligible = listOf(a, b, c).map { CandidateEntry(it, it.toString(), CandidateStatus.ACTIVE) }
        assertEquals(listOf(a, b), electionLeaders(eligible, mapOf(a to 2, b to 2, c to 1)).map { it.uuid })
        assertEquals(listOf(a, b, c), electionLeaders(eligible, emptyMap()).map { it.uuid })
    }

    @Test
    fun `runoff includes its opening instant and excludes its closing instant`() {
        val start = Instant.EPOCH
        val end = start.plusSeconds(60)
        val runoff = RunoffRound(0, start, end, setOf(a, b))
        assertFalse(runoff.isOpen(start.minusNanos(1)))
        assertTrue(runoff.isOpen(start))
        assertFalse(runoff.isOpen(end))
    }
}
