package mayorSystem.elections

import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import java.util.logging.Logger
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import mayorSystem.MayorPlugin
import mayorSystem.api.events.ElectionExtendedEvent
import mayorSystem.api.events.ElectionFinalizedEvent
import mayorSystem.api.events.ElectionOpenedEvent
import mayorSystem.config.Settings
import mayorSystem.config.TiePolicy
import mayorSystem.data.CandidateEntry
import mayorSystem.data.CandidateStatus
import mayorSystem.data.MayorStore
import mayorSystem.domain.election.ElectionDecision
import mayorSystem.domain.election.RunoffRound
import mayorSystem.messaging.MayorBroadcasts
import mayorSystem.npc.MayorNpcService
import mayorSystem.perks.PerkService
import mayorSystem.service.PlayerDisplayNameService
import mayorSystem.service.MayorUsernamePrefixService
import mayorSystem.service.NoDisplayRewardTagResolver
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import net.kyori.adventure.title.Title
import org.bukkit.Bukkit
import org.bukkit.OfflinePlayer
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.plugin.PluginManager
import io.mockk.verify
import io.mockk.verifyOrder

class TermServiceTest {
    private val store = mockk<MayorStore>(relaxed = true)
    private val perks = mockk<PerkService>(relaxed = true, relaxUnitFun = true)
    private val pluginManager = mockk<PluginManager>(relaxUnitFun = true)
    private val plain = PlainTextComponentSerializer.plainText()

    @BeforeTest
    fun setUpBukkit() {
        mockkStatic(Bukkit::class)
        every { Bukkit.isPrimaryThread() } returns true
        every { Bukkit.getPluginManager() } returns pluginManager
        every { Bukkit.getPlayer(any<UUID>()) } returns null
        every { Bukkit.getOnlinePlayers() } returns mutableSetOf()
        every { Bukkit.getOfflinePlayer(any<UUID>()) } returns mockk<OfflinePlayer>(relaxed = true).also {
            every { it.name } returns "Offline"
        }
        every { store.highestWinnerTermOrNull() } returns null
        every { store.runoff(any()) } returns null
        every { store.pendingRunoff(any()) } returns null
        every { store.latestVacantRunoff() } returns null
        every { store.pendingCleanupTerm() } returns null
        every { store.claimPerkEnd(any()) } returns true
    }

    @AfterTest
    fun tearDownBukkit() {
        unmockkStatic(Bukkit::class)
    }

    @Test
    fun `preview accounts for a pause ending without persisting the transition`() = runBlocking {
        val config = YamlConfiguration()
        val started = "2026-02-18T20:00:00Z"
        val service = termService(
            overrides = arrayOf("admin.pause.started_at" to started, "admin.pause.total_ms" to 1000L),
            config = config
        )
        val before = config.saveToString()
        every { store.pickWinner(any(), any(), any(), any(), any()) } returns null

        val preview = checkNotNull(service.previewElection(Instant.parse("2026-02-19T00:00:00Z")))

        assertEquals(0, preview.term)
        assertEquals(before, config.saveToString())
        val plugin = readField(service, "plugin") as MayorPlugin
        verify(exactly = 0) { plugin.saveConfig() }
    }

    @Test
    fun `preview does not start a pending pause`() = runBlocking {
        val service = termService("pause.enabled" to true, "pause.options" to listOf("SCHEDULE"))
        val plugin = readField(service, "plugin") as MayorPlugin
        every { store.pickWinner(any(), any(), any(), any(), any()) } returns null

        service.previewElection(Instant.parse("2026-02-19T00:00:00Z"))

        assertEquals(null, plugin.config.getString("admin.pause.started_at"))
        verify(exactly = 0) { plugin.saveConfig() }
    }

    @Test
    fun `preview respects a forced winner without registering or electing them`() = runBlocking {
        val id = UUID.randomUUID()
        val service = termService("admin.forced_mayor.1.uuid" to id.toString(), "admin.forced_mayor.1.name" to "Alice")

        val preview = checkNotNull(service.previewElection(Instant.parse("2026-02-19T00:00:00Z")))

        assertEquals(1, preview.term)
        assertTrue(preview.forced)
        assertEquals(CandidateEntry(id, "Alice", CandidateStatus.ACTIVE), preview.winner)
        verify(exactly = 0) {
            store.pickWinner(any(), any(), any(), any(), any())
            store.setCandidate(any(), any(), any())
            store.commitWinner(any(), any(), any())
        }
    }

    @Test
    fun `preview uses the incumbent and election seed without resolving an empty election`() = runBlocking {
        val service = termService("election.tie_policy" to "INCUMBENT")
        val now = Instant.parse("2026-02-19T00:00:00Z")
        val id = UUID.randomUUID()
        val incumbent = CandidateEntry(id, "Alice", CandidateStatus.ACTIVE)
        val seed = 1000003L xor Instant.parse("2026-02-18T21:32:32Z").epochSecond
        every { store.winner(0) } returns id
        val caller = Thread.currentThread()
        var first = true
        every { store.highestWinnerTermOrNull() } answers {
            assertFalse(Thread.currentThread() === caller)
            null
        }
        every { store.pickWinner(1, TiePolicy.INCUMBENT, id, seed, null) } answers {
            assertFalse(Thread.currentThread() === caller)
            if (first) null.also { first = false } else incumbent
        }

        assertEquals(null, checkNotNull(service.previewElection(now)).winner)
        assertEquals(incumbent, checkNotNull(service.previewElection(now)).winner)
        verify(exactly = 0) { store.commitWinner(any(), any(), any()) }
    }

