package mayorSystem.ui

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.UUID
import java.util.logging.Logger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import mayorSystem.MayorPlugin
import mayorSystem.config.GuiTexts
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack

class MenuPresentationTest {
    @Test
    fun `broken layout at first load preserves valid menu labels`() = withGuiPlugin { plugin, dir ->
        File(dir, "layouts").mkdir()
        File(dir, "layouts/main.yml").writeText("groups: [[0, 45]]")
        val fresh = GuiTexts(plugin)
        assertEquals("Custom", fresh.get("menus.main.title"))
        assertEquals(emptyMap(), fresh.layout("main", 45))
    }

    @Test
    fun `old server scalar and mixed lore keep their pre-translation behavior`() = withGuiPlugin { plugin, dir ->
        File(dir, "gui.yml").writeText("menus:\n  main:\n    title: 123\n    extra: [one, 2, three]\n")
        plugin.guiTexts.reload()
        assertEquals("123", plugin.guiTexts.get("menus.main.title"))
        assertEquals(listOf("one", "three"), plugin.guiTexts.getList("menus.main.extra"))
    }

    @Test
    fun `discovery shortcuts ship with labels and lore and keep custom campaign names`() = withGuiPlugin { plugin, dir ->
        File(dir, "gui.yml").writeText("menus:\n  main:\n    candidate:\n      name: My local profile\n")
        plugin.guiTexts.reload()
        assertEquals("My local profile", plugin.guiTexts.get("menus.main.candidate.name"))
        for (path in listOf("main.compare", "main.history", "main.hall", "main.reminders_on", "main.reminders_off",
            "admin_monitoring.doctor", "admin_monitoring.performance", "admin_election.simulate", "admin_debug.validate")) {
            val key = "menus.$path"
            kotlin.test.assertTrue(plugin.guiTexts.getList("$key.lore").isNotEmpty(), key)
            kotlin.test.assertTrue(plugin.guiTexts.get("$key.name").contains("<"), key)
        }
    }

    @Test
    fun `every inventory registers a unique layout and all literal text keys exist`() {
        val config = org.bukkit.configuration.file.YamlConfiguration().apply { load(File("src/main/resources/gui.yml")) }
        val ids = mutableListOf<String>()
        val registration = Regex(""": Menu\(plugin, "(\w+)"\)""")
        val lookup = Regex("""\bg[cl]?\(\s*"(menus\.[\w.]+)"\s*[,)]""")
        File("src/main/kotlin/mayorSystem").walkTopDown().filter { it.name.endsWith("Menu.kt") }.forEach { file ->
            val code = file.readText()
            ids += registration.findAll(code).map { it.groupValues[1] }
            lookup.findAll(code).forEach {
                val path = it.groupValues[1]
                kotlin.test.assertTrue(config.contains(path), "${file.name} needs $path")
            }
        }
        assertEquals(mayorSystem.config.GuiLayouts.sizes.keys.sorted(), ids.sorted())
        for (id in listOf("mayor_profile", "candidate_perks_view")) {
            for (suffix in listOf("unknown_perk.name", "unknown_perk.lore.id", "unknown_perk.lore.reason")) {
                kotlin.test.assertTrue(config.isString("menus.$id.$suffix"), "$id needs $suffix")
            }
        }
        for (id in ids) {
            kotlin.test.assertTrue(config.isString("menus.$id.title"), id)
        }
    }

    @Test
    fun `locale overrides fall through per key and reload never rewrites translations`() = withGuiPlugin { plugin, dir ->
        val lang = File(dir, "lang").apply { mkdirs() }
        val french = File(lang, "fr.yml").apply {
            writeText("menus:\n  main:\n    title: Bonjour %name%\n    lines: [un, deux]\n")
        }
        val canadian = File(lang, "fr_ca.yml").apply {
            writeText("menus:\n  main:\n    title: Salut %name%\n")
        }
        val texts = plugin.guiTexts
        texts.reload()
        val args = mapOf("name" to "Alex")
        assertEquals("Salut Alex", texts.get("menus.main.title", args, Locale.CANADA_FRENCH))
        assertEquals("Bonjour Alex", texts.get("menus.main.title", args, Locale.FRANCE))
        assertEquals(listOf("un", "deux"), texts.getList("menus.main.lines", args, Locale.CANADA_FRENCH))
        assertEquals("Custom", texts.get("menus.main.title", args, Locale.JAPAN))
        assertEquals("Custom", texts.get("menus.main.title"))
        assertEquals("<yellow>Settings</yellow>", texts.get("menus.admin.settings"))
        canadian.writeText("menus: [")
        texts.reload()
        assertEquals("Bonjour Alex", texts.get("menus.main.title", args, Locale.CANADA_FRENCH))
        assertEquals("menus: [", canadian.readText())
        assertEquals(4, french.readLines().size)
        val base = File(dir, "gui.yml")
        kotlin.test.assertContains(base.readText(), "unknown: keep")
        base.writeText("menus: [")
        texts.reload()
        assertEquals("Custom", texts.get("menus.main.title"))
        assertEquals("menus: [", base.readText())
    }

