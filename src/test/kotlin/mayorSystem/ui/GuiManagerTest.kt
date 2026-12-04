package mayorSystem.ui

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertFalse
import mayorSystem.MayorPlugin
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryView
import org.bukkit.scheduler.BukkitScheduler

class GuiManagerTest {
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
