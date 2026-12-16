package mayorSystem.papi

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import java.time.Instant
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import mayorSystem.MayorPlugin
import mayorSystem.config.Settings
import mayorSystem.data.CandidateEntry
import mayorSystem.data.CandidateStatus
import mayorSystem.data.MayorStore
import mayorSystem.elections.TermService
import mayorSystem.elections.TermTimes
import mayorSystem.service.NoDisplayRewardTagResolver
import mayorSystem.service.PlayerDisplayNameService
import mayorSystem.util.LeaderboardLimits
import org.bukkit.Bukkit
import org.bukkit.configuration.file.YamlConfiguration

class MayorPlaceholderExpansionTest {
    private val store = mockk<MayorStore>()
    private val termService = mockk<TermService>()

    @BeforeTest
    fun setUpBukkit() {
        mockkStatic(Bukkit::class)
        every { store.runoff(any()) } returns null
        every { Bukkit.isPrimaryThread() } returns true
        every { Bukkit.getPlayer(any<UUID>()) } returns null
    }

    @AfterTest
    fun tearDownBukkit() {
        unmockkStatic(Bukkit::class)
    }

    @Test
    fun `leaderboard placeholders preserve raw name and expose display name separately`() {
        val uuid = UUID.fromString("00000000-0000-0000-0000-000000000111")
        val plugin = mockk<MayorPlugin>(relaxed = true)
        val online = mockk<org.bukkit.entity.Player>(relaxed = true)
        val playerDisplayNames = PlayerDisplayNameService(plugin, NoDisplayRewardTagResolver)
        val expansion = MayorPlaceholderExpansion(plugin)
        val entry = CandidateEntry(uuid, "Alice", CandidateStatus.ACTIVE)

        every { online.name } returns "Citizen Alice"
        every { Bukkit.getPlayer(uuid) } returns online
        every { plugin.isReady() } returns true
        every { plugin.termService } returns termService
        every { plugin.store } returns store
        every { plugin.playerDisplayNames } returns playerDisplayNames
        every { termService.computeNow() } returns (0 to 1)
        every { store.topCandidates(1, 1, includeRemoved = false) } returns listOf(entry to 9)

        assertEquals("Alice", expansion.onPlaceholderRequest(null, "leaderboard_1_name"))
        assertEquals("Citizen Alice", expansion.onPlaceholderRequest(null, "leaderboard_1_display_name"))
        assertEquals("9", expansion.onPlaceholderRequest(null, "leaderboard_1_votes"))
        every { store.runoff(1) } returns mockk()
        every { store.topCandidates(1, 1, false) } returns listOf(entry to 1)
        assertEquals("1", expansion.onPlaceholderRequest(null, "leaderboard_1_votes"))
        every { plugin.settings.hideLiveResults } returns true
        for (field in listOf("votes", "name", "display_name", "uuid")) {
            assertEquals("", expansion.onPlaceholderRequest(null, "leaderboard_1_$field"))
        }
    }

    @Test
    fun `a privacy change during a lookup suppresses the result`() {
        val plugin = mockk<MayorPlugin>(relaxed = true)
        val expansion = MayorPlaceholderExpansion(plugin)
        val entry = CandidateEntry(UUID.randomUUID(), "Alice", CandidateStatus.ACTIVE)
        every { plugin.isReady() } returns true
        every { plugin.termService } returns termService
        every { termService.computeNow() } returns (0 to 1)
        every { plugin.settings.hideLiveResults } returns false andThen true
        every { plugin.store.topCandidates(1, 1, false) } returns listOf(entry to 9)
        every { Bukkit.isPrimaryThread() } returns false
        assertEquals("", expansion.onPlaceholderRequest(null, "leaderboard_1_votes"))
    }