    @Test
    fun `timeline leaves room for a positive human election number`() {
        val service = termService("term.length" to "PT0.001S", "term.vote_window" to "PT0S")
        val (current, election) = service.compute(Instant.parse("2027-01-01T00:00:00Z"))
        assertTrue(current >= 0 && election > current && election + 1 > 0)
    }

    @Test
    fun `compute caps current term before future override starts`() {
        val service = termService(
            "admin.term_start_override.0" to "2026-02-18T21:32:32.463414700Z",
            "admin.term_start_override.1" to "2026-02-18T22:34:53.587316100Z",
            "admin.term_start_override.3" to "2026-03-30T12:40:01.502514400Z"
        )

        assertEquals(
            2 to 3,
            service.compute(Instant.parse("2026-03-27T12:00:00Z"))
        )
    }

    @Test
    fun `computeCached respects the requested instant when explicit now changes inside cache window`() {
        val service = termService()

        assertEquals(0 to 1, service.computeCached(Instant.parse("2026-02-20T12:00:00Z")))
        assertEquals(2 to 3, service.computeCached(Instant.parse("2026-03-27T12:00:00Z")))
    }

    @Test
    fun `timesFor ignores invalid later override that moves backward in time`() {
        val service = termService(
            "admin.term_start_override.0" to "2026-02-18T21:32:32.463414700Z",
            "admin.term_start_override.1" to "2026-02-18T22:34:53.587316100Z",
            "admin.term_start_override.3" to "2026-03-30T12:40:01.502514400Z",
            "admin.term_start_override.4" to "2026-03-30T12:27:55.080807600Z"
        )

        assertEquals(
            Instant.parse("2026-04-13T12:40:01.502514400Z"),
            service.timesFor(4).termStart
        )
    }

    @Test
    fun `resolveTermStartOverride clamps crossing next scheduled boundary`() {
        val service = termService(
            firstTermStart = OffsetDateTime.parse("2027-02-18T16:32:32.463414700-05:00"),
            overrides = arrayOf(
                "admin.term_start_override.0" to "2027-02-18T21:32:32.463414700Z",
                "admin.term_start_override.1" to "2027-02-18T22:34:53.587316100Z",
                "admin.term_start_override.4" to "2027-04-13T12:40:01.502514400Z"
            )
        )

        val resolution = resolveTermStartOverride(
            service = service,
            termIndex = 3,
            newStart = Instant.parse("2027-04-13T12:40:01.502514400Z")
        )

        requireNotNull(resolution)
        assertTrue(resolution.adjusted)
        assertEquals(
            Instant.parse("2027-04-13T12:40:01.501514400Z"),
            resolution.start
        )
        assertEquals("Clamped to stay before term 5.", resolution.note)
    }

    @Test
    fun `resolveTermStartOverride keeps valid requested start unchanged`() {
        val service = termService(
            firstTermStart = OffsetDateTime.parse("2027-02-18T16:32:32.463414700-05:00"),
            overrides = arrayOf(
                "admin.term_start_override.0" to "2027-02-18T21:32:32.463414700Z",
                "admin.term_start_override.1" to "2027-02-18T22:34:53.587316100Z",
                "admin.term_start_override.4" to "2027-04-13T12:40:01.502514400Z"
            )
        )

        val requested = Instant.parse("2027-03-31T12:00:00Z")
        val resolution = resolveTermStartOverride(
            service = service,
            termIndex = 3,
            newStart = requested
        )

        requireNotNull(resolution)
        assertFalse(resolution.adjusted)
        assertEquals(requested, resolution.start)
    }

    @Test
    fun `compute fast forwards to latest persisted winner term when schedule is stale`() {
        val service = termService()
        every { store.highestWinnerTermOrNull() } returns 1

        assertEquals(
            1 to 2,
            service.compute(Instant.parse("2026-03-01T12:00:00Z"))
        )
    }

    @Test
    fun `rebaseScheduleToCurrentTerm rewrites base start when latest winner is far ahead`() {
        val service = termService()
        val rebase = TermService::class.java.getDeclaredMethod(
            "rebaseScheduleToCurrentTerm",
            Int::class.javaPrimitiveType,
            Instant::class.java
        )
        rebase.isAccessible = true
        val requestedStart = Instant.parse("2026-04-07T14:00:00Z")

        rebase.invoke(service, 10, requestedStart)

        val plugin = readField(service, "plugin") as MayorPlugin
        assertEquals(
            "2025-11-18T09:00-05:00",
            plugin.config.getString("term.first_term_start")
        )
        assertEquals(
            null,
            plugin.config.getConfigurationSection("admin.term_start_override")
        )
    }

