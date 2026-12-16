package mayorSystem.hologram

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
import mayorSystem.MayorPlugin
import mayorSystem.config.Messages
import mayorSystem.config.Settings
import mayorSystem.data.CandidateEntry
import mayorSystem.data.CandidateStatus
import mayorSystem.elections.TermTimes
import mayorSystem.elections.TermService
import mayorSystem.messaging.MiniMessageSafety
import mayorSystem.service.NoDisplayRewardTagResolver
import mayorSystem.service.PlayerDisplayNameService
import mayorSystem.showcase.ShowcaseMode
import mayorSystem.showcase.ShowcaseService
import mayorSystem.showcase.ShowcaseTarget
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.configuration.file.YamlConfiguration

class LeaderboardHologramServiceTest {

    @Test
    fun `rename and privacy activation clear the old board before loading a new store`() {
        val config = YamlConfiguration()
        config.set("hologram.leaderboard.name", "original")
        config.set("hologram.leaderboard.update_interval_ticks", 0)
        val plugin = mockPlugin(config)
        every { plugin.isReady() } returns false
        val service = LeaderboardHologramService(plugin)
        val provider = mockk<LeaderboardHologramProvider>(relaxed = true)
        every { provider.isAvailable(plugin) } returns true
        LeaderboardHologramService::class.java.getDeclaredField("provider").apply {
            isAccessible = true
            set(service, provider)
        }
        service.setActive(true)
        service.beforeSettingsChange(false, "original")
        verify(exactly = 0) { provider.remove(any()) }
        service.beforeSettingsChange(false, "renamed")
        verify(exactly = 1) { provider.remove("original") }
        config.set("hologram.leaderboard.name", "renamed")
        service.setActive(true)
        service.beforeSettingsChange(true, "renamed")
        verify(exactly = 1) { provider.remove("renamed") }
        service.setActive(true)
        service.beforeSettingsChange(true, "new-name")
        verify(exactly = 2) { provider.remove("renamed") }
        verify(exactly = 0) { provider.remove("new-name") }
    }

    @BeforeTest
    fun setUpBukkit() {
        mockkStatic(Bukkit::class)
    }

    @AfterTest
    fun tearDownBukkit() {
        unmockkStatic(Bukkit::class)
    }

    @Test
    fun `leaderboard hologram placeholders support display names`() {
        val plugin = mockPlugin()
        val uuid = UUID.fromString("00000000-0000-0000-0000-000000000123")
        val entry = CandidateEntry(uuid, "Alice <Builder>", CandidateStatus.ACTIVE)
        val service = LeaderboardHologramService(plugin)
        val online = mockk<org.bukkit.entity.Player>(relaxed = true)
        val displayNames = PlayerDisplayNameService(plugin, NoDisplayRewardTagResolver)

        every { plugin.playerDisplayNames } returns displayNames
        every { online.name } returns "Citizen Alice"
        every { Bukkit.getPlayer(uuid) } returns online

        val method = LeaderboardHologramService::class.java.getDeclaredMethod(
            "applyMayorPlaceholders",
            String::class.java,
            Int::class.javaPrimitiveType,
            List::class.java,
            Int::class.javaPrimitiveType,
            TermTimes::class.java
        ).apply { isAccessible = true }

        val rendered = method.invoke(
            service,
            "<gold>%mayorsystem_leaderboard_1_name%|%mayorsystem_leaderboard_1_display_name%</gold>",
            0,
            listOf(entry to 7),
            1,
            null
        ) as String

        assertEquals("<gold>Alice \\<Builder>|Citizen Alice</gold>", rendered)
    }

    @Test
    fun `showcase locations preserve coordinates and rotation under separate existing keys`() {
        val config = YamlConfiguration()
        val world = mockk<World>()
        every { world.name } returns "town"
        every { Bukkit.getWorld("town") } returns world
        val npc = Location(world, 12.5, 61.0, -8.0, 85f, -14f)
        val board = Location(world, 9.0, 64.1, 0.0, 3.5f, 22f)
        ShowcaseTarget.NPC.writeLocation(config, npc)
        ShowcaseTarget.HOLOGRAM.writeLocation(config, board)
        assertEquals("town", config.getString("npc.mayor.world"))
        assertEquals(22.0, config.getDouble("hologram.leaderboard.pitch"))
        assertEquals(npc, ShowcaseTarget.NPC.readLocation(config))
        assertEquals(board, ShowcaseTarget.HOLOGRAM.readLocation(config))
        every { Bukkit.getWorld("town") } returns null
        assertEquals(null, ShowcaseTarget.NPC.readLocation(config))
    }

    @Test
    fun `legacy switching offset defaults are normalized to npc midpoint`() {
        val config = YamlConfiguration().apply {
            set("hologram.leaderboard.switching_y_offset", 2.8)
            set("npc.mayor.world", "world")
            set("npc.mayor.x", 10.0)
            set("npc.mayor.y", 64.0)
            set("npc.mayor.z", -4.0)
            set("npc.mayor.yaw", 0.0)
            set("npc.mayor.pitch", 0.0)
        }
        val plugin = mockPlugin(config)
        val showcase = mockk<ShowcaseService>()
        val world = mockk<World>(relaxed = true)
        val service = LeaderboardHologramService(plugin)

        every { plugin.showcase } returns showcase
        every { showcase.mode() } returns ShowcaseMode.SWITCHING
        every { Bukkit.getWorld("world") } returns world

        val method = LeaderboardHologramService::class.java.getDeclaredMethod("resolveLocation")
            .apply { isAccessible = true }
        val location = method.invoke(service) as org.bukkit.Location

        assertEquals(64.9, location.y, 0.0001)
        assertTrue(location.world === world)
    }

