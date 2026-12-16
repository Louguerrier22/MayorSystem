package mayorSystem.ui

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import mayorSystem.MayorPlugin
import mayorSystem.data.store.PastElection
import mayorSystem.security.Perms
import mayorSystem.ui.menus.hallFirstPageSlots
import mayorSystem.ui.menus.hallMedals
import mayorSystem.ui.menus.openElectionArchive
import mayorSystem.util.PaperMainDispatcher
import org.bukkit.Bukkit
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import java.util.concurrent.atomic.AtomicReference
import mayorSystem.elections.electionHallLeaders
import mayorSystem.ui.menus.electionArchivePage
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ElectionArchiveMenuTest {
    @Test
    fun `hall ranks form a centered pyramid with room for medals and navigation`() {
        assertEquals(listOf(4, 12, 14, 20, 22, 24, 28, 30, 32, 34), hallFirstPageSlots)
        val medals = hallMedals.map { it.first }
        assertEquals(listOf(13, 21, 23), medals)
        assertEquals(listOf("gold", "silver", "bronze"), hallMedals.map { it.third })
        assertTrue(medals.none { it in hallFirstPageSlots })
        val next = electionArchivePage((1..11).toList(), 1, hallFirstPageSlots.size)
        assertEquals(listOf(11), next.entries)
    }

    @Test
    fun `hall counts wins by identity and breaks ties by latest term`() {
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        val third = UUID.randomUUID()
        val records = listOf(
            election(9, third, null),
            election(8, first, "NewName"),
            election(7, second, "Other"),
            PastElection(6, null, 0, 0),
            election(5, second, "Other"),
            election(4, first, "OldName")
        )

        val leaders = electionHallLeaders(records)

        assertEquals(listOf(first, second, third), leaders.map { it.winner.id })
        assertEquals(listOf(2, 2, 1), leaders.map { it.wins })
        assertEquals("NewName", leaders.first().winner.name)
        assertNull(leaders.last().winner.name)
    }

    @Test
    fun `history preserves newest first across pages and clamps a page after data shrinks`() {
        val records = (24 downTo 0).map { PastElection(it, null, 0, 0) }
        val first = electionArchivePage(records, 0, 21)
        val last = electionArchivePage(records, 1, 21)

        assertEquals(2, first.totalPages)
        assertEquals((24 downTo 4).toList(), first.entries.map { it.term })
        assertEquals(21, last.start)
        assertEquals(listOf(3, 2, 1, 0), last.entries.map { it.term })
        assertEquals(0, electionArchivePage(records.take(1), 1, 21).index)
    }

    @Test
    fun `empty archives have one page and no entries`() {
        val page = electionArchivePage(emptyList<PastElection>(), 1, 21)

        assertEquals(0, page.index)
        assertEquals(1, page.totalPages)
        assertTrue(page.entries.isEmpty())
    }

    @Test
    fun `an archive completed after navigation leaves the new inventory open`() = staleArchive(true)

    @Test
    fun `changing forms without changing inventories cancels a pending archive`() = staleArchive(false)

    private fun staleArchive(changeInventory: Boolean) {
        val origin = mockk<Inventory>()
        val next = mockk<Inventory>()
        val top = AtomicReference(origin)
        val player = mockk<Player>(relaxed = true)
        every { player.openInventory.topInventory } answers { top.get() }
        every { player.isOnline } returns true
        every { player.hasPermission(Perms.USE) } returns true
        every { player.hasPermission(Perms.ADMIN_ACCESS) } returns true

        val plugin = mockk<MayorPlugin>()
        val gui = mockk<GuiManager>(relaxed = true)
        every { plugin.isReady() } returns true
        val token = AtomicReference(Any())
        every { gui.viewToken(player) } answers { token.get() }
        every { plugin.gui } returns gui
        every { plugin.mainDispatcher } returns PaperMainDispatcher(plugin)
        every { plugin.settings } returns mockk()
        every { plugin.config } returns YamlConfiguration()
        every { plugin.store.highestWinnerTermOrNull() } returns 1
        every { plugin.termService.previewTimeline(any(), 1) } returns (2 to 3)
        every { plugin.store.pastElections(2, emptySet()) } answers {
            if (changeInventory) top.set(next) else token.set(Any())
            listOf(PastElection(1, null, 0, 0))
        }

        mockkStatic(Bukkit::class)
        try {
            every { Bukkit.isPrimaryThread() } returns true
            runBlocking {
                every { plugin.scope } returns this
                openElectionArchive(plugin, player, hall = false)
            }
        } finally {
            unmockkStatic(Bukkit::class)
        }

        verify(exactly = 1) { plugin.store.pastElections(2, emptySet()) }
        verify(exactly = 0) { gui.open(any(), any()) }
    }

    private fun election(term: Int, id: UUID, name: String?) =
        PastElection(term, PastElection.Winner(id, name), 1, 1)
}