    @Test
    fun `sanitizeMayorVacancyConfig clears stale current vacancy when winner exists`() {
        val winner = UUID.fromString("00000000-0000-0000-0000-000000000101")
        every { store.winner(0) } returns winner

        val service = termService(
            "admin.mayor_vacant.0" to true
        )

        invokePrivateBoolean(
            service = service,
            methodName = "sanitizeMayorVacancyConfig",
            argTypes = arrayOf(Int::class.javaPrimitiveType!!),
            args = arrayOf(0)
        )

        val plugin = readField(service, "plugin") as MayorPlugin
        assertEquals(null, plugin.config.get("admin.mayor_vacant.0"))
    }

    @Test
    fun `normalizePauseState folds stale running pause into total when schedule pause is disabled`() {
        val now = Instant.parse("2026-04-09T12:00:00Z")
        val startedAt = now.minusSeconds(300)
        val service = termService(
            "pause.enabled" to false,
            "admin.pause.total_ms" to 1_000L,
            "admin.pause.started_at" to startedAt.toString()
        )

        invokePrivateBoolean(
            service = service,
            methodName = "normalizePauseState",
            argTypes = arrayOf(Instant::class.java),
            args = arrayOf(now)
        )

        val plugin = readField(service, "plugin") as MayorPlugin
        assertEquals(301_000L, plugin.config.getLong("admin.pause.total_ms"))
        assertEquals(null, plugin.config.getString("admin.pause.started_at"))
    }

    @Test
    fun `sanitizeTermStartOverrideConfig removes obsolete and invalid override entries`() {
        val service = termService(
            "admin.term_start_override.0" to "2026-02-18T21:32:32.463414700Z",
            "admin.term_start_override.1" to "2026-02-18T22:34:53.587316100Z",
            "admin.term_start_override.3" to "2026-03-30T12:40:01.502514400Z",
            "admin.term_start_override.6" to "2026-05-12T12:40:01.502514400Z",
            "admin.term_start_override.bad" to "nope",
            "admin.term_start_override.4" to "2026-03-30T12:27:55.080807600Z"
        )

        invokePrivateBoolean(
            service = service,
            methodName = "sanitizeTermStartOverrideConfig",
            argTypes = arrayOf(Int::class.javaPrimitiveType!!, Int::class.javaObjectType),
            args = arrayOf(3, null)
        )

        val plugin = readField(service, "plugin") as MayorPlugin
        assertEquals(null, plugin.config.get("admin.term_start_override.0"))
        assertEquals(null, plugin.config.get("admin.term_start_override.1"))
        assertEquals(null, plugin.config.get("admin.term_start_override.4"))
        assertEquals(null, plugin.config.get("admin.term_start_override.bad"))
        assertEquals("2026-03-30T12:40:01.502514400Z", plugin.config.getString("admin.term_start_override.3"))
        assertEquals("2026-05-12T12:40:01.502514400Z", plugin.config.getString("admin.term_start_override.6"))
    }

    @Test
    fun `tickNow resumes partial current term activation when winner already exists`() = runBlocking {
        val winner = UUID.fromString("00000000-0000-0000-0000-000000000201")
        var activationComplete = false
        every { store.winner(0) } returns winner
        every { store.winnerName(0) } returns "Alice"
        every { store.highestWinnerTermOrNull() } returns 0
        every { store.mayorElectedAnnounced(0) } answers { activationComplete }
        every { store.setMayorElectedAnnounced(0, any()) } answers {
            activationComplete = secondArg()
        }

        val service = termService(
            firstTermStart = OffsetDateTime.now().minusDays(1).withNano(0),
            overrides = arrayOf(
                "enabled" to false,
                "enable_options" to listOf("MAYOR_NPC"),
                "election.broadcast.enabled" to false
            )
        )

        service.tickNow()

        verify(exactly = 1) { perks.applyPerks(0, any()) }
        verify(exactly = 1) { store.setMayorElectedAnnounced(0, true) }
        assertTrue(activationComplete)
    }

    @Test
    fun `tickNow reconciles schedule to latest persisted winner and activates that term`() = runBlocking {
        val currentMayor = UUID.fromString("00000000-0000-0000-0000-000000000301")
        val nextMayor = UUID.fromString("00000000-0000-0000-0000-000000000302")
        var activationComplete = false
        every { store.winner(0) } returns currentMayor
        every { store.winner(1) } returns null
        every { store.winner(2) } returns nextMayor
        every { store.winnerName(2) } returns "Bob"
        every { store.highestWinnerTermOrNull() } returns 2
        every { store.mayorElectedAnnounced(2) } answers { activationComplete }
        every { store.setMayorElectedAnnounced(2, any()) } answers {
            activationComplete = secondArg()
        }

        val service = termService(
            firstTermStart = OffsetDateTime.now().minusDays(1).withNano(0),
            overrides = arrayOf(
                "enabled" to false,
                "enable_options" to listOf("MAYOR_NPC"),
                "election.broadcast.enabled" to false,
                "admin.mayor_vacant.2" to true
            )
        )

        service.tickNow()

        val plugin = readField(service, "plugin") as MayorPlugin
        assertEquals(2, service.computeNow().first)
        assertEquals(null, plugin.config.get("admin.mayor_vacant.2"))
        verify(exactly = 1) { perks.clearPerks(0) }
        verify(exactly = 1) { perks.applyPerks(2, any()) }
        verify(exactly = 1) { store.setMayorElectedAnnounced(2, true) }
        assertTrue(activationComplete)
    }

