package mayorSystem.ui

import io.mockk.coEvery
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import java.util.UUID
import kotlin.test.Test
import kotlinx.coroutines.runBlocking
import mayorSystem.MayorPlugin
import mayorSystem.data.CandidateEntry
import mayorSystem.data.CandidateStatus
import mayorSystem.domain.election.BallotReceipt
import mayorSystem.service.VoteAccessService
import mayorSystem.security.Perms
import mayorSystem.service.ActionCoordinator
import mayorSystem.ui.menus.VoteConfirmMenu
import mayorSystem.util.PaperMainDispatcher
import org.bukkit.Bukkit
import org.bukkit.entity.Player

class VoteFeedbackTest {
    @Test
    fun `only new or changed ballots broadcast and every accepted outcome refreshes the receipt`() {
        val candidate = UUID.randomUUID()
        val voter = UUID.randomUUID()
        val player = mockk<Player>(relaxed = true)
        every { player.uniqueId } returns voter
        every { player.name } returns "Voter"
        every { player.hasPermission(Perms.VOTE) } returns true
        mockkStatic(Bukkit::class)
        try {
            every { Bukkit.isPrimaryThread() } returns true
            for ((previous, message) in listOf(
                null to "public.vote_cast",
                candidate to "public.vote_already_same",
                UUID.randomUUID() to "public.vote_updated"
            )) {
                val plugin = mockk<MayorPlugin>(relaxed = true)
                val store = plugin.store
                val terms = plugin.termService
                val messages = plugin.messages
                val leaderboard = plugin.leaderboardHologram
                every { plugin.actionCoordinator } returns ActionCoordinator()
                every { plugin.mainDispatcher } returns PaperMainDispatcher(plugin)
                every { plugin.hasLeaderboardHologram() } returns true
                every { store.runoff(2) } returns null
                val receipt = BallotReceipt(CandidateEntry(candidate, "Alice", CandidateStatus.ACTIVE), previous)
                coEvery { plugin.voteAccess.castBallot(player, 2, candidate, false) } returns VoteAccessService.BallotResult(receipt)
                every { plugin.playerDisplayNames.resolve(candidate, "Alice").mini } returns "<gold>Alice"
                runBlocking {
                    every { plugin.scope } returns this@runBlocking
                    VoteConfirmMenu(plugin, 2, candidate).confirmVote(player)
                }
                val writes = if (previous == candidate) 0 else 1
                verify(exactly = writes) { terms.broadcastVoteActivity(2, voter, "Voter", candidate, "Alice") }
                coVerifyOrder {
                    plugin.voteAccess.castBallot(player, 2, candidate, false)
                    messages.msg(player, message, mapOf("name" to "<gold>Alice"), setOf("name"))
                    if (previous != candidate) terms.broadcastVoteActivity(2, voter, "Voter", candidate, "Alice")
                    leaderboard.refreshIfActive()
                    player.closeInventory()
                }
            }
        } finally {
            unmockkStatic(Bukkit::class)
        }
    }
}
