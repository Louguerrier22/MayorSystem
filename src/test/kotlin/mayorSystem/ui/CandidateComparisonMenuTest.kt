package mayorSystem.ui

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import mayorSystem.data.CandidateEntry
import mayorSystem.data.CandidateStatus
import mayorSystem.security.Perms
import mayorSystem.ui.menus.CandidateComparisonMenu
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.ItemMeta

class CandidateComparisonMenuTest {
    @Test
    fun `renders two public candidate profiles without ballot data and hides stale candidates on redraw`() =
        withGuiPlugin { plugin, _ ->
            val store = plugin.store
            val left = UUID.randomUUID()
            val right = UUID.randomUUID()
            val player = mockk<Player>(relaxed = true)
            every { player.uniqueId } returns UUID.randomUUID()
            every { player.locale() } returns Locale.ENGLISH
            every { player.hasPermission(Perms.USE) } returns true
            every { plugin.isReady() } returns true
            every { plugin.settings.publicEnabled } returns true
            every { plugin.voteAccess.currentElectionTerm(any()) } returns 2
            every { plugin.voteAccess.isElectionOpen(any(), 2) } returns true
            every { plugin.voteAccess.activeCandidate(2, left) } returns CandidateEntry(left, "Alice", CandidateStatus.ACTIVE)
            every { plugin.voteAccess.activeCandidate(2, right) } returns CandidateEntry(right, "Bob", CandidateStatus.ACTIVE)
            every { store.candidateBio(2, left) } returns "<bold>Literal</bold>"
            every { store.candidateBio(2, right) } returns "Bob's bio"
            every { store.chosenPerks(any(), any()) } returns emptySet()
            every { plugin.perks.availablePerksForCandidate(any(), any()) } returns emptyList()

            val inventory = mockk<Inventory>()
            val items = mutableMapOf<Int, ItemStack>()
            val texts = mutableMapOf<ItemStack, Component>()
            val descriptions = mutableMapOf<ItemStack, List<Component>>()
            every { inventory.size } returns 45
            every { inventory.setItem(any(), any()) } answers { items[firstArg()] = secondArg() }
            every { player.openInventory(inventory) } returns mockk()
            mockkStatic(Bukkit::class, ItemStack::class)
            try {
                every { Bukkit.createInventory(null, 45, any<Component>()) } returns inventory
                every { ItemStack.of(any<Material>(), 1) } answers {
                    val item = mockk<ItemStack>()
                    val meta = mockk<ItemMeta>()
                    every { meta.displayName(any()) } answers { texts[item] = firstArg() }
                    every { meta.lore(any<List<Component>>()) } answers { descriptions[item] = firstArg() }
                    every { item.itemMeta } returns meta
                    every { item.setItemMeta(meta) } returns true
                    item
                }

                val menu = CandidateComparisonMenu(plugin, 2, left, right)
                val plain = PlainTextComponentSerializer.plainText()
                menu.open(player)
                assertEquals("Alice", plain.serialize(texts.getValue(items.getValue(11))))
                assertEquals("Bob", plain.serialize(texts.getValue(items.getValue(15))))
                assertEquals("<bold>Literal</bold>", plain.serialize(descriptions.getValue(items.getValue(11)).last()))

                items.clear()
                every { plugin.voteAccess.isElectionOpen(any(), 2) } returns false
                menu.open(player)
                assertNull(items[11])
                assertNull(items[15])

                items.clear()
                every { plugin.voteAccess.isElectionOpen(any(), 2) } returns true
                every { plugin.voteAccess.activeCandidate(2, right) } returns null
                menu.open(player)
                assertNull(items[11])
                assertNull(items[15])
                assertEquals(
                    "These candidates are no longer available to compare.",
                    plain.serialize(texts.getValue(items.getValue(22)))
                )
                verify(exactly = 0) { store.voteCounts(any()) }
                verify(exactly = 0) { store.realVoteCounts(any()) }
            } finally {
                unmockkStatic(Bukkit::class, ItemStack::class)
            }
        }
}
