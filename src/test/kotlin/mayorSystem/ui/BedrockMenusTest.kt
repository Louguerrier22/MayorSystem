package mayorSystem.ui

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import mayorSystem.MayorPlugin
import mayorSystem.config.Settings
import mayorSystem.data.CandidateEntry
import mayorSystem.data.CandidateStatus
import mayorSystem.platform.paper.BedrockForms
import mayorSystem.security.Perms
import mayorSystem.ui.menus.MainMenu
import mayorSystem.ui.menus.VoteConfirmMenu
import mayorSystem.ui.menus.VoteMenu
import org.bukkit.entity.Player
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BedrockMenusTest {
    private val plugin = mockk<MayorPlugin>(relaxed = true)
    private val player = mockk<Player>(relaxed = true)
    private val viewer = UUID.randomUUID()
    private val queued = mutableListOf<Runnable>()
    private val entries = (0..8).map { CandidateEntry(UUID.randomUUID(), "Player$it", CandidateStatus.ACTIVE) }
    private var allowed = true
    private var permissions = "original"
    private var sent = true
    private var labels = emptyList<String>()
    private lateinit var respond: (Int) -> Unit
    private val forms = BedrockMenus(plugin, { allowed }, { permissions }, BedrockForms { _, _, _, buttons, result ->
        labels = buttons
        respond = result
        sent
    })

    init {
        every { plugin.isEnabled } returns true
        every { plugin.server.getPlayer(viewer) } returns player
        every { player.isOnline } returns true
        every { player.uniqueId } returns viewer
        every { player.locale() } returns Locale.FRENCH
        every { player.hasPermission(Perms.VOTE) } returns true
        every { plugin.guiTexts.get(any(), any(), Locale.FRENCH) } answers { firstArg<String>() }
        every { plugin.server.scheduler.runTask(plugin, capture(queued)) } returns mockk()
        every { plugin.voteAccess.currentElectionTerm(any()) } returns 4
        every { plugin.voteAccess.voteAccessDenial(any(), any(), any()) } returns null
        every { plugin.voteAccess.roundCandidates(4) } returns entries.reversed()
        every { plugin.settings } returns mockk<Settings>(relaxed = true)
    }

    @Test
    fun `home offers read-only discovery without granting ballot or reminder opt-in`() {
        every { plugin.termService.computeCached(any()) } returns (-1 to 0)
        every { plugin.termService.electionTimeLeft(any(), any(), any()) } returns null
        every { player.hasPermission(Perms.USE) } returns true
        every { player.hasPermission(Perms.VOTE) } returns false
        assertTrue(forms.open(player, MainMenu(plugin)))
        assertTrue(labels.contains("menus.status.title"))
        assertTrue(labels.none { it in setOf("menus.main.history.name", "menus.main.hall.name", "menus.main.compare.name") })
        assertFalse(labels.contains("menus.main.vote.name"))
        assertTrue(labels.contains("menus.main.browse.name"))
        reply(labels.indexOf("menus.main.browse.name"))
        verify { plugin.gui.open(player, any<mayorSystem.ui.menus.CandidatePickerMenu>()) }
        assertFalse(labels.contains("menus.main.reminders_off.name"))
        every { plugin.voteReminders.isEnabled(player) } returns true
        assertTrue(forms.open(player, MainMenu(plugin)))
        reply(labels.indexOf("menus.main.reminders_on.name"))
        val reminders = plugin.voteReminders
        verify(exactly = 1) { reminders.toggle(player, true) }
    }

    @Test
    fun `comparison is on the ballot and requires menu access`() {
        every { player.hasPermission(Perms.USE) } returns false
        assertTrue(forms.open(player, VoteMenu(plugin)))
        assertFalse(labels.contains("menus.main.compare.name"))
        every { player.hasPermission(Perms.USE) } returns true
        assertTrue(forms.open(player, VoteMenu(plugin)))
        reply(labels.indexOf("menus.main.compare.name"))
        verify { plugin.gui.open(player, any<mayorSystem.ui.menus.CandidatePickerMenu>()) }
    }

    @Test
    fun `a locked ballot keeps comparison accessible while voting is open`() {
        every { plugin.termService.computeCached(any()) } returns (3 to 4)
        every { plugin.termService.electionTimeLeft(any(), any(), any()) } returns null
        every { plugin.voteAccess.isElectionOpen(any(), 4) } returns true
        every { player.hasPermission(Perms.USE) } returns true
        every { plugin.voteAccess.voteAccessDenial(4, viewer, any()) } returns
            mayorSystem.service.VoteAccessService.Denial("public.vote_already")
        assertTrue(forms.open(player, MainMenu(plugin)))
        reply(labels.indexOf("menus.main.vote.name"))
        verify { plugin.gui.open(player, any<mayorSystem.ui.menus.CandidatePickerMenu>()) }
    }

    @Test
    fun `returning to the ballot after comparing keeps the Bedrock page`() {
        every { player.hasPermission(Perms.USE) } returns true
        val ballot = VoteMenu(plugin)
        assertTrue(forms.open(player, ballot))
        reply(labels.indexOf("menus.vote.controls.next.name"))
        assertEquals("Player8", labels.first())
        reply(labels.indexOf("menus.main.compare.name"))
        verify { plugin.gui.open(player, any<mayorSystem.ui.menus.CandidatePickerMenu>()) }
        assertTrue(forms.open(player, ballot))
        assertEquals("Player8", labels.first())
    }

    private fun reply(index: Int) {
        respond(index)
        queued.removeAt(0).run()
    }

    @Test
    fun `ballot uses server-side candidate ids and consumes one response on the main thread`() {
        assertTrue(forms.open(player, VoteMenu(plugin)))
        assertEquals(entries.take(8).map { it.lastKnownName }, labels.take(8))
        reply(labels.indexOf("menus.vote.controls.next.name"))
        assertEquals("Player8", labels.first())
        respond(0)
        respond(0)
        verify(exactly = 0) { plugin.gui.open(any(), any()) }
        queued.forEach { it.run() }
        verify(exactly = 1) {
            plugin.gui.open(player, match { it is VoteConfirmMenu && it.term == 4 && it.candidate == entries.last().uuid })
        }
    }

    @Test
    fun `stale invalid and unauthorized responses do nothing`() {
        val menu = VoteMenu(plugin)
        fun show() = assertTrue(forms.open(player, menu))
        show()
        val previous = respond
        show()
        previous(0)
        queued.removeAt(0).run()
        reply(-1)
        show()
        reply(100)
        show()
        forms.clear(viewer)
        reply(0)
        show()
        permissions = "changed"
        reply(0)
        show()
        allowed = false
        reply(0)
        allowed = true
        show()
        every { plugin.settings } returns mockk<Settings>(relaxed = true)
        reply(0)
        show()
        every { plugin.server.getPlayer(viewer) } returns mockk()
        reply(0)
        verify(exactly = 0) { plugin.gui.open(any(), any()) }
    }

    @Test
    fun `only a valid confirmation reaches the shared vote handler`() {
        val menu = mockk<VoteConfirmMenu>(relaxed = true)
        val candidate = entries.first()
        every { menu.term } returns 4
        every { menu.candidate } returns candidate.uuid
        every { plugin.voteAccess.activeCandidate(4, candidate.uuid) } returns candidate
        every { plugin.store.candidateBio(4, candidate.uuid) } returns "Hello"
        every { plugin.store.chosenPerks(4, candidate.uuid) } returns emptySet()
        assertTrue(forms.open(player, menu))
        reply(-1)
        verify(exactly = 0) { menu.confirmVote(any()) }
        assertTrue(forms.open(player, menu))
        reply(labels.indexOf("menus.vote_confirm.confirm.name"))
        reply(0)
        verify(exactly = 1) { menu.confirmVote(player) }
    }

    @Test
    fun `choosing full inventory keeps subsequent filter and paging redraws there`() {
        val menu = mockk<VoteMenu>(relaxed = true)
        every { menu.open(player) } answers { every { menu.renderedAsInventory } returns true }
        assertTrue(forms.open(player, menu))
        reply(labels.indexOf("menus.bedrock.inventory"))
        verify(exactly = 1) { menu.open(player) }
        assertFalse(forms.open(player, menu))
    }

    @Test
    fun `unverified or old Floodgate builds keep the inventory interface`() {
        val adapter = mayorSystem.platform.paper.FloodgateForms
        for (version in listOf("unknown", "2.2.4-SNAPSHOT (b999-abcd)", "2.2.5-SNAPSHOT", "2.2.5-SNAPSHOT (b129-abc)", "2.2.5", "2.2.5-SNAPSHOT (b130-bad) custom")) {
            assertFalse(adapter.supports(version), version)
        }
        for (version in listOf("2.2.5-SNAPSHOT (b130-abc)", "2.2.5-SNAPSHOT (b131-869338c)", "2.2.6", "2.3.0-SNAPSHOT (b150-abc)")) {
            assertTrue(adapter.supports(version), version)
        }
    }

    @Test
    fun `failed delivery falls back and invalidates the response`() {
        sent = false
        assertFalse(forms.open(player, VoteMenu(plugin)))
        reply(0)
        verify(exactly = 0) { plugin.gui.open(any(), any()) }
    }
}
