package mayorSystem.config

import java.io.InputStreamReader
import org.bukkit.configuration.file.YamlConfiguration
import kotlin.io.path.createTempDirectory
import kotlin.io.path.createTempFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertContains
import kotlin.test.assertTrue

class ConfigDefaultsSyncTest {
    @Test
    fun `migration replaces all obsolete defaults once and preserves custom and unknown values`() {
        val file = createTempFile("legacy-defaults-", ".yml").toFile()
        try {
            val yaml = YamlConfiguration().apply { loadFromString("a: old\nb: old\nc: mine\nd: old\nextra: kept") }
            val defaults = YamlConfiguration().apply { loadFromString("a: first\nb: second\nc: changed") }
            val legacy = listOf("a", "b", "c", "d").associateWith { "old" }
            fun migrate() = ConfigDefaultsSync.migrateLegacyDefaults(
                file, yaml, defaults, java.util.logging.Logger.getAnonymousLogger(), legacy
            )
            assertTrue(migrate())
            assertFalse(migrate())
            val saved = YamlConfiguration.loadConfiguration(file)
            assertEquals(listOf("first", "second", "mine", "old", "kept"),
                listOf("a", "b", "c", "d", "extra").map(saved::getString))
        } finally {
            file.delete()
        }
    }


    @Test
    fun `sync adds missing nested keys`() {
        val defaults = YamlConfiguration().apply {
            set("menus.status.timeline.lore.current_term", "<gray>Current term:</gray> <white>%term%</white>")
            set("menus.status.timeline.lore.next_term", "<gray>Next term:</gray> <white>#%term%</white>")
        }
        val yaml = YamlConfiguration().apply {
            set("menus.status.timeline.lore.next_term", "<gray>Legacy next term</gray>")
        }
        val file = createTempFile("gui-sync-", ".yml").toFile()

        val changed = ConfigDefaultsSync.syncMissingKeys(file, yaml, defaults, null)

        assertTrue(changed)
        val reloaded = YamlConfiguration.loadConfiguration(file)
        assertEquals(
            "<gray>Current term:</gray> <white>%term%</white>",
            reloaded.getString("menus.status.timeline.lore.current_term")
        )
        assertEquals(
            "<gray>Legacy next term</gray>",
            reloaded.getString("menus.status.timeline.lore.next_term")
        )
    }

    @Test
    fun `sync replaces scalar parent with section when defaults require nesting`() {
        val defaults = YamlConfiguration().apply {
            set("menus.status.timeline.lore.current_term", "<gray>Current term:</gray> <white>%term%</white>")
        }
        val yaml = YamlConfiguration().apply {
            set("menus.status.timeline.lore", "<gray>Legacy scalar lore</gray>")
        }
        val file = createTempFile("gui-sync-", ".yml").toFile()

        val changed = ConfigDefaultsSync.syncMissingKeys(file, yaml, defaults, null)

        assertTrue(changed)
        val reloaded = YamlConfiguration.loadConfiguration(file)
        assertTrue(reloaded.isConfigurationSection("menus.status.timeline.lore"))
        assertEquals(
            "<gray>Current term:</gray> <white>%term%</white>",
            reloaded.getString("menus.status.timeline.lore.current_term")
        )
    }

    @Test
    fun `sync fills null values from defaults`() {
        val defaults = YamlConfiguration().apply {
            set("menus.status.timeline.lore.current_term", "<gray>Current term:</gray> <white>%term%</white>")
        }
        val yaml = YamlConfiguration.loadConfiguration(
            """
            menus:
              status:
                timeline:
                  lore:
                    current_term:
            """.trimIndent().reader()
        )
        val file = createTempFile("gui-sync-", ".yml").toFile()

        val changed = ConfigDefaultsSync.syncMissingKeys(file, yaml, defaults, null)

        assertTrue(changed)
        val reloaded = YamlConfiguration.loadConfiguration(file)
        assertEquals(
            "<gray>Current term:</gray> <white>%term%</white>",
            reloaded.getString("menus.status.timeline.lore.current_term")
        )
    }

    @Test
    fun `sync returns false when defaults are empty`() {
        val defaults = YamlConfiguration()
        val yaml = YamlConfiguration()
        val file = createTempFile("gui-sync-", ".yml").toFile()

        val changed = ConfigDefaultsSync.syncMissingKeys(file, yaml, defaults, null)

        assertFalse(changed)
    }

    @Test
    fun `sync keeps in-memory defaults when save fails`() {
        val defaults = YamlConfiguration().apply {
            set("menus.status.title", "<gold>Status</gold>")
        }
        val yaml = YamlConfiguration()
        val directoryPath = createTempDirectory("gui-sync-dir-").toFile()

        val changed = ConfigDefaultsSync.syncMissingKeys(directoryPath, yaml, defaults, null)

        assertFalse(changed)
        assertEquals("<gold>Status</gold>", yaml.getString("menus.status.title"))
        directoryPath.deleteRecursively()
    }

    @Test
    fun `bundled config ships hardened storage defaults`() {
        val stream = javaClass.classLoader.getResourceAsStream("config.yml")
        assertNotNull(stream)

        val yaml = stream.use {
            YamlConfiguration.loadConfiguration(InputStreamReader(it, Charsets.UTF_8))
        }

        assertFalse(yaml.getBoolean("data.store.sqlite.async_writes", true))
        assertTrue(yaml.getBoolean("data.store.sqlite.strict", false))
        assertEquals("CHANGE_ME", yaml.getString("data.store.mysql.user"))
        assertEquals("CHANGE_ME", yaml.getString("data.store.mysql.password"))
        assertTrue(yaml.getBoolean("data.store.mysql.use_ssl", false))
        assertEquals("", yaml.getString("data.store.mysql.params"))
        assertEquals(0.9, yaml.getDouble("hologram.leaderboard.switching_y_offset"), 0.0001)
    }

    @Test
    fun `bundled defaults use display name placeholders by default`() {
        val configStream = javaClass.classLoader.getResourceAsStream("config.yml")
        val messagesStream = javaClass.classLoader.getResourceAsStream("messages.yml")
        assertNotNull(configStream)
        assertNotNull(messagesStream)

        val config = configStream.use {
            YamlConfiguration.loadConfiguration(InputStreamReader(it, Charsets.UTF_8))
        }
        val messages = messagesStream.use {
            YamlConfiguration.loadConfiguration(InputStreamReader(it, Charsets.UTF_8))
        }

        assertContains(
            config.getStringList("election.broadcast.vote.chat_lines").first(),
            "%player_display_name%"
        )
        assertContains(
            config.getString("election.broadcast.vote.title").orEmpty(),
            "%candidate_display_name%"
        )
        assertContains(
            config.getStringList("election.broadcast.apply.chat_lines").first(),
            "%player_display_name%"
        )
        assertContains(
            config.getStringList("election.broadcast.elected.chat_lines")[1],
            "%mayor_display_name%"
        )
        assertContains(
            config.getStringList("hologram.leaderboard.lines")[4],
            "%mayorsystem_leaderboard_1_display_name%"
        )
        assertContains(
            messages.getStringList("hologram.leaderboard.lines")[4],
            "%mayorsystem_leaderboard_1_display_name%"
        )
    }
}
