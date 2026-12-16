package mayorSystem.elections

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import mayorSystem.MayorPlugin
import mayorSystem.config.Messages
import mayorSystem.config.Settings
import mayorSystem.config.SystemGateOption
import mayorSystem.data.MayorStore
import mayorSystem.security.Perms
import mayorSystem.service.VoteAccessService
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.persistence.PersistentDataContainer
import org.bukkit.persistence.PersistentDataType

class VoteReminderServiceTest {
    private val now = Instant.parse("2026-10-01T12:00:00Z")
    private val key = NamespacedKey("mayorsystem", "vote_reminders")
    private val receipt = NamespacedKey("mayorsystem", "vote_reminder_receipt")
    private val config = org.bukkit.configuration.file.YamlConfiguration()
    private val plugin = mockk<MayorPlugin>()
    private val settings = mockk<Settings>()
    private val store = mockk<MayorStore>()
    private val terms = mockk<TermService>()
    private val voteAccess = mockk<VoteAccessService>()
    private val messages = mockk<Messages>(relaxed = true)
    private val service = VoteReminderService(plugin, key)
    private val term = 4
    private val players = mutableListOf<Player>()

    init {
        every { plugin.config } returns config
        every { store.runoff(term) } returns null
        every { settings.consecutiveTermLimit } returns 0
        every { plugin.isReady() } returns true
        every { plugin.settings } returns settings
        every { plugin.store } returns store
        every { plugin.termService } returns terms
        every { plugin.voteAccess } returns voteAccess
        every { plugin.messages } returns messages
        every { plugin.server } returns mockk { every { onlinePlayers } answers { players } }
        every { settings.publicEnabled } returns true
        every { settings.isBlocked(SystemGateOption.ACTIONS) } returns false
        every { settings.isBlocked(SystemGateOption.SCHEDULE) } returns false
        every { voteAccess.currentElectionTerm(now) } returns term
        every { terms.isElectionOpen(now, term, persistPause = false) } returns true
        every { terms.isElectionOpen(now.plus(Duration.ofHours(24)), term, persistPause = false) } returns false
        every { store.hasActiveCandidate(term, null) } returns true
    }

    @Test
    fun `a due reminder only reaches opted-in online permitted nonvoters once per term`() {
        val eligible = player(-1)
        val priorVote = player(-1, voted = true)
        val offline = player(-1, online = false)
        val noPermission = player(-1, permission = false)
        val optedOut = player(null)
        val alreadyReminded = player(term)
        service.sendDue(now)
        service.sendDue(now)

        verify(exactly = 1) { messages.msg(eligible.first, "election_reminder.due", any(), any()) }
        verify(exactly = 1) { messages.msg(any<Player>(), "election_reminder.due", any(), any()) }
        assertEquals(term, eligible.second())
        assertEquals(-1, priorVote.second())
        assertEquals(-1, offline.second())
        assertEquals(-1, noPermission.second())
        assertEquals(null, optedOut.second())
        assertEquals(term, alreadyReminded.second())
    }

    @Test
    fun `closed paused early and empty elections leave the preference untouched`() {
        val eligible = player(-1)
        every { terms.isElectionOpen(now, term, persistPause = false) } returns false
        service.sendDue(now)
        every { terms.isElectionOpen(now, term, persistPause = false) } returns true
        every { terms.isElectionOpen(now.plus(Duration.ofHours(24)), term, persistPause = false) } returns true
        service.sendDue(now)
        every { terms.isElectionOpen(now.plus(Duration.ofHours(24)), term, persistPause = false) } returns false
        every { settings.isBlocked(SystemGateOption.ACTIONS) } returns true
        service.sendDue(now)
        every { settings.isBlocked(SystemGateOption.ACTIONS) } returns false
        every { store.hasActiveCandidate(term, null) } returns false
        service.sendDue(now)

        verify(exactly = 0) { messages.msg(any<Player>(), "election_reminder.due", any(), any()) }
        assertEquals(-1, eligible.second())
    }

    @Test
    fun `toggling reminders does not resend until an election reset`() {
        val (player, _) = player(-1)
        service.sendDue(now)
        service.setEnabled(player, false)
        service.setEnabled(player, true)
        service.sendDue(now)
        verify(exactly = 1) { messages.msg(player, "election_reminder.due", any(), any()) }
        config.set("admin.election_generation", "new")
        VoteReminderService(plugin, key).sendDue(now)
        verify(exactly = 2) { messages.msg(player, "election_reminder.due", any(), any()) }
    }

    @Test
    fun `repeating opt-in preserves the term receipt and opting out clears the preference`() {
        val (player, stored) = player(term)
        service.setEnabled(player, true)
        assertEquals(term, stored())
        service.setEnabled(player, false)
        assertFalse(service.isEnabled(player))
        assertEquals(null, stored())
    }

    private fun player(
        initial: Int?,
        online: Boolean = true,
        permission: Boolean = true,
        voted: Boolean = false
    ): Pair<Player, () -> Int?> {
        val id = UUID.randomUUID()
        var value = initial?.let { 1 }
        var last = initial?.takeIf { it >= 0 }?.let { "initial:$it:false" }
        val data = mockk<PersistentDataContainer>()
        every { data.get(receipt, PersistentDataType.STRING) } answers { last }
        every { data.set(receipt, PersistentDataType.STRING, any<String>()) } answers { last = thirdArg() }
        every { data.get(key, PersistentDataType.INTEGER) } answers { value }
        every { data.set(key, PersistentDataType.INTEGER, any<Int>()) } answers { value = thirdArg() }
        every { data.remove(key) } answers { value = null }
        val player = mockk<Player>()
        every { player.uniqueId } returns id
        every { player.isOnline } returns online
        every { player.persistentDataContainer } returns data
        every { player.hasPermission(Perms.VOTE) } returns permission
        every { voteAccess.currentChoice(term, id) } returns if (voted) UUID.randomUUID() else null
        players += player
        return player to { value?.let { last?.split(':')?.get(1)?.toInt() ?: -1 } }
    }
}
