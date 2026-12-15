package mayorSystem.platform.paper.command

import mayorSystem.monitoring.AdminReports
import mayorSystem.data.store.StoreWriteStats
import mayorSystem.data.CandidateEntry
import mayorSystem.data.CandidateStatus
import mayorSystem.elections.TermService
import java.util.UUID
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import mayorSystem.MayorPlugin
import mayorSystem.application.usecase.AdminSettingsCommandActions
import mayorSystem.candidates.CandidatesCommands
import mayorSystem.config.Messages
import mayorSystem.elections.ElectionsCommands
import mayorSystem.elections.ui.AdminSettingsTermMenu
import mayorSystem.governance.GovernanceCommands
import mayorSystem.maintenance.MaintenanceCommands
import mayorSystem.messaging.MessagingCommands
import mayorSystem.monitoring.MonitoringCommands
import mayorSystem.monitoring.ui.AdminAuditMenu
import mayorSystem.perks.PerksCommands
import mayorSystem.security.Perms
import mayorSystem.service.ActionResult
import mayorSystem.system.SystemCommands
import mayorSystem.ui.GuiManager
import mayorSystem.util.PaperMainDispatcher
import org.bukkit.Bukkit
import org.bukkit.Server
import org.bukkit.command.ConsoleCommandSender
import org.bukkit.entity.Player
import org.bukkit.plugin.PluginManager
import org.bukkit.scheduler.BukkitScheduler
import org.bukkit.scheduler.BukkitTask
import org.incendo.cloud.Command
import org.incendo.cloud.component.CommandComponent.ComponentType
import org.incendo.cloud.context.CommandContext as CloudContext
import org.incendo.cloud.context.CommandInput
import org.incendo.cloud.meta.CommandMeta
import org.incendo.cloud.paper.PaperCommandManager
import org.incendo.cloud.paper.util.sender.PlayerSource
import org.incendo.cloud.paper.util.sender.Source
import org.incendo.cloud.parser.standard.IntegerParser
import org.incendo.cloud.parser.standard.StringParser
import org.incendo.cloud.permission.Permission
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AdminSettingsCommandsTest {
    private val plugin = mockk<MayorPlugin>()
    private val manager = mockk<PaperCommandManager<Source>>()
    private val player = mockk<Player>()
    private val source = mockk<PlayerSource>()
    private val settingsActions = mockk<AdminSettingsCommandActions>()
    private val messages = mockk<Messages>(relaxUnitFun = true)
    private val commands = mutableListOf<Command<out Source>>()

    init {
        val server = mockk<Server>()
        val pluginManager = mockk<PluginManager>(relaxUnitFun = true)
        every { plugin.server } returns server
        every { server.pluginManager } returns pluginManager
        every { plugin.settings.titleCommandAliasEnabled } returns false
        every { plugin.scope } returns CoroutineScope(Dispatchers.Unconfined)
        every { plugin.mainDispatcher } returns PaperMainDispatcher(plugin)
        every { plugin.messages } returns messages
        every { plugin.adminUseCases.settings } returns settingsActions
        every { source.source() } returns player
        every { manager.captionRegistry() } returns mockk()
        every { manager.commandBuilder("mayor") } answers { Command.newBuilder("mayor", CommandMeta.empty()) }
        every { manager.command(any<Command.Builder<out Source>>()) } answers {
            commands += firstArg<Command.Builder<out Source>>().build()
            manager
        }
        coEvery { settingsActions.updateSettingsConfig(player, any(), any(), any(), any()) } answers {
            ActionResult.Success(arg(3), arg(4))
        }
        val context = CommandContext(plugin, manager)
        SystemCommands(context).register()
        GovernanceCommands(context).register()
        ElectionsCommands(context).register()
        CandidatesCommands(context).register()
        PerksCommands(context).register()
        MessagingCommands(context).register()
        AdminReports(context).register()
        MonitoringCommands(context).register()
        MaintenanceCommands(context).register()
    }

    @BeforeTest
    fun setUp() {
        mockkStatic(Bukkit::class)
        every { Bukkit.isPrimaryThread() } returns true
    }

    @AfterTest
    fun tearDown() = unmockkStatic(Bukkit::class)

    @Test
    fun `settings suggestions and sender restrictions stay attached to their original routes`() {
        val menu = route("election_timing")
        val timing = route("election_timing", "value")
        val termStart = route("first_term_start", "value")
        val gate = route("enable_options", "option")
        val perks = route("perks_per_term", "value")

        assertTrue(menu.senderType().isEmpty)
        for (command in listOf(timing, termStart, gate, perks)) {
            assertEquals(PlayerSource::class.java, command.senderType().orElseThrow().type)
            assertEquals(Permission.of(Perms.ADMIN_SETTINGS_EDIT), command.commandPermission())
            assertTrue(command.components().last().required())
        }
        assertIs<IntegerParser<*>>(perks.components().last().parser())
        assertEquals("GREEDY", assertIs<StringParser<*>>(termStart.components().last().parser()).stringMode().name)
        val suggestions = timing.components().last().suggestionProvider()
            .suggestionsFuture(CloudContext(source, manager), CommandInput.empty()).join()
        assertEquals(listOf("while_term", "after_term"), suggestions.map { it.suggestion() })
    }

    @Test
    fun `public toggle parses before checking the master switch and never writes on rejection`() {
        every { plugin.settings.enabled } returns false

        execute("public_enabled", "invalid")
        execute("public_enabled", "YES")

        verifyOrder {
            messages.msg(player, "admin.settings.value_bool_invalid")
            messages.msg(player, "admin.system.master_off")
        }
        coVerify(exactly = 0) { settingsActions.updateSettingsConfig(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `election values preserve types and feedback when saved`() {
        execute("allow_vote_change", "0")
        execute("term_length", "\"P2D\"")
        execute("perks_per_term", -4)
        execute("election_timing", "during_term")

        coVerifyOrder {
            settingsActions.updateSettingsConfig(
                player, "election.allow_vote_change", false, "admin.settings.allow_vote_change_set", mapOf("value" to "false")
            )
            settingsActions.updateSettingsConfig(
                player, "term.length", "PT48H", "admin.settings.term_length_set", mapOf("value" to "PT48H")
            )
            messages.msg(player, "admin.settings.value_min_adjusted", mapOf("value" to "-4", "adjusted" to "0"))
            settingsActions.updateSettingsConfig(
                player, "term.perks_per_term", 0, "admin.settings.perks_per_term_set", mapOf("value" to "0")
            )
            messages.msg(player, "admin.settings.perks_per_term_set", mapOf("value" to "0"))
            settingsActions.updateSettingsConfig(
                player, "term.election_after_term_end", false, "admin.settings.election_timing_set", mapOf("value" to "WHILE_TERM")
            )
        }
    }

    @Test
    fun `menu shortcuts check console and readiness before selecting the destination`() {
        val console = mockk<ConsoleCommandSender>()
        val consoleSource = mockk<Source>()
        every { consoleSource.source() } returns console
        every { plugin.isReady() } returnsMany listOf(false, true)
        val gui = mockk<GuiManager>(relaxUnitFun = true)
        every { plugin.gui } returns gui

        val handler = route("vote_window").commandExecutionHandler()
        handler.execute(CloudContext(consoleSource, manager))
        handler.execute(CloudContext(source, manager))
        handler.execute(CloudContext(source, manager))

        verifyOrder {
            messages.msg(console, "errors.player_only")
            messages.msg(player, "public.loading")
            gui.open(player, ofType<AdminSettingsTermMenu>())
        }
        verify(exactly = 1) { gui.open(any(), any()) }
    }

    @Test
    fun `integer settings keep their different minima and warning policies`() {
        execute("bonus_every", 0)
        execute("chat_prompt_timeout", 5)
        execute("playtime_minutes", -2)
        execute("custom_limit", -3)

        coVerifyOrder {
            settingsActions.updateSettingsConfig(
                player, "term.bonus_term.every_x_terms", 1, "admin.settings.bonus_every_set", mapOf("value" to "1")
            )
            settingsActions.updateSettingsConfig(
                player, "ux.chat_prompt_timeout_seconds", 30, "admin.settings.chat_prompt_timeout_set", mapOf("value" to "30")
            )
            messages.msg(player, "admin.settings.value_min_adjusted", mapOf("value" to "-2", "adjusted" to "0"))
            settingsActions.updateSettingsConfig(
                player, "apply.playtime_minutes", 0, "admin.settings.playtime_set", mapOf("value" to "0")
            )
            messages.msg(player, "admin.settings.value_min_adjusted", mapOf("value" to "-3", "adjusted" to "0"))
            settingsActions.updateSettingsConfig(
                player, "custom_requests.limit_per_term", 0, "admin.settings.custom_limit_set", mapOf("value" to "0")
            )
        }
        verify(exactly = 2) { messages.msg(player, "admin.settings.value_min_adjusted", any()) }
    }

    @Test
    fun `reward routes preserve argument order and view or edit permissions`() {
        val view = Permission.anyOf(
            Permission.of(Perms.ADMIN_REWARD_VIEW),
            Permission.of(Perms.ADMIN_REWARD_EDIT),
            Permission.of(Perms.ADMIN_SETTINGS_EDIT)
        )
        val edit = Permission.anyOf(Permission.of(Perms.ADMIN_REWARD_EDIT), Permission.of(Perms.ADMIN_SETTINGS_EDIT))
        val routes = commands.filter { command ->
            command.components().take(3).map { it.name() } == listOf("mayor", "admin", "reward")
        }
        val expected = listOf(
            "" to view, "tracks" to view, "groups" to view, "users" to view, "health" to view,
            "sync" to edit, "default <mode>" to edit, "list" to view, "list <type>" to view,
            "inspect <type> <target>" to view, "remove <type> <target>" to edit,
            "add <type> <target>" to edit, "add <type> <target> <mode>" to edit,
            "edit <type> <target>" to edit, "edit <type> <target> <mode>" to edit,
            "rank group <value>" to edit, "tag id <value>" to edit, "tag display <value>" to edit,
            "tag description <value>" to edit, "tag before_rank <value>" to edit
        )
        assertEquals(expected, routes.map { command ->
            assertTrue(command.components().take(3).all { it.type() == ComponentType.LITERAL })
            command.components().drop(3).joinToString(" ") { component ->
                when (component.type()) {
                    ComponentType.LITERAL -> component.name()
                    ComponentType.REQUIRED_VARIABLE -> "<${component.name()}>"
                    else -> error("Unexpected reward component $component")
                }
            } to command.commandPermission()
        })
    }

    @Test
    fun `reward choice and tag order controls stay unavailable`() {
        val forbidden = setOf("reward_choice", "choose_reward", "order")
        assertTrue(commands.none { command -> command.components().any { it.name() in forbidden } })
    }

    @Test
    fun `authorized simulation uses human term numbers and withholds results after revocation`() {
        val winner = CandidateEntry(UUID.randomUUID(), "Alice", CandidateStatus.ACTIVE)
        val preview = TermService.ElectionPreview(2, winner, forced = true)
        every { plugin.isReady() } returns true
        every { player.hasPermission(Perms.ADMIN_ELECTION_ELECT) } returnsMany listOf(true, true, true, false)
        coEvery { plugin.termService.previewElection(any()) } returns preview

        repeat(2) { adminRoute("simulate").commandExecutionHandler().execute(CloudContext(source, manager)) }

        verify(exactly = 1) { messages.msg(player, "admin.reports.forced", mapOf("term" to "3", "winner" to "Alice")) }
        verify(exactly = 1) { messages.msg(player, "errors.no_permission") }
    }

    @Test
    fun `reports recheck permissions and return current write statistics`() {
        val simulate = adminRoute("simulate")
        val performance = adminRoute("performance")
        assertEquals(Permission.of(Perms.ADMIN_ELECTION_ELECT), simulate.commandPermission())
        assertEquals(Permission.of(Perms.ADMIN_HEALTH_VIEW), performance.commandPermission())
        assertTrue(simulate.senderType().isEmpty && performance.senderType().isEmpty)
        every { player.hasPermission(Perms.ADMIN_ELECTION_ELECT) } returns false
        every { player.hasPermission(Perms.ADMIN_HEALTH_VIEW) } returns true
        every { plugin.isReady() } returns true
        every { plugin.hasStore() } returns true
        every { plugin.store.backendId } returns "sqlite"
        every { plugin.store.writeStats() } returns StoreWriteStats(2, 3, 4, 5, 6, 7)

        simulate.commandExecutionHandler().execute(CloudContext(source, manager))
        performance.commandExecutionHandler().execute(CloudContext(source, manager))

        verify { messages.msg(player, "errors.no_permission") }
        verify { messages.msg(player, "admin.reports.performance", mapOf(
            "backend" to "sqlite", "pending" to "2", "completed" to "3", "retries" to "4",
            "failures" to "5", "last_us" to "6", "max_us" to "7"
        )) }
    }

    @Test
    fun `monitoring and maintenance routes preserve order and sender restrictions`() {
        val paths = listOf(
            listOf("monitoring"), listOf("audit"), listOf("health"),
            listOf("maintenance"), listOf("debug"), listOf("settings", "reload"), listOf("reload"), listOf("validate")
        )
        val registered = commands.map { it.components().map { component -> component.name() } }
        assertEquals(paths.map { listOf("mayor", "admin") + it }, registered.takeLast(paths.size))
        paths.forEach { assertTrue(adminRoute(*it.toTypedArray()).senderType().isEmpty) }
        assertEquals(Permission.of(Perms.ADMIN_AUDIT_VIEW), adminRoute("audit").commandPermission())
        assertEquals(Permission.of(Perms.ADMIN_HEALTH_VIEW), adminRoute("health").commandPermission())
        assertEquals(adminRoute("settings", "reload").commandPermission(), adminRoute("reload").commandPermission())
        assertEquals(adminRoute("reload").commandPermission(), adminRoute("validate").commandPermission())
        assertEquals(PlayerSource::class.java, adminRoute("npc", "spawn").senderType().orElseThrow().type)
        assertTrue(adminRoute("election", "start").senderType().isEmpty)
    }

    @Test
    fun `audit menu keeps player and readiness feedback in order`() {
        val console = mockk<ConsoleCommandSender>()
        val consoleSource = mockk<Source>()
        val gui = mockk<GuiManager>(relaxUnitFun = true)
        every { consoleSource.source() } returns console
        every { plugin.isReady() } returnsMany listOf(false, true)
        every { plugin.gui } returns gui

        val handler = adminRoute("audit").commandExecutionHandler()
        handler.execute(CloudContext(consoleSource, manager))
        handler.execute(CloudContext(source, manager))
        handler.execute(CloudContext(source, manager))

        verifyOrder {
            messages.msg(console, "errors.player_only")
            messages.msg(player, "public.loading")
            gui.open(player, ofType<AdminAuditMenu>())
        }
        verify(exactly = 1) { gui.open(any(), any()) }
    }

    @Test
    fun `reload aliases dispatch through the main scheduler and reply to the original sender`() {
        val console = mockk<ConsoleCommandSender>()
        val consoleSource = mockk<Source>()
        val scheduler = mockk<BukkitScheduler>()
        val tasks = mutableListOf<Runnable>()
        every { consoleSource.source() } returns console
        every { Bukkit.isPrimaryThread() } returns false
        every { Bukkit.getScheduler() } returns scheduler
        every { plugin.isEnabled } returns true
        every { scheduler.runTask(plugin, capture(tasks)) } returns mockk<BukkitTask>()
        coEvery { settingsActions.reload(any()) } returns ActionResult.Success("admin.reload_ok")

        adminRoute("settings", "reload").commandExecutionHandler().execute(CloudContext(consoleSource, manager))
        adminRoute("reload").commandExecutionHandler().execute(CloudContext(source, manager))

        assertEquals(2, tasks.size)
        coVerify(exactly = 0) { settingsActions.reload(any()) }
        verify(exactly = 0) { messages.msg(any(), any()) }

        tasks.forEach(Runnable::run)

        coVerifyOrder {
            settingsActions.reload(null)
            messages.msg(console, "admin.reload_ok")
            settingsActions.reload(player)
            messages.msg(player, "admin.reload_ok")
        }
    }

    private fun route(vararg path: String): Command<Source> = adminRoute("settings", *path)

    @Suppress("UNCHECKED_CAST")
    private fun adminRoute(vararg path: String): Command<Source> = commands.single {
        it.components().map { component -> component.name() } == listOf("mayor", "admin") + path
    } as Command<Source>

    private fun execute(route: String, value: Any) {
        val context = CloudContext(source, manager)
        context.store("value", value)
        route(route, "value").commandExecutionHandler().execute(context)
    }
}
