package mayorSystem.ui

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkStatic
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import mayorSystem.MayorPlugin
import mayorSystem.data.CandidateEntry
import mayorSystem.data.CandidateStatus
import mayorSystem.domain.election.RunoffRound
import mayorSystem.security.Perms
import mayorSystem.ui.menus.CandidateComparisonMenu
import mayorSystem.ui.menus.CandidatePickerMenu
import mayorSystem.ui.menus.MainMenu
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.ItemMeta

class CandidatePickerMenuTest {
    @Test
    fun `two active candidates on different pages open the comparison and preserve back navigation`() = withPicker {
        val candidates = (0..28).map { candidate(it) }
        roster(candidates + candidate(29, CandidateStatus.PROCESS))
        open()

        click(50)
        assertNotNull(menu.buttonAt(10))
        assertNull(menu.buttonAt(11))
        click(10)
        assertIs<CandidatePickerMenu>(menu)
        assertNull(menu.buttonAt(50))
        click(10)

        assertIs<CandidateComparisonMenu>(menu)
        assertEquals(Material.PLAYER_HEAD, items[11])
        assertEquals(Material.PLAYER_HEAD, items[15])
        click(36)
        assertIs<CandidatePickerMenu>(menu)
        assertNull(menu.buttonAt(50))
    }

    @Test
    fun `removed first choice and stale round clicks cannot open a comparison`() = withPicker {
        val left = candidate(0)
        val right = candidate(1)
        roster(listOf(left, right))
        open()
        click(10)

        roster(listOf(right))
        every { plugin.voteAccess.activeCandidate(2, left.uuid) } returns null
        click(10)
        assertEquals(Material.BARRIER, items[22])
        assertNotNull(menu.buttonAt(49))
        assertNull(menu.buttonAt(10))
        click(49)
        assertEquals(Material.BARRIER, items[22])
        assertNull(menu.buttonAt(10))

        roster(listOf(left, right))
        open()
        val now = Instant.now()
        val runoff = RunoffRound(2, now, now.plusSeconds(60), setOf(left.uuid, right.uuid))
        every { plugin.store.runoff(2) } returns runoff
        click(10)
        assertIs<CandidatePickerMenu>(menu)
        assertEquals(Material.BARRIER, items[22])
        assertNull(menu.buttonAt(10))
    }

    private fun withPicker(test: PickerFixture.() -> Unit) = withGuiPlugin { plugin, _ ->
        mockkStatic(Bukkit::class, ItemStack::class)
        try {
            PickerFixture(plugin).test()
        } finally {
            unmockkStatic(Bukkit::class, ItemStack::class)
        }
    }

    private class PickerFixture(val plugin: MayorPlugin) {
        private val player = mockk<Player>(relaxed = true)
        val items = mutableMapOf<Int, Material>()
        private val materials = mutableMapOf<ItemStack, Material>()
        lateinit var menu: Menu
            private set

        init {
            every { player.uniqueId } returns UUID(1, 1)
            every { player.locale() } returns Locale.ENGLISH
            every { player.hasPermission(Perms.USE) } returns true
            every { plugin.isReady() } returns true
            every { plugin.settings.publicEnabled } returns true
            every { plugin.voteAccess.currentElectionTerm(any()) } returns 2
            every { plugin.voteAccess.isElectionOpen(any(), 2) } returns true
            every { plugin.store.runoff(2) } returns null
            every { plugin.store.candidateBio(2, any()) } returns ""
            every { plugin.store.chosenPerks(2, any()) } returns emptySet()
            every { plugin.perks.availablePerksForCandidate(any(), any()) } returns emptyList()
            every { player.openInventory(any<Inventory>()) } returns mockk()
            every { Bukkit.createInventory(null, any<Int>(), any<Component>()) } answers {
                items.clear()
                val size = secondArg<Int>()
                mockk {
                    every { this@mockk.size } returns size
                    every { setItem(any(), any()) } answers { items[firstArg()] = materials.getValue(secondArg()) }
                }
            }
            every { ItemStack.of(any<Material>(), 1) } answers {
                val material = firstArg<Material>()
                val meta = mockk<ItemMeta>(relaxed = true)
                val item = mockk<ItemStack> {
                    every { itemMeta } returns meta
                    every { setItemMeta(meta) } returns true
                }
                materials[item] = material
                item
            }
            every { plugin.gui.open(player, any()) } answers {
                val destination = secondArg<Menu>()
                if (!::menu.isInitialized || menu !== destination) {
                    menu = spyk(destination, recordPrivateCalls = true)
                    every { menu["soundNav"](player) } returns Unit
                }
                menu.open(player)
            }
        }

        fun candidate(index: Int, status: CandidateStatus = CandidateStatus.ACTIVE) =
            CandidateEntry(UUID(0, index.toLong()), index.toString().padStart(2, '0'), status)

        fun roster(candidates: List<CandidateEntry>) {
            every { plugin.voteAccess.roundCandidates(2) } returns candidates
            for (candidate in candidates) {
                every { plugin.voteAccess.activeCandidate(2, candidate.uuid) } returns
                    candidate.takeIf { it.status == CandidateStatus.ACTIVE }
            }
        }

        fun open() = plugin.gui.open(player, CandidatePickerMenu(plugin, 2) { MainMenu(plugin) })

        fun click(slot: Int) = assertNotNull(menu.buttonAt(slot)).onClick(player, ClickType.LEFT)
    }
}