    @Test
    fun `tickNow reconciles latest winner using effective schedule time when pause offset exists`() = runBlocking {
        val currentMayor = UUID.fromString("00000000-0000-0000-0000-000000000401")
        val nextMayor = UUID.fromString("00000000-0000-0000-0000-000000000402")
        var activationComplete = false
        every { store.winner(0) } returns currentMayor
        every { store.winner(1) } returns null
        every { store.winner(2) } returns nextMayor
        every { store.winnerName(2) } returns "Carol"
        every { store.highestWinnerTermOrNull() } returns 2
        every { store.mayorElectedAnnounced(2) } answers { activationComplete }
        every { store.setMayorElectedAnnounced(2, any()) } answers {
            activationComplete = secondArg()
        }

        val service = termService(
            firstTermStart = OffsetDateTime.now().minusDays(1).withNano(0),
            overrides = arrayOf(
                "enabled" to true,
                "pause.enabled" to false,
                "admin.pause.total_ms" to 209_432_515L,
                "enable_options" to listOf("MAYOR_NPC"),
                "election.broadcast.enabled" to false
            )
        )

        service.tickNow()

        val plugin = readField(service, "plugin") as MayorPlugin
        assertEquals(2, service.computeNow().first)
        val termTwoStart = plugin.config.getString("admin.term_start_override.2")
            ?: plugin.config.getString("term.first_term_start")
        requireNotNull(termTwoStart)
        assertTrue(Instant.parse(termTwoStart).isBefore(Instant.now()))
        verify(exactly = 1) { perks.applyPerks(2, any()) }
        verify(exactly = 1) { store.setMayorElectedAnnounced(2, true) }
        assertTrue(activationComplete)
    }

    @Test
    fun `winner recovery resumes prior term cleanup without repeating end commands`() = runBlocking {
        val service = termService(firstTermStart = OffsetDateTime.now().minusDays(1), overrides = emptyArray())
        val plugin = readField(service, "plugin") as MayorPlugin
        every { plugin.hasStore() } returns true
        every { store.isReady() } returns true
        every { store.pendingCleanupTerm() } returns 0 andThen null
        every { store.winner(0) } returns null
        every { store.winner(1) } returns UUID.randomUUID()
        every { store.winnerName(1) } returns "Alice"
        every { store.highestWinnerTermOrNull() } returns 1
        every { store.mayorElectedAnnounced(1) } returns true
        service.tickNow()
        service.tickNow()
        verifyOrder {
            store.claimPerkEnd(0)
            perks.clearPerks(0)
            store.clearUnapprovedRequests(0)
            store.finishTermCleanup(0)
            perks.applyPerks(1, any())
        }
        verify(exactly = 1) { perks.clearPerks(0) }
    }

    @Test
    fun `claimed cleanup preserves active winner effects without replaying commands`() = runBlocking {
        val service = termService(firstTermStart = OffsetDateTime.now().minusDays(15), overrides = emptyArray())
        val plugin = readField(service, "plugin") as MayorPlugin
        every { plugin.hasStore() } returns true
        every { store.isReady() } returns true
        every { store.pendingCleanupTerm() } returns 0
        every { store.claimPerkEnd(0) } returns false
        every { store.winner(0) } returns null
        every { store.winner(1) } returns UUID.randomUUID()
        every { store.highestWinnerTermOrNull() } returns 1
        every { store.mayorElectedAnnounced(1) } returns true

        service.tickNow()

        verify(exactly = 1) { perks.rebuildActiveEffectsForTerm(1) }
        verify(exactly = 0) { perks.clearPerks(any()) }
        verify(exactly = 0) { perks.applyPerks(any(), any()) }
    }