    @Test
    fun `individual hologram spawn anchor uses the same switching offset`() {
        val config = YamlConfiguration().apply {
            set("hologram.leaderboard.switching_y_offset", 0.9)
        }
        val plugin = mockPlugin(config)
        val world = mockk<World>(relaxed = true)
        val service = LeaderboardHologramService(plugin)

        val method = LeaderboardHologramService::class.java.getDeclaredMethod("toHologramAnchor", Location::class.java)
            .apply { isAccessible = true }
        val location = method.invoke(service, Location(world, 10.0, 64.0, -4.0, 0f, 0f)) as Location

        assertEquals(64.9, location.y, 0.0001)
        assertTrue(location.world === world)
    }

    @Test
    fun `leaderboard hologram uses config lines when messages are still bundled defaults`() {
        val config = YamlConfiguration().apply {
            set("hologram.leaderboard.closed_lines", listOf("<red>Config wins</red>"))
        }
        val plugin = mockPlugin(config)
        val messages = mockk<Messages>()
        val termService = mockk<TermService>()
        val service = LeaderboardHologramService(plugin)

        every { plugin.messages } returns messages
        every { plugin.termService } returns termService
        every { messages.hasCustomValue("hologram.leaderboard.lines") } returns false
        every { messages.hasCustomValue("hologram.leaderboard.closed_lines") } returns false
        every { termService.computeCached(any()) } returns (-1 to -1)

        val method = LeaderboardHologramService::class.java.getDeclaredMethod("buildLines")
            .apply { isAccessible = true }
        val lines = method.invoke(service) as List<*>

        assertEquals(listOf("<red>Config wins</red>"), lines)
    }

    @Test
    fun `Decent receives MiniMessage source on create and update`() {
        val hook = spyk(DecentHologramsHook())
        val original = listOf("<gold>Alice \\<Builder></gold>", "")
        val updated = listOf("<bold>Bob \\<Builder</bold>", "")

        assertProviderReceivesSource(hook, original, updated)
    }

    @Test
    fun `Fancy receives MiniMessage source on create and update`() {
        val hook = spyk(FancyHologramsHook())
        val original = listOf("<gold>Alice \\<Builder></gold>", "")
        val updated = listOf("<bold>Bob \\<Builder</bold>", "")

        assertProviderReceivesSource(hook, original, updated)
    }

    @Test
    fun `Decent preserves literal angle brackets and configured formatting`() {
        val hook = DecentHologramsHook()
        val formatLine = DecentHologramsHook::class.java.getDeclaredMethod("formatLine", String::class.java)
            .apply { isAccessible = true }
        val name = MiniMessageSafety.escapeUntrustedMiniMessage("Alice <Builder>")
        val incomplete = MiniMessageSafety.escapeUntrustedMiniMessage("Bob <Builder")

        assertEquals("\u00a76Alice <Builder>", formatLine.invoke(hook, "<gold>$name</gold>"))
        assertEquals("Bob <Builder", formatLine.invoke(hook, incomplete))
        assertEquals(" ", formatLine.invoke(hook, "  "))
    }

    private fun assertProviderReceivesSource(
        hook: LeaderboardHologramProvider,
        original: List<String>,
        updated: List<String>
    ) {
        val config = YamlConfiguration().apply {
            set("hologram.leaderboard.closed_lines", original)
            set("hologram.leaderboard.world", "world")
            set("hologram.leaderboard.update_interval_ticks", 0L)
        }
        val plugin = mockPlugin(config)
        val world = mockk<World>()
        val hologram = Any()
        val service = LeaderboardHologramService(plugin)
        LeaderboardHologramService::class.java.getDeclaredField("provider").apply {
            isAccessible = true
            set(service, hook)
        }

        every { Bukkit.getWorld("world") } returns world
        every { world.name } returns "world"
        every { plugin.showcase.mode() } returns ShowcaseMode.INDIVIDUAL
        every { plugin.isReady() } returns true
        every { plugin.messages.hasCustomValue(any()) } returns false
        every { plugin.termService.computeCached(any()) } returns (-1 to -1)
        every { hook.isAvailable(plugin) } returns true
        every { hook.get(any()) } returnsMany listOf(null, hologram)
        every { hook.create(any(), any(), false, any()) } returns hologram
        every { hook.move(hologram, any(), any()) } returns Unit
        every { hook.setLines(hologram, any()) } returns Unit

        service.setActive(true)
        config.set("hologram.leaderboard.closed_lines", updated)
        service.setActive(true)

        verify(exactly = 1) { hook.create(any(), any(), false, original) }
        verify(exactly = 1) { hook.setLines(hologram, updated) }
    }

    private fun mockPlugin(config: YamlConfiguration = YamlConfiguration()): MayorPlugin {
        val settings = mockk<Settings>(relaxed = true)
        return mockk(relaxed = true) {
            every { this@mockk.config } returns config
            every { this@mockk.settings } returns settings
            every { settings.titleName } returns "Mayor"
            every { settings.titleNameLower() } returns "mayor"
        }
    }
}
