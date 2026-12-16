package mayorSystem.ui

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import io.mockk.verify
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertFalse
import mayorSystem.MayorPlugin
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.DragType
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryView
import org.bukkit.scheduler.BukkitScheduler

class GuiManagerTest {
    @Test
    fun `hiding results closes tracked ranking inventory but leaves unrelated views open`() {
        val plugin = mockk<MayorPlugin>(relaxed = true)
        every { plugin.name } returns "MayorSystem"
        val player = mockk<Player>(relaxed = true)
        val viewer = UUID.randomUUID()
        val ranking = mockk<Inventory>()
        val gui = GuiManager(plugin)
        mockkStatic(Bukkit::class)
        try {
            every { Bukkit.getPlayer(viewer) } returns player
            every { player.openInventory.topInventory } returns ranking
            var expected = 0
            for (menu in listOf(
                mockk<mayorSystem.ui.menus.ElectionRankingMenu>(),
                mockk<mayorSystem.ui.menus.StatusMenu>(),
                mockk<mayorSystem.ui.menus.CandidateMenu>(),
                mockk<mayorSystem.ui.menus.CandidatePerksViewMenu>(),
                mockk<mayorSystem.ui.menus.StepDownConfirmMenu>(),
                mockk<mayorSystem.ui.menus.MainMenu>()
            )) {
                gui.track(ranking, menu, viewer)
                gui.closeLiveResults()
                if (menu !is mayorSystem.ui.menus.MainMenu) expected++
                verify(exactly = expected) { player.closeInventory() }
            }
        } finally {
            unmockkStatic(Bukkit::class)
        }
    }

    @Test
    fun `empty and hidden slots cannot move items or dispatch actions after layout changes`() {
        val plugin = mockk<MayorPlugin>(relaxed = true)
        every { plugin.name } returns "MayorSystem"
        val player = mockk<Player>()
        val viewer = UUID.randomUUID()
        every { player.uniqueId } returns viewer
        val menu = mockk<Menu>()
        every { menu.buttonAt(20) } returns null
        val view = mockk<InventoryView>()
        val top = mockk<Inventory>()
        every { top.size } returns 45
        every { view.topInventory } returns top
        mockkStatic(Bukkit::class)
        try {
            every { Bukkit.getPlayer(viewer) } returns null
            val gui = GuiManager(plugin)
            gui.track(top, menu, viewer)
            for (type in ClickType.entries) {
                val click = mockk<InventoryClickEvent>(relaxed = true)
                every { click.view } returns view
                every { click.whoClicked } returns player
                every { click.rawSlot } returns 20
                every { click.click } returns type
                gui.onClick(click)
                verify(exactly = 1) { click.isCancelled = true }
            }
            for (type in DragType.entries) {
                for (slots in listOf(setOf(0), setOf(44, 45), setOf(45, 46))) {
                    val drag = mockk<InventoryDragEvent>(relaxed = true)
                    every { drag.view } returns view
                    every { drag.type } returns type
                    every { drag.rawSlots } returns slots
                    gui.onDrag(drag)
                    verify(exactly = if (slots.any { it < 45 }) 1 else 0) { drag.isCancelled = true }
                }
            }
            verify(exactly = 0) { top.setItem(any(), any()) }
            verify(exactly = 0) { plugin.server.scheduler.runTask(plugin, any<Runnable>()) }
        } finally {
            unmockkStatic(Bukkit::class)
        }
    }

    @Test
    fun `queued click is discarded when the player changes inventory`() {
        val plugin = mockk<MayorPlugin>(relaxed = true)
        val scheduler = mockk<BukkitScheduler>(relaxed = true)
        val pending = slot<Runnable>()
        val player = mockk<Player>(relaxed = true)
        val viewer = UUID.randomUUID()
        val menu = mockk<Menu>()
        val original = mockk<Inventory>()
        val current = mockk<InventoryView>()
        val eventView = mockk<InventoryView>()
        val click = mockk<InventoryClickEvent>(relaxed = true)
        var invoked = false

        every { plugin.name } returns "MayorSystem"
        every { plugin.server.scheduler } returns scheduler
        every { scheduler.runTask(plugin, capture(pending)) } returns mockk()
        every { player.uniqueId } returns viewer
        every { player.isOnline } returns true
        every { player.openInventory } returns current
        every { current.topInventory } returns mockk()
        every { eventView.topInventory } returns original
        every { original.size } returns 9
        every { click.view } returns eventView
        every { click.whoClicked } returns player
        every { click.rawSlot } returns 0
        every { click.click } returns ClickType.LEFT
        every { menu.buttonAt(0) } returns Button(mockk()) { _, _ -> invoked = true }

        mockkStatic(Bukkit::class)
        try {
            every { Bukkit.getPlayer(viewer) } returns null
            val gui = GuiManager(plugin)
            gui.track(original, menu, viewer)
            gui.onClick(click)
            pending.captured.run()

            assertFalse(invoked)
        } finally {
            unmockkStatic(Bukkit::class)
        }
    }
}