    @Test
    fun `render moves icons with actions and ignores the whole invalid layout on reopen`() = withGuiPlugin { plugin, dir ->
        val player = mockk<Player>(relaxed = true)
        every { player.uniqueId } returns UUID.randomUUID()
        every { player.locale() } returns Locale.FRENCH
        val items = mutableMapOf<Int, ItemStack?>()
        val inventory = mockk<Inventory>()
        every { player.openInventory(inventory) } returns mockk()
        every { inventory.size } returns 27
        every { inventory.getItem(any()) } answers { items[firstArg()] }
        every { inventory.setItem(any(), any()) } answers { items[firstArg()] = secondArg() }
        val first = mockk<ItemStack>()
        val second = mockk<ItemStack>()
        var clicked = 0
        val menu = object : Menu(plugin, "main") {
            override val rows = 3
            override val title get() = gc("menus.main.title")
            override fun draw(player: Player, inv: Inventory) {
                inv.setItem(10, first)
                inv.setItem(11, second)
                set(10, first) { _ ->
                    clicked = 10
                    overrideClickSound(UiClickSound.NONE)
                }
                set(11, second) { _ -> clicked = 11 }
            }
        }
        File(dir, "lang").mkdirs()
        File(dir, "lang/fr.yml").writeText("menus:\n  main:\n    title: Accueil\nlayouts:\n  main: [[10, 14]]")
        fun render(layout: String) {
            File(dir, "gui.yml").writeText("layouts:\n  main: $layout\n")
            plugin.guiTexts.reload()
            items.clear()
            menu.open(player)
        }
        mockkStatic(Bukkit::class)
        try {
            every { Bukkit.createInventory(null, 27, any<Component>()) } answers {
                assertEquals("Accueil", PlainTextComponentSerializer.plainText().serialize(thirdArg()))
                inventory
            }
            render("[[10, 11, 12]]")
            assertNull(items[10])
            assertNull(menu.buttonAt(10))
            assertSame(first, items[11])
            assertSame(second, items[12])
            menu.buttonAt(11)!!.onClick(player, ClickType.LEFT)
            assertEquals(10, clicked)
            val original = menu.buttonAt(11)
            every { player.openInventory(inventory) } returns null
            render("[[10, 12]]")
            assertSame(original, menu.buttonAt(11), "A cancelled redraw must keep the visible layout's actions")
            every { player.openInventory(inventory) } returns mockk()
            for (bad in listOf("[[10, 11], [11, 12]]", "[[10, 27]]", "[[10, -1]]", "[[10, x]]", "[[10]]", "[]")) {
                render(bad)
                assertSame(first, items[10])
                assertSame(second, menu.buttonAt(11)?.item)
                assertNull(menu.buttonAt(12))
            }
            File(dir, "layouts").mkdir()
            val custom = File(dir, "layouts/main.yml")
            custom.writeText("groups: [[10, 12]]")
            render("[]")
            assertSame(first, items[12])
            clicked = -1
            menu.buttonAt(12)!!.onClick(player, ClickType.LEFT)
            assertEquals(10, clicked)
            custom.writeText("groups: [[10, 10]]")
            render("[]")
            assertSame(first, items[12])
        } finally {
            unmockkStatic(Bukkit::class)
        }
    }
}

internal fun withGuiPlugin(block: (MayorPlugin, File) -> Unit) {
    val dir = Files.createTempDirectory("mayor-gui").toFile()
    try {
        val plugin = mockk<MayorPlugin>(relaxed = true)
        every { plugin.dataFolder } returns dir
        every { plugin.logger } returns Logger.getAnonymousLogger().apply { useParentHandlers = false }
        every { plugin.settings.applyTitleTokens(any()) } answers { firstArg() }
        every { plugin.getResource("gui.yml") } answers { MenuPresentationTest::class.java.getResourceAsStream("/gui.yml") }
        File(dir, "gui.yml").writeText("menus:\n  main:\n    title: Custom\nunknown: keep\n")
        every { plugin.guiTexts } returns GuiTexts(plugin)
        block(plugin, dir)
    } finally {
        dir.deleteRecursively()
    }
}