    @Test
    fun `a durable vacant runoff restores the missing schedule and stays resolved`() = runBlocking {
        val config = YamlConfiguration()
        val service = termService(firstTermStart = OffsetDateTime.now().minusDays(1), config = config, overrides = emptyArray())
        val plugin = readField(service, "plugin") as MayorPlugin
        val end = Instant.now().minusSeconds(90)
        val round = RunoffRound(1, end.minusSeconds(60), end, setOf(UUID.randomUUID(), UUID.randomUUID()))
        every { plugin.hasStore() } returns true
        every { store.isReady() } returns true
        every { store.latestVacantRunoff() } returns round
        every { store.pendingCleanupTerm() } returns 0 andThen null
        every { store.claimPerkEnd(0) } returns false
        every { store.runoff(1) } returns round
        every { store.winner(any()) } returns null

        service.tickNow()
        assertTrue(config.getBoolean("admin.election_terminal_vacant.1"))
        assertTrue(config.getBoolean("admin.mayor_vacant.1"))
        assertEquals(end, service.timesFor(1).termStart)
        verify(exactly = 1) { store.clearUnapprovedRequests(0) }
        service.clearAllOverridesForTerm(1)
        service.tickNow()
        assertTrue(config.getBoolean("admin.election_terminal_vacant.1"))
        assertFalse(service.isElectionOpen(Instant.now(), 1))
        verify(exactly = 0) { store.settleVacantRunoff(any(), any()) }
        verify(exactly = 1) { store.finishTermCleanup(0) }
        verify(exactly = 0) { perks.clearPerks(0) }
        verify(exactly = 1) { perks.rebuildActiveEffectsForTerm(1) }
    }

    @Test
    fun `preview does not open a runoff and live resolution opens exactly one round and waits for it`() = runBlocking {
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val service = termService(
            firstTermStart = OffsetDateTime.now().plusDays(1),
            overrides = arrayOf("election.runoff.enabled" to true, "election.broadcast.enabled" to false)
        )
        val plugin = readField(service, "plugin") as MayorPlugin
        val winner = CandidateEntry(b, "B", CandidateStatus.ACTIVE)
        var round: RunoffRound? = null
        every { plugin.hasStore() } returns true
        every { store.isReady() } returns true
        every { store.runoff(0) } answers { round }
        every { store.pendingRunoff(any()) } answers { round?.takeIf { store.winner(0) == null } }
        every { store.winner(0) } returns null
        every { store.startRunoff(any()) } answers { round = firstArg() }
        every { store.decideElection(0, TiePolicy.SEEDED_RANDOM, any(), 0, true, any()) } answers {
            if (round == null) ElectionDecision(finalists = setOf(a, b)) else ElectionDecision(winner)
        }
        every { store.commitElectionWinner(0, winner, 0, false) } answers {
            every { store.winner(0) } returns b
            true
        }

        val preview = checkNotNull(service.previewElection())
        assertEquals(setOf(a, b), preview.finalists)
        assertEquals(null, round)
        assertTrue(service.forceEndElectionNow())
        assertTrue(service.isElectionOpen(Instant.now(), 0))
        assertTrue(checkNotNull(service.previewElection()).runoffOpen)
        assertFalse(service.forceEndElectionNow())
        verify(exactly = 0) { store.commitElectionWinner(any(), any(), any(), any()) }

        round = checkNotNull(round).copy(
            opensAt = Instant.now().minusSeconds(120),
            closesAt = Instant.now().minusSeconds(60)
        )
        assertFalse(service.isElectionOpen(Instant.now(), 0))
        service.tickNow()
        verify(exactly = 1) { store.startRunoff(any()) }
        verify(exactly = 1) { store.commitElectionWinner(0, winner, 0, false) }
    }

    @Test
    fun `forceElectNow stores selected perks before applying term perks`() = runBlocking {
        val mayor = UUID.fromString("00000000-0000-0000-0000-000000000901")
        val chosen = setOf("speed_1", "haste_1")
        val service = termService(
            firstTermStart = OffsetDateTime.now().minusDays(10).withNano(0),
            overrides = arrayOf("election.broadcast.enabled" to false)
        )

        val ok = service.forceElectNow(mayor, "Alice", chosen)

        assertTrue(ok)
        verifyOrder {
            store.registerCandidate(any(), mayor, "Alice", chosen, mayorSystem.data.store.RegistrationMode.FORCE)
            store.commitWinner(1, mayor, "Alice")
            pluginManager.callEvent(match {
                it is ElectionFinalizedEvent && it.term == 1 && it.outcome == ElectionFinalizedEvent.Outcome.ELECTED
            })
            perks.applyPerks(any(), any())
        }
    }

    @Test
    fun `opening publishes once across ticks with in-game broadcasts disabled`() = runBlocking {
        val config = YamlConfiguration()
        val viewer = mockk<Player>(relaxed = true)
        val sent = mutableListOf<Component>()
        every { viewer.sendMessage(capture(sent)) } just runs
        every { Bukkit.getOnlinePlayers() } returns mutableSetOf(viewer)
        val service = termService(
            firstTermStart = OffsetDateTime.now().plusDays(1),
            overrides = arrayOf(
                "election.broadcast.enabled" to false,
                "election.broadcast.mode" to "CHAT",
                "election.broadcast.open.chat_lines" to listOf("Polls open")
            ),
            config = config
        )
        var announced = false
        every { store.electionOpenAnnounced(0) } answers { announced }
        every { store.setElectionOpenAnnounced(0, true) } answers { announced = true }
        repeat(2) { service.tickNow() }
        verify(exactly = 1) { pluginManager.callEvent(any<ElectionOpenedEvent>()) }
        assertTrue(sent.isEmpty())
        assertFalse(announced)
        config.set("election.broadcast.enabled", true)
        repeat(2) { service.tickNow() }
        assertTrue(announced)
        assertEquals(1, sent.count { plain.serialize(it).contains("Polls open") })
        verify(exactly = 1) { pluginManager.callEvent(any<ElectionOpenedEvent>()) }
    }

