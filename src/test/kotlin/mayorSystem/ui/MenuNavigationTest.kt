package mayorSystem.ui

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkStatic
import io.mockk.verify
import io.mockk.verifyOrder
import java.time.OffsetDateTime
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import mayorSystem.MayorPlugin
import mayorSystem.candidates.ui.AdminSettingsApplyMenu
import mayorSystem.data.CustomPerkRequest
import mayorSystem.data.RequestStatus
import mayorSystem.perks.ui.AdminPerkRequestsMenu
import mayorSystem.security.Perms
import mayorSystem.service.ActionResult
import mayorSystem.util.PaperMainDispatcher
import mayorSystem.system.ui.AdminMenu
import mayorSystem.system.ui.AdminSettingsMenu
import mayorSystem.system.ui.AdminSettingsGeneralMenu
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.ItemMeta

class MenuNavigationTest {
    @Test
    fun `settings links follow permissions and bind the displayed item`() = withMenu(::AdminSettingsMenu) { plugin, player, menu, items ->
        val gui = plugin.gui
        fun render(vararg permissions: String): List<Int> {
            every { player.hasPermission(any<String>()) } answers { firstArg<String>() in permissions }
            menu.open(player)
            return (0 until menu.rows * 9).filter { slot ->
                val button = menu.buttonAt(slot) ?: return@filter false
                assertSame(items[slot], button.item)
                true
            }
        }

        assertEquals(listOf(36), render())
        menu.buttonAt(36)!!.onClick(player, ClickType.LEFT)
        verify(exactly = 1) { gui.open(player, ofType<AdminMenu>()) }
        assertEquals(listOf(10, 36), render(Perms.ADMIN_SYSTEM_TOGGLE))
        menu.buttonAt(10)!!.onClick(player, ClickType.RIGHT)
        verify(exactly = 1) { gui.open(player, ofType<AdminSettingsGeneralMenu>()) }
        verify(exactly = 2) { menu["soundNav"](player) }
        assertEquals(listOf(23, 25, 36), render(Perms.ADMIN_MESSAGING_EDIT))
        assertEquals(listOf(12, 30, 32, 36), render(Perms.ADMIN_GOVERNANCE_EDIT, Perms.ADMIN_PERKS_CATALOG, Perms.ADMIN_NPC_MAYOR))
        assertEquals(listOf(10, 12, 14, 16, 19, 21, 23, 25, 28, 30, 32, 36),
            render(Perms.ADMIN_SETTINGS_EDIT, Perms.ADMIN_PERKS_CATALOG, *Perms.ADMIN_REWARD_PERMS.toTypedArray()))
    }

    @Test
    fun `paging rejects either boundary and reopens the same menu on a valid move`() =
        withMenu(::AdminPerkRequestsMenu) { plugin, player, menu, _ ->
            val gui = plugin.gui
            every { player.hasPermission(Perms.ADMIN_PERKS_REQUESTS) } returns true
            every { plugin.termService.computeNow() } returns (1 to 2)
            every { plugin.store.listRequests(2, RequestStatus.PENDING) } returns List(29) {
                CustomPerkRequest(it, player.uniqueId, "Title", "Description", RequestStatus.PENDING, OffsetDateTime.now())
            }
            menu.open(player)
            menu.buttonAt(46)!!.onClick(player, ClickType.LEFT)
            verify(exactly = 0) { gui.open(player, menu) }
            menu.buttonAt(53)!!.onClick(player, ClickType.RIGHT)
            verify(exactly = 1) { gui.open(player, menu) }
            menu.open(player)
            assertEquals(null, menu.buttonAt(11))
            menu.buttonAt(53)!!.onClick(player, ClickType.LEFT)
            verify(exactly = 1) { gui.open(player, menu) }
            menu.buttonAt(46)!!.onClick(player, ClickType.LEFT)
            verify(exactly = 2) { gui.open(player, menu) }
            verify(exactly = 2) { menu["soundNotAllowed"](player) }
        }

    @Test
    fun `playtime forwards the exact value and reopens after a rejected update`() =
        withMenu(::AdminSettingsApplyMenu) { plugin, player, menu, _ ->
            val gui = plugin.gui
            val settings = plugin.adminUseCases.settings
            every { plugin.settings.applyPlaytimeMinutes } returns 60
            coEvery { settings.updateSettingsConfig(player, any(), any(), any(), any()) } returns ActionResult.Rejected("errors.no_permission")
            menu.open(player)
            menu.buttonAt(11)!!.onClick(player, ClickType.SHIFT_LEFT)
            coVerify(exactly = 1) {
                settings.updateSettingsConfig(player, "apply.playtime_minutes", 360, "admin.settings.playtime_set", mapOf("value" to "360"))
            }
            verifyOrder {
                player.closeInventory()
                gui.open(player, ofType<AdminSettingsApplyMenu>())
            }
            verify(exactly = 1) { player.closeInventory() }
            verify(exactly = 1) { gui.open(player, ofType<AdminSettingsApplyMenu>()) }
        }

    @Test
    fun `name search preserves order and duplicates and gives prefixes priority over substrings`() = withGuiPlugin { plugin, _ ->
        val menu = object : Menu(plugin) {
            override val rows = 3
            override val title = Component.empty()
            override fun draw(player: Player, inv: Inventory) = Unit
            fun search(names: List<String>, filter: String) = filterByName(names, filter) { it }
        }
        val names = listOf("Café", "Émile", "André", "élise", "Émile", "Emil")
        assertSame(names, menu.search(names, "  "))
        assertEquals(listOf("Émile", "élise", "Émile"), menu.search(names, " É "))
        assertEquals(listOf("Émile", "Émile", "Emil"), menu.search(names, "mi"))
        assertEquals(emptyList(), menu.search(names, "xyz"))
    }

    private fun withMenu(
        create: (MayorPlugin) -> Menu,
        check: (MayorPlugin, Player, Menu, Map<Int, ItemStack?>) -> Unit
    ) = withGuiPlugin { plugin, _ ->
        val player = mockk<Player>(relaxed = true)
        every { player.uniqueId } returns UUID.randomUUID()
        every { player.locale() } returns Locale.ENGLISH
        val inventory = mockk<Inventory>()
        val items = mutableMapOf<Int, ItemStack?>()
        every { inventory.setItem(any(), any()) } answers { items[firstArg()] = secondArg() }
        every { inventory.getItem(any()) } answers { items[firstArg()] }
        every { player.openInventory(inventory) } returns mockk()
        val menu = spyk(create(plugin), recordPrivateCalls = true)
        every { menu["soundNav"](player) } returns Unit
        every { inventory.size } returns menu.rows * 9
        every { menu["soundNotAllowed"](player) } returns Unit
        every { menu["soundConfirm"](player) } returns Unit
        every { plugin.scope } returns CoroutineScope(Dispatchers.Unconfined)
        every { plugin.mainDispatcher } returns PaperMainDispatcher(plugin)
        mockkStatic(Bukkit::class, ItemStack::class)
        try {
            every { Bukkit.isPrimaryThread() } returns true
            every { Bukkit.createInventory(null, any<Int>(), any<Component>()) } returns inventory
            every { ItemStack.of(any<Material>(), 1) } answers {
                val meta = mockk<ItemMeta>(relaxed = true)
                mockk<ItemStack> {
                    every { itemMeta } returns meta
                    every { setItemMeta(meta) } returns true
                }
            }
            check(plugin, player, menu, items)
        } finally {
            unmockkStatic(Bukkit::class, ItemStack::class)
        }
    }
}
