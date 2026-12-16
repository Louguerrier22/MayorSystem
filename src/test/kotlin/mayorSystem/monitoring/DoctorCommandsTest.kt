package mayorSystem.monitoring

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import mayorSystem.MayorPlugin
import mayorSystem.config.Messages
import mayorSystem.config.Settings
import mayorSystem.config.SystemGateOption
import mayorSystem.data.ApplyBan
import mayorSystem.data.CandidateEntry
import mayorSystem.data.CandidateStatus
import mayorSystem.data.MayorStore
import mayorSystem.economy.EconomyHook
import mayorSystem.integration.permissions.PermissionGroupProvider
import mayorSystem.platform.paper.command.CommandContext
import mayorSystem.rewards.DisplayRewardMode
import mayorSystem.rewards.DisplayRewardSettings
import mayorSystem.security.Perms
import mayorSystem.service.MayorUsernamePrefixService
import mayorSystem.service.VoteAccessService
import org.bukkit.Bukkit
import org.bukkit.Statistic
import org.bukkit.command.ConsoleCommandSender
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.incendo.cloud.Command
import org.incendo.cloud.context.CommandContext as CloudContext
import org.incendo.cloud.meta.CommandMeta
import org.incendo.cloud.paper.PaperCommandManager
import org.incendo.cloud.paper.util.sender.Source
import org.incendo.cloud.permission.Permission
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DoctorCommandsTest {
    private val plugin = mockk<MayorPlugin>()
    private val manager = mockk<PaperCommandManager<Source>>()
    private val source = mockk<Source>()
    private val console = mockk<ConsoleCommandSender>()
    private val player = mockk<Player>()
    private val messages = mockk<Messages>(relaxUnitFun = true)
    private val store = mockk<MayorStore>()
    private val settings = mockk<Settings>()
    private val playerId = UUID.randomUUID()
    private val config = YamlConfiguration()
    private val permissions = mutableSetOf(Perms.ADMIN_HEALTH_VIEW)
    private val commands = mutableListOf<Command<out Source>>()
    private val results = mutableListOf<Pair<String, Map<String, String>>>()

    @Test
    fun `anonymous election hides participation even from audit viewers`() {
        permissions.add(Perms.ADMIN_AUDIT_VIEW)
        every { settings.anonymousVoting } returns true
        assertEquals("vote.restricted", execute()[1])
        verify(exactly = 0) { store.hasVoted(any(), any()) }
        verify(exactly = 0) { store.votedFor(any(), any()) }
    }

    @BeforeTest
    fun setUp() {
        mockkStatic(Bukkit::class)
        every { Bukkit.getPlayerExact("Alice") } returns player
        every { player.name } returns "Alice"
        every { player.uniqueId } returns playerId
        every { player.isOnline } returns true
        every { player.hasPermission(Perms.VOTE) } returns true
        every { player.hasPermission(Perms.APPLY) } returns true
        every { player.getStatistic(Statistic.PLAY_ONE_MINUTE) } returns 2_400
        every { console.hasPermission(any<String>()) } answers { firstArg<String>() in permissions }
        every { source.source() } returns console
        every { plugin.server.pluginManager } returns mockk(relaxUnitFun = true)
        every { plugin.isReady() } returns true
        every { plugin.messages } returns messages
        every { plugin.settings } returns settings
        every { plugin.config } returns config
        every { plugin.store } returns store
        every { store.runoff(any()) } returns null
        every { plugin.voteAccess } returns VoteAccessService(plugin)
        every { Bukkit.isPrimaryThread() } returns true
        every { plugin.mainDispatcher } returns mayorSystem.util.PaperMainDispatcher(plugin)
        every { store.highestWinnerTermOrNull() } returns null
        every { plugin.termService.previewTimeline(any(), any()) } returns (1 to 2)
        every { plugin.termService.isElectionOpen(any(), 2, false) } answers {
            config.getString("admin.election_override.2") == "OPEN"
        }
        every { plugin.name } returns "MayorSystem"
        every { plugin.perks } returns mayorSystem.perks.PerkService(plugin)
        every { store.listRequestsForCandidate(2, playerId, any()) } returns emptyList()
        config.set("perks.sections.basic.perks.a.enabled", true)
        config.set("perks.sections.basic.perks.b.enabled", true)
        config.set("perks.sections.basic.perks.c.enabled", true)
        config.set("admin.election_override.2", "OPEN")
        every { settings.titleCommandAliasEnabled } returns false
        every { settings.isDisabled(SystemGateOption.ACTIONS) } returns false
        every { settings.isPaused(SystemGateOption.ACTIONS) } returns false
        every { settings.publicEnabled } returns true
        every { settings.anonymousVoting } returns false
        every { settings.allowVoteChange } returns false
        every { settings.consecutiveTermLimit } returns 0
        every { settings.stepdownAllowReapply } returns false
        every { settings.applyPlaytimeMinutes } returns 2
        every { settings.applyCost } returns 0.0
        every { settings.perksAllowed(2) } returns 0
        every { settings.displayReward } answers { DisplayRewardSettings.from(config, false, "mayor") }
        every { store.hasActiveCandidate(2, any()) } returns true
        every { store.hasVoted(2, playerId) } returns false
        every { store.peekActiveApplyBan(playerId, any()) } returns null
        every { store.candidateEntry(2, playerId) } returns null
        every { plugin.applyFlow.isPendingReview(playerId, 2) } returns false
        every { store.winner(1) } returns null
        every { messages.msg(console, any(), any()) } answers { results += secondArg<String>() to thirdArg() }
        every { manager.captionRegistry() } returns mockk()
        every { manager.commandBuilder("mayor") } answers { Command.newBuilder("mayor", CommandMeta.empty()) }
        every { manager.command(any<Command.Builder<out Source>>()) } answers {
            commands += firstArg<Command.Builder<out Source>>().build()
            manager
        }
        MonitoringCommands(CommandContext(plugin, manager)).register()
    }

    @AfterTest
    fun tearDown() = unmockkStatic(Bukkit::class)

    @Test
    fun `doctor registers first and a health-only console sees restricted sections without sensitive reads`() {
        assertEquals(listOf("mayor", "admin", "doctor", "player"), route().components().map { it.name() })
        assertEquals(Permission.of(Perms.ADMIN_HEALTH_VIEW), route().commandPermission())
        assertTrue(route().senderType().isEmpty)

        assertEquals(listOf("header", "vote.restricted", "apply.restricted", "reward.restricted"), execute())
        verify(exactly = 0) { store.hasVoted(any(), any()) }
        verify(exactly = 0) { store.peekActiveApplyBan(any(), any()) }
        verify(exactly = 0) { store.winner(any()) }
    }

    @Test
    fun `doctor never records a schedule pause during eligibility checks`() {
        every { Bukkit.isPrimaryThread() } returns true
        config.set("pause.enabled", true)
        config.set("pause.options", listOf("SCHEDULE"))
        config.set("term.first_term_start", "2099-01-01T00:00:00Z")
        every { plugin.settings } returns Settings.from(config)
        every { plugin.hasStore() } returns true
        every { store.isReady() } returns true
        every { store.pendingRunoff(any()) } returns null
        every { plugin.termService } returns mayorSystem.elections.TermService(plugin)
        every { plugin.saveConfig() } returns Unit
        every { store.highestWinnerTermOrNull() } returns null
        execute()
        assertEquals(null, config.getString("admin.pause.started_at"))
        verify(exactly = 0) { plugin.saveConfig() }
    }

    @Test
    fun `missing permission and offline targets stop before report reads`() {
        permissions.clear()
        assertEquals(emptyList(), execute())
        assertEquals(listOf("errors.no_permission"), results.map { it.first })
        verify(exactly = 0) { Bukkit.getPlayerExact(any()) }

        permissions += Perms.ADMIN_HEALTH_VIEW
        every { player.isOnline } returns false
        assertEquals(listOf("player_offline"), execute())
        verify(exactly = 0) { plugin.termService }
    }

    @Test
    fun `voting respects overrides prior ballots and available choices`() {
        permissions += Perms.ADMIN_AUDIT_VIEW
        assertTrue("vote.eligible" in execute())
        every { store.hasVoted(2, playerId) } returns true
        assertTrue("vote.already_voted" in execute())
        every { settings.allowVoteChange } returns true
        every { store.votedFor(2, playerId) } returns playerId
        every { store.hasActiveCandidate(2, playerId) } returns false
        assertTrue("vote.no_other_candidates" in execute())
        config.set("admin.election_override.2", "CLOSED")
        assertTrue("vote.closed" in execute())
    }

    @Test
    fun `applications use active bans and stepped-down reapplication without running ban cleanup`() {
        permissions += Perms.ADMIN_CANDIDATES_APPLYBAN
        val now = OffsetDateTime.now()
        every { store.peekActiveApplyBan(playerId, any()) } returns ApplyBan(playerId, "Alice", false, now.plusMinutes(2), now)
        assertTrue("apply.temporary_ban" in execute())
        every { store.peekActiveApplyBan(playerId, any()) } returns null
        every { store.candidateEntry(2, playerId) } returns CandidateEntry(playerId, "Alice", CandidateStatus.REMOVED)
        assertTrue("apply.removed" in execute())
        every { settings.stepdownAllowReapply } returns true
        every { store.candidateSteppedDown(2, playerId) } returns true
        assertTrue("apply.eligible" in execute())
        verify(exactly = 0) { store.activeApplyBan(any()) }
    }

    @Test
    fun `a perk beyond the final visible slot cannot satisfy the required count`() {
        permissions += Perms.ADMIN_CANDIDATES_APPLYBAN
        repeat(26) { config.set("perks.sections.basic.perks.extra$it.enabled", true) }
        every { settings.perksAllowed(2) } returns 29
        assertTrue("apply.insufficient_perks" in execute())
        every { settings.perksAllowed(2) } returns 28
        assertTrue("apply.eligible_with_perks" in execute())
    }

    @Test
    fun `an empty catalog blocks the application wizard`() {
        permissions += Perms.ADMIN_CANDIDATES_APPLYBAN
        config.set("perks.sections.basic.pick_limit", 1)
        every { settings.perksAllowed(2) } returns 2
        assertTrue("apply.insufficient_perks" in execute())
        config.set("perks.sections", null)
        assertTrue("apply.insufficient_perks" in execute())
    }

    @Test
    fun `hidden targets are indistinguishable from offline players`() {
        val viewer = mockk<Player>()
        every { source.source() } returns viewer
        every { viewer.hasPermission(Perms.ADMIN_HEALTH_VIEW) } returns true
        every { viewer.canSee(player) } returns false
        every { Bukkit.getOnlinePlayers() } returns mutableSetOf(player)
        every { messages.msg(viewer, any(), any()) } answers { results += secondArg<String>() to thirdArg() }
        assertEquals(listOf("player_offline"), execute())
        val suggestions = route().components().last().suggestionProvider()
            .suggestionsFuture(CloudContext(source, manager), org.incendo.cloud.context.CommandInput.empty()).join()
        assertTrue(suggestions.none())
    }

    @Test
    fun `applications report playtime and the fee without withdrawing money`() {
        permissions += Perms.ADMIN_CANDIDATES_APPLYBAN
        every { settings.applyPlaytimeMinutes } returns 3
        assertTrue("apply.playtime" in execute())

        every { settings.applyPlaytimeMinutes } returns 2
        every { settings.applyCost } returns 20.0
        val economy = mockk<EconomyHook>()
        every { plugin.economy } returns economy
        every { economy.isAvailable() } returns true
        every { economy.has(player, 20.0) } returns false
        assertTrue("apply.insufficient_funds" in execute())

        every { economy.has(player, 20.0) } returns true
        every { settings.perksAllowed(2) } returns 3
        assertTrue("apply.eligible_with_perks" in execute())
        assertEquals(mapOf("perks" to "3"), results.single { it.first.endsWith("eligible_with_perks") }.second)
        verify(exactly = 0) { economy.withdraw(any(), any()) }
    }

    @Test
    fun `rewards require the current mayor and use the resolved mode without granting permissions`() {
        permissions += Perms.ADMIN_REWARD_VIEW
        assertTrue("reward.not_mayor" in execute())
        every { store.winner(1) } returns playerId
        config.set("display_reward.enabled", true)
        config.set("display_reward.rank.enabled", true)
        every { plugin.hasMayorUsernamePrefix() } returns true
        val permissionsProvider = mockk<PermissionGroupProvider>()
        val rewards = mockk<MayorUsernamePrefixService>()
        every { plugin.permissionGroups } returns permissionsProvider
        every { permissionsProvider.available } returns true
        every { plugin.mayorUsernamePrefix } returns rewards
        every { rewards.deluxeTags } returns mayorSystem.rewards.DeluxeTagsIntegration(plugin)
        every { rewards.displayRewardModeForOnline(playerId) } returns DisplayRewardMode.RANK
        assertTrue("reward.rank_eligible" in execute())
        config.set("display_reward.permissions.admin_view", "staff.reward.inspect")
        assertTrue("reward.restricted" in execute())
        permissions += "staff.reward.inspect"
        assertTrue("reward.rank_eligible" in execute())

        every { rewards.displayRewardModeForOnline(playerId) } returns DisplayRewardMode.BOTH
        config.set("display_reward.tag.enabled", true)
        every { plugin.server.pluginManager.getPlugin("DeluxeTags") } returns null
        every { plugin.server.getPluginCommand("tags") } returns null
        every { plugin.server.getPluginCommand("deluxetags:tags") } returns null
        assertTrue(execute().containsAll(listOf("reward.rank_eligible", "reward.tag_unavailable")))
        verify(exactly = 0) { rewards.syncPlayer(any()) }
        verify(exactly = 0) { permissionsProvider.grantGroup(any(), any(), any()) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun route(): Command<Source> = commands.first() as Command<Source>

    private fun execute(): List<String> {
        results.clear()
        val context = CloudContext(source, manager)
        context.store("player", "Alice")
        kotlinx.coroutines.runBlocking {
            every { plugin.scope } returns this@runBlocking
            route().commandExecutionHandler().execute(context)
        }
        return results.map { it.first }.filter { it.startsWith("admin.doctor.") }.map { it.removePrefix("admin.doctor.") }
    }
}
