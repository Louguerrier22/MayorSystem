package mayorSystem.data.store

import io.mockk.every
import io.mockk.mockk
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import mayorSystem.MayorPlugin
import org.bukkit.configuration.file.YamlConfiguration

class ElectionHistoryStoreTest {
    @Test
    fun `history gives only past recorded terms and aggregate real ballots after reopening SQLite`() {
        val folder = createTempDirectory("mayor-history-").toFile()
        val plugin = mockk<MayorPlugin>()
        every { plugin.dataFolder } returns folder
        every { plugin.config } returns YamlConfiguration()
        every { plugin.logger } returns java.util.logging.Logger.getAnonymousLogger()
        val winner = UUID.randomUUID()
        try {
            val initial = SqliteMayorStore(plugin)
            try {
                initial.load()
                initial.setCandidate(0, winner, "FormerMayor")
                initial.commitWinner(0, winner, "FormerMayor")
                initial.clearWinner(0)
                assertNull(initial.winner(0))
                assertEquals(winner, initial.pastElections(1, emptySet()).single().winner?.id)
                initial.vote(0, UUID.randomUUID(), winner)
                initial.vote(0, UUID.randomUUID(), winner)
                initial.setFakeVoteAdjustment(0, winner, 400)
                initial.setCandidate(2, winner, "CurrentMayor")
                initial.setWinner(2, winner, "CurrentMayor")
                initial.setCandidate(3, winner, "FutureCandidate")
                initial.vote(3, UUID.randomUUID(), winner)
            } finally {
                initial.shutdown()
            }

            val reopened = SqliteMayorStore(plugin)
            try {
                reopened.load()
                val records = reopened.pastElections(2, setOf(1, 2, 3))
                assertEquals(listOf(1, 0), records.map { it.term })
                assertNull(records.first().winner)
                assertEquals(0L, records.first().ballots)
                assertEquals(1, records.last().candidates)
                assertEquals(2L, records.last().ballots)
                assertEquals("FormerMayor", records.last().winner?.name)
                assertEquals(emptyList(), reopened.pastElections(0, emptySet()))
                assertNull(reopened.winner(0))
                reopened.resetTermData()
                assertEquals(emptyList(), reopened.pastElections(4, emptySet()))
            } finally {
                reopened.shutdown()
            }
        } finally {
            folder.deleteRecursively()
        }
    }
}
