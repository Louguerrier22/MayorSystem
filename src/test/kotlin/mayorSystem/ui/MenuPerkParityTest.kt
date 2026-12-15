package mayorSystem.ui

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import mayorSystem.perks.PerkDef
import mayorSystem.perks.PerkOrigin
import mayorSystem.perks.PerkService
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.ItemMeta
import org.bukkit.inventory.meta.PotionMeta
import org.bukkit.potion.PotionType

class MenuPerkParityTest {
    @Test
    fun `potion metadata preserves supported prefixes and the profile-only resistance variant`() {
        val variants = listOf(
            Triple(Material.POTION, "SPEED_2", PotionType.SWIFTNESS),
            Triple(Material.SPLASH_POTION, "jump_boost", PotionType.LEAPING),
            Triple(Material.LINGERING_POTION, "jump", PotionType.LEAPING),
            Triple(Material.POTION, "night_vision", PotionType.NIGHT_VISION),
            Triple(Material.POTION, "fire_resistance", PotionType.FIRE_RESISTANCE),
            Triple(Material.POTION, "water_breathing", PotionType.WATER_BREATHING),
            Triple(Material.POTION, "slow_falling", PotionType.SLOW_FALLING),
            Triple(Material.POTION, "luck", PotionType.LUCK),
            Triple(Material.POTION, "strength", PotionType.STRENGTH),
            Triple(Material.POTION, "regeneration", PotionType.REGENERATION)
        )
        for ((material, perk, type) in variants) {
            assertPotion(material, perk, false, type)
            assertPotion(material, perk, true, type)
        }
        assertPotion(Material.POTION, "RESISTANCE_2", true, PotionType.TURTLE_MASTER)
        assertPotion(Material.POTION, "RESISTANCE_2", false, null)
        assertPotion(Material.POTION, "custom:12", true, null)
        assertPotion(Material.ANVIL, "speed", true, null)

        val item = mockk<ItemStack>()
        every { item.itemMeta } returns mockk<ItemMeta>()
        assertSame(item, item.withPerkPotion(Material.POTION, "speed", false))
        verify(exactly = 0) { item.setItemMeta(any()) }
    }

    @Test
    fun `perk cards resolve text per viewer and append a spacer only when they have a footer`() = withGuiPlugin { plugin, _ ->
        val first = mockk<Player>()
        val second = mockk<Player>()
        val perk = PerkDef(
            id = "test",
            displayNameMm = "%viewer_name%",
            loreMm = listOf("%viewer_lore%", "Shared text"),
            icon = Material.PAPER,
            onStart = emptyList(),
            onEnd = emptyList(),
            sectionId = "test",
            origin = PerkOrigin.INTERNAL
        )
        val perks = mockk<PerkService>()
        every { plugin.perks } returns perks
        every { perks.resolveText(first, perk.displayNameMm) } returns "First"
        every { perks.resolveText(second, perk.displayNameMm) } returns "Second"
        every { perks.resolveLore(first, perk.loreMm) } returns listOf("First lore", "Shared text")
        every { perks.resolveLore(second, perk.loreMm) } returns listOf("Second lore", "Shared text")
        val menu = object : Menu(plugin) {
            override val rows = 4
            override val title = Component.empty()
            override fun draw(player: Player, inv: Inventory) = Unit
        }

        val name = slot<Component>()
        val lore = slot<List<Component>>()
        val meta = mockk<ItemMeta>()
        every { meta.displayName(capture(name)) } returns Unit
        every { meta.lore(capture(lore)) } returns Unit
        val item = mockk<ItemStack>()
        every { item.itemMeta } returns meta
        every { item.setItemMeta(meta) } returns true
        val plain = PlainTextComponentSerializer.plainText()

        mockkStatic(ItemStack::class)
        try {
            every { ItemStack.of(Material.PAPER, 1) } returns item
            menu.perkIcon(menu.perkMenuItem(first, perk), "<green>[x]</green> ", listOf("Selected", "1/2"))
            assertEquals("[x] First", plain.serialize(name.captured))
            assertEquals(listOf("First lore", "Shared text", "", "Selected", "1/2"), lore.captured.map(plain::serialize))

            menu.perkIcon(menu.perkMenuItem(second, perk))
            assertEquals("Second", plain.serialize(name.captured))
            assertEquals(listOf("Second lore", "Shared text"), lore.captured.map(plain::serialize))
        } finally {
            unmockkStatic(ItemStack::class)
        }
    }

    @Test
    fun `bordered inventories and centered rows keep their native slots at page boundaries`() {
        assertEquals(emptyList(), borderedContentSlots(2))
        assertEquals((10..16).toList(), borderedContentSlots(3))
        assertEquals((10..16) + (19..25) + (28..34) + (37..43), borderedContentSlots(6))
        assertEquals(
            listOf(emptyList(), listOf(13), listOf(12, 14), listOf(11, 13, 15)),
            (0..3).map(::centeredToolSlots)
        )
        assertEquals(
            listOf(emptyList(), listOf(22), listOf(21, 23), listOf(21, 22, 23), listOf(20, 21, 23, 24), (20..24).toList()),
            (0..5).map(::profilePerkSlots)
        )
        assertEquals(5, PROFILE_PERKS_PER_PAGE)
        assertEquals(listOf(1, 1, 1, 2, 2, 3), listOf(0, 1, 5, 6, 10, 11).map { menuPageCount(it, 5) })
    }

    private fun assertPotion(material: Material, perk: String, profile: Boolean, type: PotionType?) {
        val meta = mockk<PotionMeta>(relaxed = true)
        val item = mockk<ItemStack>()
        every { item.itemMeta } returns meta
        every { item.setItemMeta(meta) } returns true
        assertSame(item, item.withPerkPotion(material, perk, profile))
        if (type == null) {
            verify(exactly = 0) { meta.setBasePotionType(any()) }
            verify(exactly = 0) { item.setItemMeta(any()) }
        } else {
            verify(exactly = 1) { meta.setBasePotionType(type) }
            verify(exactly = 1) { item.setItemMeta(meta) }
        }
    }
}
