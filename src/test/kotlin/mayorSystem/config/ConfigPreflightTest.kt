package mayorSystem.config

import java.io.File
import java.nio.file.Path
import java.util.logging.Logger
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import mayorSystem.MayorPlugin
import mayorSystem.data.MayorStore
import mayorSystem.platform.paper.MayorRuntime
import mayorSystem.service.ActionResult
import mayorSystem.util.PaperMainDispatcher
import org.bukkit.Bukkit
import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.io.TempDir

class ConfigPreflightTest {
    @TempDir
    lateinit var directory: Path

    private fun file(name: String): File = directory.resolve(name).toFile()

    private fun preflight() = ConfigPreflight(directory.toFile()) { javaClass.getResourceAsStream("/$it") }

    @Test
    fun `existing plugin reload entry points retain their JVM signatures`() {
        for (owner in listOf(MayorPlugin::class.java, MayorRuntime::class.java)) {
            owner.getMethod("reloadEverything")
            owner.getMethod("reloadDisplaySettingsFromDisk")
            owner.getMethod("reloadEverythingVerified", kotlin.coroutines.Continuation::class.java)
        }
        Class.forName("mayorSystem.platform.paper.ConfigBootstrap").getMethod("syncConfigDefaults")
    }

    @Test
    fun `bundled files validate and a dry run writes nothing`() {
        for (name in listOf("config.yml", "messages.yml", "gui.yml")) {
            file(name).writeText(javaClass.getResource("/$name")!!.readText())
        }
        val contents = directory.toFile().listFiles()!!.associateWith(File::readText)
        assertIs<ConfigPreflight.Ready>(preflight().prepare())
        contents.forEach { (file, original) -> assertEquals(original, file.readText()) }
    }

    @Test
    fun `all malformed files are reported without YAML excerpts or repairs`() {
        val bad = "broken: [contains-private-value"
        val names = listOf("config.yml", "messages.yml", "gui.yml", "lang/fr_ca.yml")
        file("lang").mkdir()
        names.forEach { file(it).writeText(bad) }

        val rejected = assertIs<ConfigPreflight.Invalid>(preflight().prepare())
        assertEquals(names.toSet(), rejected.issues.map { it.file }.toSet())
        assertFalse(rejected.issues.toString().contains("contains-private-value"))
        names.forEach { assertEquals(bad, file(it).readText()) }
    }

    @Test
    fun `invalid known values and menu size violations are rejected`() {
        file("config.yml").writeText(
            """
            term:
              length: PT0S
            data:
              store:
                mysql:
                  port: private-value
            """.trimIndent()
        )
        file("messages.yml").writeText("admin:\n  validation:\n    passed: {wrong: shape}\n")
        file("gui.yml").writeText("layouts:\n  vote_confirm: [[2, 27]]\n  main: [[0, 1], [1, 2]]\n")
        val rejected = assertIs<ConfigPreflight.Invalid>(preflight().prepare())
        assertEquals(
            setOf("term.length", "data.store.mysql.port", "admin.validation.passed", "layouts.vote_confirm", "layouts.main"),
            rejected.issues.map { it.path }.toSet()
        )
        assertFalse(rejected.issues.toString().contains("private-value"))
    }

    @Test
    fun `live settings cannot persist a zero length term`() = runBlocking {
        val plugin = mockk<MayorPlugin>(relaxed = true)
        val config = YamlConfiguration().apply { set("term.length", "P14D") }
        every { plugin.config } returns config
        every { plugin.mainDispatcher } returns PaperMainDispatcher(plugin)
        every { plugin.actionCoordinator } returns mayorSystem.service.ActionCoordinator()
        mockkStatic(Bukkit::class)
        try {
            every { Bukkit.isPrimaryThread() } returns true
            val outcome = mayorSystem.application.usecase.AdminActionSupport(plugin)
                .updateConfig(null, "term.length", "PT0S", reload = false)
            assertIs<ActionResult.Rejected>(outcome)
            assertEquals("P14D", config.getString("term.length"))
            verify(exactly = 0) { plugin.saveConfig() }
        } finally {
            unmockkStatic(Bukkit::class)
        }
    }

    @Test
    fun `runtime arithmetic must be representable before reload`() {
        for (settings in listOf(
            "  first_term_start: '2020-01-01T00:00:00Z'\n  length: PT0.001S\n  vote_window: PT0S",
            "  first_term_start: '-999999999-01-01T00:00:00Z'",
            "  length: P60000000000D\n  vote_window: P60000000000D\n  election_after_term_end: true"
        )) {
            file("config.yml").writeText("term:\n$settings")
            assertIs<ConfigPreflight.Invalid>(preflight().prepare())
        }
    }

    @Test
    fun `partial translations and legacy settings use their normal fallbacks`() {
        file("config.yml").writeText(
            """
            title:
              username_group_enabled: false
              username_group: old_rank
            election:
              broadcast:
                mode: NONE
                no_candidates:
                  chat: Legacy announcement
            """.trimIndent()
        )
        file("lang").mkdir()
        file("lang/fr.yml").writeText("menus:\n  main:\n    title: Bonjour\n")
        file("gui.yml").writeText("menus:\n  main:\n    title: 123\nlayouts:\n  vote_confirm: [[1, 26]]\n")
        val result = assertIs<ConfigPreflight.Ready>(preflight().prepare())
        assertFalse(result.settings.displayReward.rank.enabled)
        assertEquals("old_rank", result.settings.displayReward.rank.luckPermsGroup)
        assertEquals(listOf("Legacy announcement"), result.config.getStringList("election.broadcast.no_candidates.chat_lines"))
        assertTrue(result.settings.termLength.toDays() > 0)
        assertEquals("Bonjour", result.gui.languages.getValue("fr").getString("menus.main.title"))
        assertFalse(file("messages.yml").exists())
    }

