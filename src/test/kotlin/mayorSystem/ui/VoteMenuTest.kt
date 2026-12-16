package mayorSystem.ui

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
import mayorSystem.MayorPlugin
import mayorSystem.data.CandidateEntry
import mayorSystem.data.CandidateStatus
import mayorSystem.elections.TermTimes
import mayorSystem.service.PlayerDisplayNameService.ResolvedPlayerName
import mayorSystem.ui.menus.VoteMenu
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.ItemMeta

class VoteMenuTest {
    @Test
    fun `perk matches and search agree with the title and page navigation`() = withVoteMenu {
        val forms = BedrockMenus(plugin, { true }, { "unchanged" }, mayorSystem.platform.paper.BedrockForms { _, _, _, _, _ ->
            error("Inventory navigation opened a native form")
        })
        every { plugin.gui.open(player, menu) } answers {
            kotlin.test.assertFalse(forms.open(player, menu))
            open()
        }
        menu.updatePerkSort(setOf("speed", "luck"), strict = false)
        open()
        assertPage(1, 2, listOf("Visitor") + (0..26).map(::candidateName))
        assertEquals("Match: 2/2", loreAt(10).first { it.startsWith("Match:") })

        click(53)
        assertPage(2, 2, listOf("Candidate27", "Candidate28"))

        menu.updatePerkSort(setOf("speed", "luck"), strict = true)
        open()
        assertPage(1, 1, (0..27).map(::candidateName))

        every { plugin.gui.openAnvilPrompt(player, any(), "", any()) } answers {
            arg<(Player, String?) -> Unit>(3)(player, " Candidate02 ")
        }
        click(51)
        assertPage(1, 1, listOf("Candidate02"))
    }

    @Test
    fun `each open recomputes once and a narrower result resets an invalid page`() = withVoteMenu {
        menu.updatePerkSort(setOf("speed", "luck"), strict = false)
        open()
        verify(exactly = 1) { store.candidates(TERM, false) }
        verify(exactly = 1) { termService.computeCached(any()) }
        verify(exactly = 1) { store.chosenPerks(TERM, candidates.first().uuid) }

        click(53)
        assertPage(2, 2, listOf("Candidate27", "Candidate28"))

        every { store.candidates(TERM, false) } returns listOf(candidates[28])
        open()
        assertPage(1, 1, listOf("Candidate28"))
        verify(exactly = 3) { store.candidates(TERM, false) }
        verify(exactly = 3) { termService.computeCached(any()) }
    }

    private fun withVoteMenu(check: VoteMenuFixture.() -> Unit) = withGuiPlugin { plugin, _ ->
        mockkStatic(Bukkit::class, ItemStack::class)
        try {
            VoteMenuFixture(plugin).check()
        } finally {
            unmockkStatic(Bukkit::class, ItemStack::class)
        }
    }

    private class VoteMenuFixture(val plugin: MayorPlugin) {
        val player = mockk<Player>(relaxed = true)
        val menu = spyk(VoteMenu(plugin), recordPrivateCalls = true)
        val candidates = (0..28).map { candidate(candidateName(it), it) } + candidate("Visitor", 29) + candidate("Other", 30)
        val store = plugin.store
        val termService = plugin.termService
        private val inventory = mockk<Inventory>()
        private val items = mutableMapOf<Int, ItemStack>()
        private val plain = PlainTextComponentSerializer.plainText()
        private lateinit var title: Component

        init {
            every { player.uniqueId } returns UUID(1, 0)
            every { player.locale() } returns Locale.ENGLISH
            every { inventory.size } returns 54
            every { inventory.setItem(any(), any<ItemStack>()) } answers { items[firstArg()] = secondArg() }
            every { Bukkit.createInventory(null, 54, any<Component>()) } answers {
                items.clear()
                title = thirdArg()
                inventory
            }
            every { player.openInventory(inventory) } returns mockk()
            every { plugin.gui.open(player, menu) } answers { open() }
            every { menu["soundNav"](player) } returns Unit

            every { termService.computeCached(any()) } returns (1 to TERM)
            val now = Instant.parse("2026-12-15T12:00:00Z")
            every { termService.timesFor(TERM) } returns TermTimes(now, now, now, now)
            every { plugin.voteAccess.isElectionOpen(any(), TERM) } returns true
            every { store.runoff(TERM) } returns null
            every { plugin.settings.consecutiveTermLimit } returns 0
            every { store.votedFor(TERM, player.uniqueId) } returns null
            every { store.candidates(TERM, false) } returns candidates
            for ((index, candidate) in candidates.withIndex()) {
                every { Bukkit.getPlayer(candidate.uuid) } returns null
                every { plugin.playerDisplayNames.resolve(candidate.uuid, candidate.lastKnownName) } returns
                    ResolvedPlayerName(candidate.lastKnownName, candidate.lastKnownName, false)
                every { store.candidateBio(TERM, candidate.uuid) } returns ""
                every { store.chosenPerks(TERM, candidate.uuid) } returns when (index) {
                    28 -> setOf("speed", "flight")
                    29 -> setOf("speed", "luck", "flight")
                    30 -> setOf("flight")
                    else -> setOf("speed")
                }
            }
            every { plugin.perks.displayNameFor(TERM, any(), player) } answers { secondArg() }

            every { ItemStack.of(any<Material>(), 1) } answers {
                val material = firstArg<Material>()
                val meta = mockk<ItemMeta>(relaxed = true)
                every { meta.displayName(any<Component>()) } answers {
                    val name = firstArg<Component>()
                    every { meta.displayName() } returns name
                }
                every { meta.lore(any<List<Component>>()) } answers {
                    val lore = firstArg<List<Component>>()
                    every { meta.lore() } returns lore
                }
                mockk<ItemStack> {
                    every { type } returns material
                    every { itemMeta } returns meta
                    every { setItemMeta(meta) } returns true
                }
            }
        }

        fun open() = menu.open(player)

        fun click(slot: Int) = assertNotNull(menu.buttonAt(slot)).onClick(player, ClickType.LEFT)

        fun loreAt(slot: Int): List<String> = items.getValue(slot).itemMeta.lore()!!.map(plain::serialize)

        fun assertPage(page: Int, totalPages: Int, names: List<String>) {
            assertEquals("Vote (Page $page/$totalPages)", plain.serialize(title))
            assertEquals("Page: $page/$totalPages", loreAt(4).first { it.startsWith("Page:") })
            assertEquals(names, borderedContentSlots(6).mapNotNull { slot ->
                items[slot]?.takeIf { it.type == Material.PLAYER_HEAD }?.itemMeta?.displayName()?.let(plain::serialize)
            })
            if (totalPages == 1) {
                assertNull(menu.buttonAt(46))
                assertNull(menu.buttonAt(53))
            } else {
                assertNotNull(menu.buttonAt(46))
                assertNotNull(menu.buttonAt(53))
            }
        }
    }

    private companion object {
        const val TERM = 2

        fun candidateName(index: Int): String = "Candidate${index.toString().padStart(2, '0')}"

        fun candidate(name: String, id: Int): CandidateEntry =
            CandidateEntry(UUID(0, id.toLong()), name, CandidateStatus.PROCESS)
    }
}