    @Test
    fun `no candidates publishes an extension when the schedule can move`() = runBlocking {
        val service = termService(
            firstTermStart = OffsetDateTime.now().minusDays(1),
            overrides = arrayOf("election.broadcast.enabled" to false)
        )
        every { store.winner(0) } returns null
        every { store.pickWinner(0, any(), any(), any(), any()) } returns null

        service.tickNow()

        verify(exactly = 1) { pluginManager.callEvent(match { it is ElectionExtendedEvent && it.term == 0 }) }
        verify(exactly = 0) { pluginManager.callEvent(any<ElectionFinalizedEvent>()) }
    }

    @Test
    fun `failed winner write does not publish a finalized election`() = runBlocking {
        val service = termService(
            firstTermStart = OffsetDateTime.now().minusDays(10),
            overrides = arrayOf("election.broadcast.enabled" to false)
        )
        val mayor = UUID.randomUUID()
        every { store.commitWinner(1, mayor, "Alice") } throws IllegalStateException("winner write failed")

        service.forceElectNow(mayor, "Alice")

        verify(exactly = 1) { store.commitWinner(1, mayor, "Alice") }
        verify(exactly = 0) { perks.clearPerks(any()) }
        verify(exactly = 0) { store.clearUnapprovedRequests(any()) }
        verify(exactly = 0) { pluginManager.callEvent(any<ElectionFinalizedEvent>()) }
    }

    @Test
    fun `clearAllOverridesForTerm also clears stale vacancy flag`() = runBlocking {
        val service = termService(
            "admin.election_override.2" to "OPEN",
            "admin.forced_mayor.2.uuid" to "00000000-0000-0000-0000-000000000999",
            "admin.forced_mayor.2.name" to "Alice",
            "admin.term_start_override.2" to "2026-04-09T20:33:32.599487100Z",
            "admin.mayor_vacant.2" to true,
            "admin.election_terminal_vacant.2" to true
        )

        val plugin = readField(service, "plugin") as MayorPlugin
        var refreshes = 0
        val observed = TermService(plugin, {}, {
            assertEquals(null, plugin.config.get("admin.election_terminal_vacant.2"))
            refreshes++
        })
        assertTrue(observed.clearAllOverridesForTerm(2))
        assertFalse(observed.clearAllOverridesForTerm(2))
        assertEquals(1, refreshes)
        assertEquals(null, plugin.config.get("admin.election_override.2"))
        assertEquals(null, plugin.config.get("admin.forced_mayor.2"))
        assertEquals(null, plugin.config.get("admin.term_start_override.2"))
        assertEquals(null, plugin.config.get("admin.mayor_vacant.2"))
        assertEquals(null, plugin.config.get("admin.election_terminal_vacant.2"))
    }

    @Test
    fun `terminal vacant term is resolved without reusing mayor vacancy flag`() = runBlocking {
        every { store.winner(0) } returns null
        every { store.highestWinnerTermOrNull() } returns null
        val service = termService(
            firstTermStart = OffsetDateTime.now().minusDays(1).withNano(0),
            overrides = arrayOf(
                "admin.election_terminal_vacant.0" to true,
                "admin.mayor_vacant.0" to false,
                "election.broadcast.enabled" to false
            )
        )

        service.tickNow()

        val plugin = readField(service, "plugin") as MayorPlugin
        assertEquals(true, plugin.config.getBoolean("admin.election_terminal_vacant.0"))
        assertEquals(false, plugin.config.getBoolean("admin.mayor_vacant.0"))
    }

    @Test
    fun `tickNow rebases to a future terminal vacancy and persists it before reloading settings`() = runBlocking {
        every { store.winner(2) } returns null
        val service = termService(
            firstTermStart = OffsetDateTime.now().minusDays(1).withNano(0),
            overrides = arrayOf(
                "admin.election_terminal_vacant.2" to true,
                "election.broadcast.enabled" to false
            )
        )

        val earliestStart = Instant.now().minusMillis(1)
        service.tickNow()
        assertTrue(service.timesFor(2).termStart in earliestStart..Instant.now())

        val plugin = readField(service, "plugin") as MayorPlugin
        assertEquals(2, service.computeNow().first)
        assertTrue(plugin.config.getBoolean("admin.election_terminal_vacant.2"))
        assertEquals(null, plugin.config.get("admin.term_start_override.2"))
        verifyOrder {
            perks.clearPerks(0)
            plugin.saveConfig()
            plugin.reloadSettingsOnly()
        }
        verify(exactly = 0) { perks.applyPerks(any(), any()) }
    }

