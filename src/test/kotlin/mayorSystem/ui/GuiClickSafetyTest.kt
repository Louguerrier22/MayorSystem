package mayorSystem.ui

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkStatic
import io.mockk.verify
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mayorSystem.MayorPlugin
import mayorSystem.elections.ui.AdminFakeVoteAdjustMenu
import mayorSystem.service.ActionResult
import mayorSystem.util.PaperMainDispatcher
import mayorSystem.ui.menus.MainMenu
import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.inventory.AnvilInventory
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryView
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.scheduler.BukkitScheduler

class GuiClickSafetyTest {
    private val plugin = mockk<MayorPlugin>(relaxed = true)
    private val scheduler = mockk<BukkitScheduler>()
    private val tasks = mutableListOf<Runnable>()
    private val player = mockk<Player>(relaxed = true)
    private val viewer = UUID.randomUUID()
    private val menu = mockk<MainMenu>()
    private val top = mockk<Inventory>()
    private val view = mockk<InventoryView>()
    private val calls = mutableListOf<ClickType>()
    private lateinit var gui: GuiManager

    @BeforeTest
    fun setup() {
        every { plugin.name } returns "MayorSystem"
        every { plugin.server.scheduler } returns scheduler
        every { scheduler.runTask(plugin, capture(tasks)) } returns mockk()
        every { player.uniqueId } returns viewer
        every { player.isOnline } returns true
        every { player.openInventory } returns view
        every { view.topInventory } returns top
        every { top.size } returns 27
        every { menu.buttonAt(10) } returns Button(mockk()) { _, click -> calls += click }
        mockkStatic(Bukkit::class)
        every { Bukkit.getPlayer(viewer) } returns player
        gui = spyk(GuiManager(plugin), recordPrivateCalls = true)
        every { gui["soundNotAllowed"](player) } returns Unit
        every { gui["soundConfirm"](player) } returns Unit
        every { gui["soundCancel"](player) } returns Unit
        gui.track(top, menu, viewer)
    }

    @AfterTest
    fun cleanup() = unmockkStatic(Bukkit::class)

    private fun click(type: ClickType, slot: Int = 10, cancelled: Boolean = false) {
        val event = mockk<InventoryClickEvent>(relaxed = true)
        every { event.view } returns view
        every { event.whoClicked } returns player
        every { event.rawSlot } returns slot
        every { event.click } returns type
        every { event.isCancelled } returns cancelled
        gui.onClick(event)
        verify { event.isCancelled = true }
        verify(exactly = 0) { player.setItemOnCursor(any()) }
    }

    private fun tick() {
        val pending = tasks.toList()
        tasks.clear()
        pending.forEach { it.run() }
    }

    @Test
    fun `a burst is consumed once and a later deliberate click still works`() {
        repeat(6) { click(ClickType.LEFT) }
        assertEquals(1, tasks.size)
        tick()
        click(ClickType.RIGHT)
        tick()
        assertEquals(listOf(ClickType.LEFT, ClickType.RIGHT), calls)
        verify(exactly = 0) { top.setItem(any(), any()) }
    }

    @Test
    fun `only supported menu gestures dispatch and previously cancelled clicks stay blocked`() {
        val allowed = setOf(ClickType.LEFT, ClickType.RIGHT, ClickType.SHIFT_LEFT, ClickType.SHIFT_RIGHT)
        for (gesture in ClickType.entries) {
            click(gesture)
            tick()
        }
        click(ClickType.LEFT, cancelled = true)
        click(ClickType.LEFT, slot = -999)
        click(ClickType.LEFT, slot = 27)
        tick()
        assertEquals(ClickType.entries.filter { it in allowed }, calls)
    }

    @Test
    fun `replaced sessions and revoked permissions cannot execute queued actions`() {
        click(ClickType.LEFT)
        gui.track(top, menu, viewer)
        tick()
        click(ClickType.LEFT)
        every { player.hasPermission("mayor.vote") } returns true
        tick()
        assertTrue(calls.isEmpty())
        verify { player.closeInventory() }
    }

    @Test
    fun `wrong viewer and disconnect never dispatch`() {
        every { player.uniqueId } returns UUID.randomUUID()
        click(ClickType.LEFT)
        assertTrue(tasks.isEmpty())
        every { player.uniqueId } returns viewer
        click(ClickType.LEFT)
        every { player.isOnline } returns false
        tick()
        assertTrue(calls.isEmpty())
    }

    private fun prompt(results: MutableList<String?>): AnvilInventory {
        val anvil = mockk<AnvilInventory>(relaxed = true)
        val paper = mockk<ItemStack>()
        val key = NamespacedKey(plugin, "anvil_prompt_paper")
        every { paper.itemMeta.persistentDataContainer.has(key, PersistentDataType.BYTE) } returns true
        every { anvil.size } returns 3
        every { anvil.getItem(2) } returns paper
        every { player.inventory.contents } returns emptyArray()
        every { player.itemOnCursor } returns mockk(relaxed = true)
        every { gui["isDefaultView"](player) } returns true
        gui.trackAnvil(player, anvil, " June ") { _, text -> results.add(text) }
        every { view.topInventory } returns anvil
        return anvil
    }

