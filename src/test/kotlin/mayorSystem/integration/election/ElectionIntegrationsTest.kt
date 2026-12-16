package mayorSystem.integration.election

import com.djrapitops.plan.extension.CallEvents
import com.djrapitops.plan.extension.Caller
import com.djrapitops.plan.extension.DataExtension
import com.djrapitops.plan.extension.ExtensionService
import com.djrapitops.plan.extension.extractor.ExtensionExtractor
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import io.mockk.verify
import java.util.Optional
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import mayorSystem.MayorPlugin
import mayorSystem.api.events.ElectionExtendedEvent
import mayorSystem.api.events.ElectionFinalizedEvent
import mayorSystem.api.events.ElectionOpenedEvent
import mayorSystem.config.Settings
import mayorSystem.data.MayorStore
import mayorSystem.elections.TermService
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.PluginManager

class ElectionIntegrationsTest {
    private val config = YamlConfiguration()
    private val plugin = mockk<MayorPlugin>(relaxed = true)
    private val pluginManager = mockk<PluginManager>(relaxUnitFun = true)
    private val termService = mockk<TermService>()
    private val store = mockk<MayorStore>()
    private val integrations = ElectionIntegrations(plugin)

    init {
        every { plugin.config } returns config
        every { plugin.settings } answers { Settings.from(config) }
        every { plugin.server.pluginManager } returns pluginManager
        every { plugin.isReady() } returns true
        every { plugin.termService } returns termService
        every { plugin.store } returns store
    }

    @Test
    fun `missing optional providers do not block public lifecycle events`() {
        config.set("integrations.discordsrv.enabled", true)
        config.set("integrations.plan.enabled", true)
        every { pluginManager.isPluginEnabled("DiscordSRV") } returns false
        every { pluginManager.isPluginEnabled("Plan") } returns false
        val event = ElectionFinalizedEvent(1, ElectionFinalizedEvent.Outcome.ELECTED)

        integrations.publish(event)

        verify(exactly = 1) { pluginManager.callEvent(event) }
        verify(exactly = 0) { termService.latestFinalizedElection() }
    }

    @Test
    fun `optional providers are disabled by default`() {
        val event = ElectionFinalizedEvent(1, ElectionFinalizedEvent.Outcome.VACANT)

        integrations.publish(event)

        verify(exactly = 1) { pluginManager.callEvent(event) }
        verify(exactly = 0) { pluginManager.isPluginEnabled(any<String>()) }
    }

    @Test
    fun `Discord provider linkage failures leave lifecycle dispatch active and log once`() {
        config.set("integrations.discordsrv.enabled", true)
        config.set("integrations.discordsrv.channel", "mayorsystem")
        every { pluginManager.isPluginEnabled("DiscordSRV") } returns true
        val opened = ElectionOpenedEvent(0)
        val extended = ElectionExtendedEvent(0)

        integrations.publish(opened)
        integrations.publish(extended)

        verify(exactly = 1) { pluginManager.callEvent(opened) }
        verify(exactly = 1) { pluginManager.callEvent(extended) }
        verify(exactly = 1) {
            plugin.logger.warning(match<String> { it.startsWith("DiscordSRV election integration unavailable") })
        }
    }

    @Test
    fun `Plan registers server-only closed results and clears totals when voting becomes anonymous`() {
        val extensionService = mockk<ExtensionService>(relaxUnitFun = true)
        val caller = mockk<Caller>(relaxUnitFun = true)
        val registered = slot<DataExtension>()
        every { extensionService.register(capture(registered)) } returns Optional.of(caller)
        mockkStatic(ExtensionService::class)
        every { ExtensionService.getInstance() } returns extensionService
        config.set("integrations.plan.enabled", true)
        config.set("election.hide_live_results", true)
        every { pluginManager.isPluginEnabled("Plan") } returns true
        every { termService.latestFinalizedElection() } returns (2 to ElectionFinalizedEvent.Outcome.ELECTED)
        every { store.runoff(2) } returns null
        every { store.realVoteCounts(2) } returns mapOf(UUID.randomUUID() to 2, UUID.randomUUID() to 4)

        try {
            integrations.refreshPlan()
            val extension = registered.captured as PlanElectionAnalytics
            ExtensionExtractor(extension).validateAnnotations()
            assertEquals(listOf(CallEvents.SERVER_EXTENSION_REGISTER), extension.callExtensionMethodsOn().toList())
            assertEquals("Term 3 (Mayor elected)", extension.latestElection())
            assertEquals("6", extension.latestElectionBallots())

            config.set("election.anonymous_voting", true)
            every { caller.updateServerData() } throws IllegalStateException("Unavailable") andThen Unit
            integrations.refreshPlan()
            integrations.refreshPlan()
            integrations.refreshPlan()
            assertEquals("Hidden", extension.latestElectionBallots())
            verify(exactly = 1) { store.realVoteCounts(2) }
            verify(exactly = 2) { caller.updateServerData() }
            verify(exactly = 0) { caller.updatePlayerData(any(), any()) }

            config.set("integrations.plan.enabled", false)
            integrations.refreshPlan()
            assertEquals("Unavailable", extension.latestElection())
            verify(exactly = 1) { extensionService.unregister(extension) }
        } finally {
            integrations.closePlan()
            unmockkStatic(ExtensionService::class)
        }
    }

    @Test
    fun `Discord messages include lifecycle state and a one-based term only`() {
        val opened = ElectionOpenedEvent(0)
        val extended = ElectionExtendedEvent(0)
        val elected = ElectionFinalizedEvent(1, ElectionFinalizedEvent.Outcome.ELECTED)
        val vacant = ElectionFinalizedEvent(2, ElectionFinalizedEvent.Outcome.VACANT)

        assertEquals("Voting opened for term 1.", electionAnnouncement(opened))
        assertEquals("The election for term 1 was extended.", electionAnnouncement(extended))
        assertEquals("Voting closed for term 2. A mayor was elected.", electionAnnouncement(elected))
        assertEquals("Voting closed for term 3. The office is vacant.", electionAnnouncement(vacant))
        assertSame(opened.handlers, ElectionOpenedEvent.getHandlerList())
        assertSame(extended.handlers, ElectionExtendedEvent.getHandlerList())
        assertSame(elected.handlers, ElectionFinalizedEvent.getHandlerList())
    }
}