    @Test
    fun `replaceBuiltins preserves mayor_name and adds mayor_display_name`() {
        val service = termService()
        val mayorUuid = UUID.fromString("00000000-0000-0000-0000-000000000777")

        val rendered = invokePrivateString(
            service = service,
            methodName = "replaceBuiltins",
            argTypes = arrayOf(
                String::class.java,
                Int::class.javaPrimitiveType!!,
                UUID::class.java,
                String::class.java,
                Map::class.java
            ),
            args = arrayOf(
                "%mayor_name%|%mayor_display_name%",
                4,
                mayorUuid,
                "Alice",
                emptyMap<String, String>()
            )
        )

        assertEquals("Alice|Mayor Alice", plain.serialize(MayorBroadcasts.deserialize(rendered)))
    }

    @Test
    fun `private elections never announce individual votes`() {
        val viewer = mockk<Player>(relaxed = true)
        val sent = mutableListOf<Component>()
        every { viewer.sendMessage(capture(sent)) } just runs
        every { Bukkit.getOnlinePlayers() } returns mutableSetOf(viewer)
        for (option in listOf("hide_live_results", "anonymous_voting")) {
            val service = termService(
                "election.$option" to true,
                "election.broadcast.enabled" to true,
                "election.broadcast.vote.mode" to "CHAT",
                "election.broadcast.vote.chat_lines" to listOf("%player_name% voted for %candidate_name%")
            )
            service.broadcastVoteActivity(0, UUID.randomUUID(), "Alice", UUID.randomUUID(), "Bob")
            assertTrue(sent.isEmpty(), option)
        }
    }

    @Test
    fun `vote broadcast keeps legacy name placeholders raw and adds display placeholders`() {
        val voterUuid = UUID.fromString("00000000-0000-0000-0000-000000000888")
        val candidateUuid = UUID.fromString("00000000-0000-0000-0000-000000000889")
        val viewer = mockk<Player>(relaxed = true)
        val voter = mockk<Player>(relaxed = true)
        val candidate = mockk<Player>(relaxed = true)
        val sent = mutableListOf<Component>()
        every { viewer.sendMessage(capture(sent)) } just runs
        every { voter.name } returns "Citizen Alice"
        every { candidate.name } returns "Citizen Bob"
        every { Bukkit.getPlayer(voterUuid) } returns voter
        every { Bukkit.getPlayer(candidateUuid) } returns candidate
        every { Bukkit.getOnlinePlayers() } returns mutableSetOf(viewer)

        val service = termService(
            "election.broadcast.enabled" to true,
            "election.broadcast.vote.mode" to "CHAT",
            "election.broadcast.vote.chat_lines" to listOf(
                "<gray>%player_name%|%player_display_name%|%candidate_name%|%candidate_display_name%</gray>"
            )
        )

        service.broadcastVoteActivity(
            termIndex = 0,
            voterUuid = voterUuid,
            voterName = "Alice",
            candidateUuid = candidateUuid,
            candidateName = "Bob"
        )

        val payload = sent.map(plain::serialize).first { it.contains("Alice|") }
        assertEquals("Alice|Citizen Alice|Bob|Citizen Bob", payload)
    }

    @Test
    fun `application announcements honor both channels title timings and disabled mode`() {
        val actor = UUID.randomUUID()
        val viewer = mockk<Player>(relaxed = true)
        val messages = mutableListOf<Component>()
        val titles = mutableListOf<Title>()
        val config = YamlConfiguration()
        every { viewer.sendMessage(capture(messages)) } answers {
            config.set("election.broadcast.apply.title", "After reload")
        }
        every { viewer.showTitle(capture(titles)) } just runs
        every { Bukkit.getPlayer(actor) } returns null
        every { Bukkit.getOnlinePlayers() } returns mutableSetOf(viewer)

        fun announce(mode: String) = termService(config = config, overrides = arrayOf(
            "election.broadcast.enabled" to true,
            "election.broadcast.apply.mode" to mode,
            "election.broadcast.apply.chat_lines" to listOf("Applied %player_name%"),
            "election.broadcast.apply.title" to "Term %term%",
            "election.broadcast.apply.subtitle" to "%player_name%",
            "election.broadcast.title.stay_ms" to 1750L
        )).broadcastApplyActivity(4, actor, "Alice")

        announce("OFF")
        assertTrue(messages.isEmpty() && titles.isEmpty())
        announce("BOTH")
        assertEquals(1, messages.count { plain.serialize(it) == "Applied Alice" })
        val title = titles.single()
        assertEquals("Term 5", plain.serialize(title.title()))
        assertEquals("Alice", plain.serialize(title.subtitle()))
        assertEquals(1750L, title.times()?.stay()?.toMillis())
        messages.clear()
        announce("TITLE")
        assertTrue(messages.isEmpty())
        assertEquals(2, titles.size)
    }

    private fun termService(vararg overrides: Pair<String, Any?>): TermService =
        termService(
            firstTermStart = OffsetDateTime.parse("2026-02-18T16:32:32.463414700-05:00"),
            overrides = overrides
        )