    @Test
    fun `full reload retires the former hologram before installing the next name`() = runBlocking {
        val plugin = mockk<MayorPlugin>(relaxed = true)
        every { plugin.dataFolder } returns directory.toFile()
        every { plugin.getResource(any()) } answers { javaClass.getResourceAsStream("/${firstArg<String>()}") }
        val config = org.bukkit.configuration.file.YamlConfiguration()
        config.set("hologram.leaderboard.name", "A")
        config.set("hologram.leaderboard.update_interval_ticks", 0)
        every { plugin.config } returns config
        every { plugin.isReady() } returns false
        val runtime = MayorRuntime(plugin)
        runtime.services.mainDispatcher = PaperMainDispatcher(plugin)
        runtime.services.scope = this
        runtime.services.termService = mockk(relaxed = true)
        runtime.services.gui = mockk(relaxed = true)
        runtime.services.settings = Settings.from(config)
        val board = mayorSystem.hologram.LeaderboardHologramService(plugin)
        runtime.services.leaderboardHologram = board
        val provider = mockk<mayorSystem.hologram.LeaderboardHologramProvider>(relaxed = true)
        every { provider.isAvailable(plugin) } returns true
        board.javaClass.getDeclaredField("provider").apply {
            isAccessible = true
            set(board, provider)
        }
        every { plugin.installConfig(any()) } answers {
            config.set("hologram.leaderboard.name", firstArg<org.bukkit.configuration.file.FileConfiguration>().getString("hologram.leaderboard.name"))
            error("Stop at the configuration boundary")
        }
        mockkStatic(Bukkit::class)
        try {
            every { Bukkit.isPrimaryThread() } returns true
            for ((previous, next) in listOf("A" to "B", "B" to "C")) {
                board.setActive(true)
                file("config.yml").writeText("hologram:\n  leaderboard:\n    name: $next\nelection:\n  hide_live_results: ${next == "C"}")
                runtime.reloadEverythingVerified()
                assertEquals(next, config.getString("hologram.leaderboard.name"))
                verify(exactly = 1) { provider.remove(previous) }
            }
        } finally {
            unmockkStatic(Bukkit::class)
        }
    }

    @Test
    fun `rejected full reload leaves each live authority installed`() = runBlocking {
        val plugin = mockk<MayorPlugin>()
        val caller = Thread.currentThread()
        every { plugin.dataFolder } returns directory.toFile()
        every { plugin.getResource(any()) } answers {
            assertNotSame(caller, Thread.currentThread())
            javaClass.getResourceAsStream("/${firstArg<String>()}")
        }
        every { plugin.configRevision } returns 0
        every { plugin.logger } returns Logger.getAnonymousLogger().apply { useParentHandlers = false }
        val active = assertIs<ConfigPreflight.Ready>(preflight().prepare())
        val settings = active.settings
        val messages = Messages(plugin, active.messages, active.messageDefaults)
        val gui = GuiTexts(plugin, active.gui)
        val store = mockk<MayorStore>()
        val runtime = MayorRuntime(plugin)
        runtime.services.mainDispatcher = PaperMainDispatcher(plugin)
        runtime.services.scope = this
        runtime.services.settings = settings
        runtime.services.messages = messages
        runtime.services.guiTexts = gui
        runtime.services.store = store

        mockkStatic(Bukkit::class)
        try {
            every { Bukkit.isPrimaryThread() } returns true
            val denied = runtime.validateConfiguration { false }
            assertEquals("errors.no_permission", assertIs<ActionResult.Rejected>(denied).key)
            verify(exactly = 0) { plugin.getResource(any()) }
            var authorizationChecks = 0
            val revoked = runtime.validateConfiguration { ++authorizationChecks == 1 }
            assertEquals("errors.no_permission", assertIs<ActionResult.Rejected>(revoked).key)

            var checks = 0
            val blocked = runtime.reloadEverythingVerified("term.length" to "P5D", authorized = {
                if (++checks == 3) file("config.yml").mkdir()
                true
            })
            assertIs<ActionResult.Failure>(blocked)
            assertSame(settings, runtime.services.settings)
            assertSame(store, runtime.services.store)
            assertTrue(file("config.yml").delete())

            file("lang").mkdir()
            val badFiles = mapOf(
                "config.yml" to "term:\n  length: PT0S",
                "messages.yml" to "invalid: [",
                "gui.yml" to "layouts:\n  vote_confirm: [[0, 27]]",
                "lang/fr.yml" to "invalid: ["
            )
            for ((name, content) in badFiles) {
                val source = file(name)
                source.writeText(content)
                val outcome = runtime.reloadEverythingVerified(beforeApply = { error("Rejected input reached the apply boundary") })
                assertEquals("admin.validation.failed", assertIs<ActionResult.Rejected>(outcome).key)
                var refreshed = false
                runtime.reloadDisplaySettingsFromDisk({ true }) { refreshed = true }
                coroutineContext[kotlinx.coroutines.Job]!!.children.toList().forEach { it.join() }
                assertFalse(refreshed)
                assertSame(settings, runtime.services.settings)
                assertSame(messages, runtime.services.messages)
                assertSame(gui, runtime.services.guiTexts)
                assertSame(store, runtime.services.store)
                assertEquals(content, source.readText())
                assertTrue(source.delete())
            }
        } finally {
            unmockkStatic(Bukkit::class)
        }
        verify(exactly = 0) { plugin.installConfig(any()) }
        verify(exactly = 0) { store.shutdown() }
    }
}
