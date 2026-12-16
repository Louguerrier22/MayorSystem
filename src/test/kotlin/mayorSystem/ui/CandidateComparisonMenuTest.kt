package mayorSystem.ui

import io.mockk.coVerify
import io.mockk.coEvery
import kotlinx.coroutines.runBlocking
import mayorSystem.platform.paper.command.ActionCooldowns
import mayorSystem.service.ActionCoordinator
import mayorSystem.service.ActionResult
import mayorSystem.util.PaperMainDispatcher
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkStatic
import io.mockk.verify
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import mayorSystem.data.CandidateEntry
import mayorSystem.data.CandidateStatus
import mayorSystem.domain.election.RunoffRound
import mayorSystem.security.Perms
import mayorSystem.ui.menus.CandidateComparisonMenu
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.ItemMeta

class CandidateComparisonMenuTest {
    @Test
    fun `renders two public candidate profiles without ballot data and hides stale candidates on redraw`() =
        withGuiPlugin { plugin, _ ->
            val store = plugin.store
            val voteAccess = plugin.voteAccess
            val left = UUID.randomUUID()
            val right = UUID.randomUUID()
            val player = mockk<Player>(relaxed = true)
            every { player.uniqueId } returns left
            every { player.locale() } returns Locale.ENGLISH
            every { player.hasPermission(Perms.USE) } returns true
            every { plugin.isReady() } returns true
            every { plugin.settings.publicEnabled } returns true
            every { plugin.voteAccess.currentElectionTerm(any()) } returns 2
            every { plugin.voteAccess.isElectionOpen(any(), 2) } returns true
            every { store.runoff(2) } returns null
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

                val menu = spyk(CandidateComparisonMenu(plugin, 2, left, right), recordPrivateCalls = true)
                every { menu["soundNav"](player) } returns Unit
                val plain = PlainTextComponentSerializer.plainText()
                menu.open(player)
                assertEquals("Alice", plain.serialize(texts.getValue(items.getValue(11))))
                assertEquals("Bob", plain.serialize(texts.getValue(items.getValue(15))))
                assertEquals("<bold>Literal</bold>", plain.serialize(descriptions.getValue(items.getValue(11)).dropLast(1).last()))
                verify(exactly = 0) { store.endorsementCount(any(), any()) }

                every { plugin.settings.endorsementsEnabled } returns true
                every { player.hasPermission(Perms.VOTE) } returns true
                menu.open(player)
                verify(exactly = 1) { store.endorsementCount(2, left) }
                verify(exactly = 1) { store.endorsementCount(2, right) }
                assertNull(menu.buttonAt(12))
                assertNotNull(menu.buttonAt(40))
                assertNotNull(menu.buttonAt(15)).onClick(player, ClickType.LEFT)
                verify { plugin.gui.open(player, any<mayorSystem.ui.menus.CandidatePerksViewMenu>()) }
                val endorse = assertNotNull(menu.buttonAt(14))
                val now = Instant.now()
                every { store.runoff(2) } returns RunoffRound(2, now, now.plusSeconds(60), setOf(left, right))
                endorse.onClick(player, ClickType.LEFT)
                coVerify(exactly = 0) { voteAccess.endorse(any(), any(), any()) }
                every { store.runoff(2) } returns null

                val cooldowns = ActionCooldowns(plugin)
                every { plugin.actionCooldowns } returns cooldowns
                every { plugin.actionCoordinator } returns ActionCoordinator()
                every { Bukkit.isPrimaryThread() } returns true
                every { plugin.mainDispatcher } returns PaperMainDispatcher(plugin)
                coEvery { voteAccess.endorse(player, 2, right) } returns ActionResult.Success("public.endorse_saved")
                runBlocking {
                    every { plugin.scope } returns this
                    endorse.onClick(player, ClickType.LEFT)
                }
                coVerify(exactly = 1) { voteAccess.endorse(player, 2, right) }
                coVerify(exactly = 0) { voteAccess.castBallot(any(), any(), any(), any()) }
                kotlin.test.assertTrue(cooldowns.endorsement(player))
                endorse.onClick(player, ClickType.LEFT)
                coVerify(exactly = 1) { voteAccess.endorse(any(), any(), any()) }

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