    @Test
    fun `a prompt requires plain confirmation on its own result and consumes it next tick once`() {
        val results = mutableListOf<String?>()
        val anvil = prompt(results)
        for (gesture in ClickType.entries.filterNot { it == ClickType.LEFT || it == ClickType.RIGHT }) {
            click(gesture, 2)
        }
        click(ClickType.LEFT, 0)
        click(ClickType.RIGHT, 1)
        click(ClickType.LEFT, 2, cancelled = true)
        assertTrue(tasks.isEmpty())
        click(ClickType.RIGHT, 2)
        click(ClickType.LEFT, 2)
        assertEquals(1, tasks.size)
        assertTrue(results.isEmpty())
        verify(exactly = 0) { player.closeInventory() }
        tick()
        assertEquals(listOf<String?>("June"), results)
        for (slot in 0..2) verify(exactly = 1) { anvil.setItem(slot, null) }
        verify(exactly = 1) { player.closeInventory() }
    }

    @Test
    fun `wrong or removed anvil output cannot submit text`() {
        val results = mutableListOf<String?>()
        val anvil = prompt(results)
        click(ClickType.LEFT, 2)
        assertEquals(1, tasks.size)
        every { anvil.getItem(2) } returns null
        tick()
        every { anvil.getItem(2) } returns mockk(relaxed = true)
        click(ClickType.LEFT, 2)
        assertTrue(tasks.isEmpty())
        tick()
        assertTrue(results.isEmpty())
        verify(exactly = 0) { player.closeInventory() }
    }

    @Test
    fun `losing a permission while confirming an anvil never submits or reopens`() {
        val results = mutableListOf<String?>()
        prompt(results)
        click(ClickType.LEFT, 2)
        every { player.hasPermission("mayor.vote") } returns true
        tick()
        assertTrue(results.isEmpty())
        verify(exactly = 1) { player.closeInventory() }
    }

    @Test
    fun `confirmation must not replace another inventory opened during close`() {
        val results = mutableListOf<String?>()
        prompt(results)
        click(ClickType.LEFT, 2)
        every { gui["isDefaultView"](player) } returns false
        tick()
        assertTrue(results.isEmpty())
        verify(exactly = 1) { player.closeInventory() }
    }

    @Test
    fun `failed actions release the pending click without moving inventory items`() {
        var attempts = 0
        every { menu.buttonAt(10) } returns Button(mockk()) { _, _ ->
            attempts++
            if (attempts == 1) error("Failed action")
        }
        click(ClickType.LEFT)
        tick()
        click(ClickType.LEFT)
        tick()
        assertEquals(2, attempts)
        verify(exactly = 0) { top.setItem(any(), any()) }
        verify(exactly = 0) { player.setItemOnCursor(any()) }
    }

    @Test
    fun `closing a prompt cannot replace a newly opened inventory`() {
        val results = mutableListOf<String?>()
        val anvil = prompt(results)
        val close = mockk<InventoryCloseEvent>()
        every { close.inventory } returns anvil
        every { close.player } returns player
        gui.onClose(close)
        every { gui["isDefaultView"](player) } returns false
        tick()
        assertTrue(results.isEmpty())
    }

    @Test
    fun `closing a prompt before the queued confirm cancels once`() {
        val results = mutableListOf<String?>()
        val anvil = prompt(results)
        click(ClickType.LEFT, 2)
        val close = mockk<InventoryCloseEvent>()
        every { close.inventory } returns anvil
        every { close.player } returns player
        gui.onClose(close)
        tick()
        assertEquals(listOf<String?>(null), results)
    }

    @Test
    fun `a valid vote adjustment sends its result without replacing a newer inventory`() = runBlocking {
        val candidate = UUID.randomUUID()
        val manager = plugin.gui
        val adjustment = AdminFakeVoteAdjustMenu(plugin, 3, candidate, "Alice") { menu }
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        every { plugin.scope } returns this@runBlocking
        every { Bukkit.isPrimaryThread() } returns true
        every { plugin.mainDispatcher } returns PaperMainDispatcher(plugin)
        every { plugin.store.realVoteCounts(3) } returns emptyMap()
        every { plugin.store.candidateEntry(3, candidate) } returns null
        coEvery { plugin.adminUseCases.elections.setFakeVoteAdjustment(player, 3, candidate, "Alice", 5) } coAnswers {
            started.complete(Unit)
            resume.await()
            ActionResult.Success("adjusted")
        }

        withTimeout(5000) {
            val pending = adjustment.submitCustomAdjustment(player, 5, "Alice")
            started.await()
            every { view.topInventory } returns mockk()
            resume.complete(Unit)
            pending.join()
        }
        verify(exactly = 1) { plugin.messages.msg(player, "adjusted", emptyMap()) }
        verify(exactly = 0) { manager.open(player, adjustment) }

        adjustment.submitCustomAdjustment(player, 5, "Alice").join()
        verify(exactly = 1) { manager.open(player, adjustment) }
    }
}