    @Test
    fun `title display placeholder supports hex shorthand color`() {
        val plugin = mockk<MayorPlugin>(relaxed = true)
        val settings = mockk<Settings>(relaxed = true)
        val expansion = MayorPlaceholderExpansion(plugin)

        every { plugin.isReady() } returns true
        every { plugin.settings } returns settings
        every { settings.resolvedTitlePlayerPrefix() } returns "&#04b5ff[Mayor]"

        val rendered = expansion.onPlaceholderRequest(null, "title_display").orEmpty()

        assertFalse(rendered.contains("&#04b5ff", ignoreCase = true))
    }

    @Test
    fun `leaderboard placeholder clamps oversized positions before store lookup`() {
        val plugin = mockk<MayorPlugin>(relaxed = true)
        val expansion = MayorPlaceholderExpansion(plugin)

        every { plugin.isReady() } returns true
        every { plugin.termService } returns termService
        every { plugin.store } returns store
        every { plugin.playerDisplayNames } returns PlayerDisplayNameService(plugin, NoDisplayRewardTagResolver)
        every { termService.computeNow() } returns (0 to 1)
        every { store.topCandidates(1, LeaderboardLimits.MAX_ENTRIES, includeRemoved = false) } returns emptyList()

        assertEquals("", expansion.onPlaceholderRequest(null, "leaderboard_999_votes"))
        verify { store.topCandidates(1, LeaderboardLimits.MAX_ENTRIES, includeRemoved = false) }
    }

    @Test
    fun `privacy settings immediately hide live ranking fields even when cached`() {
        val config = YamlConfiguration()
        val plugin = mockk<MayorPlugin>(relaxed = true)
        val entry = CandidateEntry(UUID.randomUUID(), "Alice", CandidateStatus.ACTIVE)
        every { plugin.settings } answers { Settings.from(config) }
        every { plugin.isReady() } returns true
        every { plugin.termService } returns termService
        every { plugin.store } returns store
        every { termService.computeNow() } returns (0 to 1)
        every { store.topCandidates(1, 1, includeRemoved = false) } returns listOf(entry to 9)
        val expansion = MayorPlaceholderExpansion(plugin)

        assertEquals("9", expansion.onPlaceholderRequest(null, "leaderboard_1_votes"))
        for (key in listOf("election.hide_live_results", "election.anonymous_voting")) {
            config.set(key, true)
            for (field in listOf("name", "display_name", "votes", "uuid")) {
                assertEquals("", expansion.onPlaceholderRequest(null, "leaderboard_1_$field"))
            }
            config.set(key, false)
        }
        assertEquals("9", expansion.onPlaceholderRequest(null, "leaderboard_1_votes"))
        verify(exactly = 1) { store.topCandidates(1, 1, includeRemoved = false) }
    }

    @Test
    fun `term and open status are available when live rankings are private`() {
        val config = YamlConfiguration().apply { set("election.hide_live_results", true) }
        val plugin = mockk<MayorPlugin>(relaxed = true)
        every { plugin.config } returns config
        every { plugin.isReady() } returns true
        every { plugin.termService } returns termService
        every { termService.computeNow() } returns (-1 to 0)
        every { termService.isElectionOpen(any(), 0, persistPause = false) } returns true
        val opens = Instant.parse("2026-12-12T00:00:00Z")
        val closes = Instant.parse("2026-12-15T00:00:00Z")
        every { termService.timesFor(0) } returns TermTimes(closes, Instant.parse("2026-12-29T00:00:00Z"), opens, closes)
        val expansion = MayorPlaceholderExpansion(plugin)

        assertEquals("", expansion.onPlaceholderRequest(null, "current_term"))
        assertEquals("1", expansion.onPlaceholderRequest(null, "election_term"))
        assertEquals("true", expansion.onPlaceholderRequest(null, "election_open"))
        assertEquals(opens.toString(), expansion.onPlaceholderRequest(null, "election_opens_at"))
        assertEquals(closes.toString(), expansion.onPlaceholderRequest(null, "election_closes_at"))
    }
}
