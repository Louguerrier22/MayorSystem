package mayorSystem.ui

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import io.mockk.verifyOrder
import java.util.UUID
import kotlin.test.Test
import kotlinx.coroutines.runBlocking
import mayorSystem.MayorPlugin
import mayorSystem.data.CandidateEntry
import mayorSystem.data.CandidateStatus
import mayorSystem.security.Perms
import mayorSystem.service.ActionCoordinator
import mayorSystem.ui.menus.VoteConfirmMenu
import mayorSystem.util.PaperMainDispatcher
import org.bukkit.Bukkit
import org.bukkit.entity.Player

class VoteFeedbackTest {
    @Test
    fun `only new or changed votes write and broadcast, every outcome refreshes the receipt`() {
        val candidate = UUID.randomUUID()
        val voter = UUID.randomUUID()
        val player = mockk<Player>(relaxed = true)
        every { player.uniqueId } returns voter
        every { player.name } returns "Voter"
        every { player.hasPermission(Perms.VOTE) } returns true
        val confirm = VoteConfirmMenu::class.java.getDeclaredMethod("confirmVote", Player::class.java)
        confirm.isAccessible = true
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
                every { terms.computeCached(any()) } returns (1 to 2)
                every { plugin.voteAccess.voteAccessDenial(2, voter, any()) } returns null
                every { plugin.voteAccess.activeCandidate(2, candidate) } returns CandidateEntry(candidate, "Alice", CandidateStatus.ACTIVE)
                every { plugin.playerDisplayNames.resolve(candidate, "Alice").mini } returns "<gold>Alice"
                every { store.votedFor(2, voter) } returns previous
                runBlocking {
                    every { plugin.scope } returns this@runBlocking
                    confirm.invoke(VoteConfirmMenu(plugin, 2, candidate), player)
                }
                val writes = if (previous == candidate) 0 else 1
                verify(exactly = writes) { store.vote(2, voter, candidate) }
                verify(exactly = writes) { terms.broadcastVoteActivity(2, voter, "Voter", candidate, "Alice") }
                verifyOrder {
                    if (previous != candidate) store.vote(2, voter, candidate)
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