    private fun termService(
        firstTermStart: OffsetDateTime = OffsetDateTime.parse("2026-02-18T16:32:32.463414700-05:00"),
        overrides: Array<out Pair<String, Any?>>,
        config: YamlConfiguration = YamlConfiguration()
    ): TermService {
        config.apply {
            set("title.name", "Mayor")
            set("title.player_prefix", "<gold><bold>%title_name%</bold></gold>")
            set("title.username_group_enabled", false)
            set("title.username_group", "mayor_current")
            set("title.chat_prefix", "<gold><bold>%title_name%</bold></gold> <dark_gray>>></dark_gray> ")
            set("enabled", true)
            set("public_enabled", true)
            set("pause.enabled", false)
            set("term.length", "P14D")
            set("term.vote_window", "P3D")
            set("term.election_after_term_end", false)
            set("term.first_term_start", firstTermStart.toString())
            set("term.perks_per_term", 2)
            set("term.bonus_term.enabled", false)
            set("term.bonus_term.every_x_terms", 4)
            set("term.bonus_term.perks_per_bonus_term", 3)
            set("apply.playtime_minutes", 0)
            set("apply.cost", 0.0)
            set("custom_requests.limit_per_term", 2)
            set("custom_requests.request_condition", "APPLY_REQUIREMENTS")
            set("election.allow_vote_change", true)
            set("election.tie_policy", "SEEDED_RANDOM")
            set("election.stepdown.allow_reapply", false)
            set("election.mayor_stepdown", "OFF")
            set("ux.chat_prompt_timeout_seconds", 300)
            set("ux.chat_prompts.max_length.bio", 50)
            set("ux.chat_prompts.max_length.title", 50)
            set("ux.chat_prompts.max_length.description", 50)
            for ((path, value) in overrides) {
                set(path, value)
            }
        }

        var settings = Settings.from(config)
        val plugin = mockk<MayorPlugin>(relaxed = true)
        val playerDisplayNames = PlayerDisplayNameService(plugin, NoDisplayRewardTagResolver)
        every { plugin.config } returns config
        every { plugin.settings } answers { settings }
        every { plugin.store } returns store
        every { plugin.perks } returns perks
        every { plugin.playerDisplayNames } returns playerDisplayNames
        every { plugin.hasShowcase() } returns false
        every { plugin.hasMayorNpc() } returns false
        every { plugin.hasMayorUsernamePrefix() } returns false
        every { plugin.saveConfig() } just runs
        every { plugin.reloadSettingsOnly() } answers {
            settings = Settings.from(config)
        }
        every { plugin.logger } returns Logger.getLogger("MayorSystemTest")
        return TermService(plugin)
    }

    private fun resolveTermStartOverride(
        service: TermService,
        termIndex: Int,
        newStart: Instant
    ): ResolutionView? {
        val method = TermService::class.java.getDeclaredMethod(
            "resolveTermStartOverride",
            Int::class.javaPrimitiveType,
            Instant::class.java
        )
        method.isAccessible = true
        val result = method.invoke(service, termIndex, newStart) ?: return null
        val type = result.javaClass
        val start = type.getDeclaredField("start").apply { isAccessible = true }.get(result) as Instant
        val adjusted = type.getDeclaredField("adjusted").apply { isAccessible = true }.getBoolean(result)
        val note = type.getDeclaredField("note").apply { isAccessible = true }.get(result) as String?
        return ResolutionView(start = start, adjusted = adjusted, note = note)
    }

    private data class ResolutionView(
        val start: Instant,
        val adjusted: Boolean,
        val note: String?
    )

    private fun invokePrivateBoolean(
        service: TermService,
        methodName: String,
        argTypes: Array<Class<*>>,
        args: Array<Any?>
    ): Boolean {
        val method = runCatching {
            TermService::class.java.getDeclaredMethod(methodName, *argTypes)
        }.getOrNull()
        if (method != null) {
            method.isAccessible = true
            return method.invoke(service, *args) as Boolean
        }

        val suspendMethod = TermService::class.java.declaredMethods.first {
            it.name == methodName &&
                it.parameterTypes.size == argTypes.size + 1 &&
                it.parameterTypes.take(argTypes.size).toTypedArray().contentEquals(argTypes)
        }
        suspendMethod.isAccessible = true
        return runBlocking {
            suspendCoroutine { continuation ->
                try {
                    val result = suspendMethod.invoke(service, *args, continuation)
                    if (result !== COROUTINE_SUSPENDED) {
                        continuation.resume(result as Boolean)
                    }
                } catch (t: Throwable) {
                    continuation.resumeWithException(t)
                }
            }
        }
    }

    private fun invokePrivateString(
        service: TermService,
        methodName: String,
        argTypes: Array<Class<*>>,
        args: Array<Any?>
    ): String {
        val method = TermService::class.java.getDeclaredMethod(methodName, *argTypes)
        method.isAccessible = true
        return method.invoke(service, *args) as String
    }

    private fun readField(target: Any, name: String): Any? {
        val field = target.javaClass.getDeclaredField(name)
        field.isAccessible = true
        return field.get(target)
    }
}
