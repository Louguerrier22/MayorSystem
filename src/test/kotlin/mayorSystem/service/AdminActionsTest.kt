package mayorSystem.service

import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkStatic
import io.mockk.verify
import java.util.UUID
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import mayorSystem.MayorPlugin
import mayorSystem.config.Settings
import mayorSystem.data.CandidateEntry
import mayorSystem.data.CandidateStatus
import mayorSystem.data.MayorStore
import mayorSystem.data.RequestStatus
import mayorSystem.elections.TermService
import mayorSystem.monitoring.AuditService
import mayorSystem.perks.PerkService
import mayorSystem.rewards.DisplayRewardMode
import mayorSystem.rewards.DisplayRewardTargetType
import mayorSystem.security.Perms
import mayorSystem.util.PaperMainDispatcher
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.configuration.file.YamlConfiguration

class AdminActionsTest {
    @BeforeTest
    fun setupBukkitThread() {
        mockkStatic(Bukkit::class)
        every { Bukkit.isPrimaryThread() } returns true
    }

    @AfterTest
    fun tearDownBukkitThread() {
        unmockkStatic(Bukkit::class)
    }

    @Test
    fun `resetElectionTerms clears election admin state and moves first term start far future`() {
        val config = YamlConfiguration().apply {
            set("title.name", "Mayor")
            set("title.player_prefix", "<gold><bold>%title_name%</bold></gold>")
            set("title.username_group_enabled", false)
            set("title.username_group", "mayor_current")
            set("title.chat_prefix", "<gold><bold>%title_name%</bold></gold> <dark_gray>>></dark_gray> ")
            set("enabled", true)
            set("public_enabled", true)
            set("pause.enabled", true)
            set("pause.options", listOf("SCHEDULE", "ACTIONS", "PERKS", "MAYOR_NPC", "BROADCASTS"))
            set("term.length", "P14D")
            set("term.vote_window", "P3D")
            set("term.election_after_term_end", false)
            set("term.first_term_start", "2026-03-24T17:02:40.385332190-05:00")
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
            set("admin.election_override.2", "OPEN")
            set("admin.forced_mayor.2.uuid", "00000000-0000-0000-0000-000000000999")
            set("admin.forced_mayor.2.name", "Alice")
            set("admin.term_start_override.2", "2026-04-09T20:33:32.599487100Z")
            set("admin.mayor_vacant.2", true)
            set("admin.pause.total_ms", 1234L)
            set("admin.pause.started_at", "2026-04-09T20:00:00Z")
        }

        var settings = Settings.from(config)
        val store = mockk<MayorStore>(relaxed = true)
        val perks = mockk<PerkService>(relaxed = true, relaxUnitFun = true)
        val audit = mockk<AuditService>(relaxed = true)
        val plugin = mockk<MayorPlugin>(relaxed = true)

        every { plugin.config } returns config
        every { plugin.settings } answers { settings }
        every { plugin.store } returns store
        every { plugin.perks } returns perks
        every { plugin.audit } returns audit
        every { plugin.actionCoordinator } returns ActionCoordinator()
        every { plugin.logger } returns Logger.getLogger("AdminActionsTest")
        every { plugin.mainDispatcher } returns PaperMainDispatcher(plugin)
        every { plugin.hasTermService() } returns false
        every { plugin.hasMayorNpc() } returns false
        every { plugin.hasMayorUsernamePrefix() } returns false
        every { plugin.saveConfig() } just runs
        every { plugin.reloadSettingsOnly() } answers {
            settings = Settings.from(config)
        }

        val result = runBlocking { AdminActions(plugin).resetElectionTerms(actor = null) }

        assertTrue(result.isSuccess)
        assertEquals("9999-12-31T23:59:59-05:00", config.getString("term.first_term_start"))
        assertEquals(false, config.getBoolean("pause.enabled"))
        assertNull(config.getConfigurationSection("admin.election_override"))
        assertNull(config.getConfigurationSection("admin.forced_mayor"))
        assertNull(config.getConfigurationSection("admin.term_start_override"))
        assertNull(config.getConfigurationSection("admin.mayor_vacant"))
        assertNull(config.getConfigurationSection("admin.pause"))
        verify(exactly = 1) { store.resetTermData() }
        verify(exactly = 1) { perks.rebuildActiveEffectsForTerm(-1) }
    }

    @Test
    fun `resetElectionTerms uses far future first term start even when current config is invalid`() {
        val config = YamlConfiguration().apply {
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
            set("term.first_term_start", "not-a-date")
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
        }

        var settings = Settings.from(
            YamlConfiguration().apply {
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
                set("term.first_term_start", "2026-01-01T00:00:00Z")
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
            }
        )
        val store = mockk<MayorStore>(relaxed = true)
        val perks = mockk<PerkService>(relaxed = true, relaxUnitFun = true)
        val audit = mockk<AuditService>(relaxed = true)
        val plugin = mockk<MayorPlugin>(relaxed = true)

        every { plugin.config } returns config
        every { plugin.settings } answers { settings }
        every { plugin.store } returns store
        every { plugin.perks } returns perks
        every { plugin.audit } returns audit
        every { plugin.actionCoordinator } returns ActionCoordinator()
        every { plugin.logger } returns Logger.getLogger("AdminActionsTest")
        every { plugin.mainDispatcher } returns PaperMainDispatcher(plugin)
        every { plugin.hasTermService() } returns false
        every { plugin.hasMayorNpc() } returns false
        every { plugin.hasMayorUsernamePrefix() } returns false
        every { plugin.saveConfig() } just runs
        every { plugin.reloadSettingsOnly() } answers {
            settings = Settings.from(
                config.apply { set("term.first_term_start", config.getString("term.first_term_start")) }
            )
        }
        val result = runBlocking { AdminActions(plugin).resetElectionTerms(actor = null) }

        assertTrue(result.isSuccess)
        assertEquals("9999-12-31T23:59:59-05:00", config.getString("term.first_term_start"))
    }

    @Test
    fun `updateSettingsConfig rejects first term start changes after term zero`() {
        val config = baseSettingsConfig()
        var settings = Settings.from(config)
        val store = mockk<MayorStore>(relaxed = true)
        val audit = mockk<AuditService>(relaxed = true)
        val termService = mockk<TermService>()
        val plugin = mockk<MayorPlugin>(relaxed = true)

        every { plugin.config } returns config
        every { plugin.settings } answers { settings }
        every { plugin.store } returns store
        every { plugin.audit } returns audit
        every { plugin.actionCoordinator } returns ActionCoordinator()
        every { plugin.logger } returns Logger.getLogger("AdminActionsTest")
        every { plugin.mainDispatcher } returns PaperMainDispatcher(plugin)
        every { plugin.hasTermService() } returns true
        every { plugin.termService } returns termService
        every { termService.computeNow() } returns (1 to 2)
        every { plugin.saveConfig() } just runs
        every { plugin.reloadSettingsOnly() } answers {
            settings = Settings.from(config)
        }

        val result = runBlocking {
            AdminActions(plugin).updateSettingsConfig(
                null,
                "term.first_term_start",
                "2026-02-01T00:00:00Z",
                "admin.settings.first_term_start_set"
            )
        }

        assertTrue(result is ActionResult.Rejected)
        assertEquals("admin.settings.first_term_start_locked", result.key)
        assertEquals("2026-01-01T00:00:00Z", config.getString("term.first_term_start"))
    }

    @Test
    fun `updateSettingsConfig rejects first term start changes during term zero`() {
        val config = baseSettingsConfig()
        var settings = Settings.from(config)
        val store = mockk<MayorStore>(relaxed = true)
        val audit = mockk<AuditService>(relaxed = true)
        val termService = mockk<TermService>()
        val plugin = mockk<MayorPlugin>(relaxed = true)

        every { plugin.config } returns config
        every { plugin.settings } answers { settings }
        every { plugin.store } returns store
        every { plugin.audit } returns audit
        every { plugin.actionCoordinator } returns ActionCoordinator()
        every { plugin.logger } returns Logger.getLogger("AdminActionsTest")
        every { plugin.mainDispatcher } returns PaperMainDispatcher(plugin)
        every { plugin.hasTermService() } returns true
        every { plugin.termService } returns termService
        every { termService.computeNow() } returns (0 to 1)
        every { plugin.saveConfig() } just runs
        every { plugin.reloadSettingsOnly() } answers {
            settings = Settings.from(config)
        }

        val result = runBlocking {
            AdminActions(plugin).updateSettingsConfig(
                null,
                "term.first_term_start",
                "2026-02-01T00:00:00Z",
                "admin.settings.first_term_start_set"
            )
        }

        assertTrue(result is ActionResult.Rejected)
        assertEquals("admin.settings.first_term_start_locked", result.key)
        assertEquals("2026-01-01T00:00:00Z", config.getString("term.first_term_start"))
    }

    @Test
    fun `updateSettingsConfig rejects term duration changes after schedule starts`() {
        val config = baseSettingsConfig()
        var settings = Settings.from(config)
        val store = mockk<MayorStore>(relaxed = true)
        val audit = mockk<AuditService>(relaxed = true)
        val termService = mockk<TermService>()
        val plugin = mockk<MayorPlugin>(relaxed = true)

        every { plugin.config } returns config
        every { plugin.settings } answers { settings }
        every { plugin.store } returns store
        every { plugin.audit } returns audit
        every { plugin.actionCoordinator } returns ActionCoordinator()
        every { plugin.logger } returns Logger.getLogger("AdminActionsTest")
        every { plugin.mainDispatcher } returns PaperMainDispatcher(plugin)
        every { plugin.hasTermService() } returns true
        every { plugin.termService } returns termService
        every { termService.computeNow() } returns (0 to 1)
        every { plugin.saveConfig() } just runs
        every { plugin.reloadSettingsOnly() } answers {
            settings = Settings.from(config)
        }

        val result = runBlocking {
            AdminActions(plugin).updateSettingsConfig(
                null,
                "term.length",
                "P7D",
                "admin.settings.term_length_set"
            )
        }

        assertTrue(result is ActionResult.Rejected)
        assertEquals("admin.settings.first_term_start_locked", result.key)
        assertEquals("P14D", config.getString("term.length"))
    }

    @Test
    fun `updateSettingsConfig writes config reloads settings and audits change`() {
        val config = baseSettingsConfig()
        var settings = Settings.from(config)
        val store = mockk<MayorStore>(relaxed = true)
        val audit = mockk<AuditService>(relaxed = true)
        val plugin = mockk<MayorPlugin>(relaxed = true)

        every { plugin.config } returns config
        every { plugin.settings } answers { settings }
        every { plugin.store } returns store
        every { plugin.audit } returns audit
        every { plugin.actionCoordinator } returns ActionCoordinator()
        every { plugin.logger } returns Logger.getLogger("AdminActionsTest")
        every { plugin.mainDispatcher } returns PaperMainDispatcher(plugin)
        every { plugin.hasTermService() } returns false
        every { plugin.saveConfig() } just runs
        every { plugin.reloadSettingsOnly() } answers {
            settings = Settings.from(config)
        }

        val result = runBlocking {
            AdminActions(plugin).updateSettingsConfig(null, "election.allow_vote_change", false)
        }

        assertTrue(result.isSuccess)
        assertEquals(false, config.getBoolean("election.allow_vote_change"))
        verify(exactly = 1) { plugin.saveConfig() }
        verify(exactly = 1) { plugin.reloadSettingsOnly() }
        verify(exactly = 1) {
            audit.log(
                actorUuid = null,
                actorName = "CONSOLE",
                action = "CONFIG_SET",
                term = null,
                target = null,
                details = match {
                    it["path"] == "election.allow_vote_change" &&
                        it["from"] == "true" &&
                        it["to"] == "false" &&
                        it["reload"] == "false"
                }
            )
        }
    }

    @Test
    fun `display reward config update preserves reload and cleanup side effects`() {
        val config = baseSettingsConfig()
        var settings = Settings.from(config)
        val store = mockk<MayorStore>(relaxed = true)
        val perks = mockk<PerkService>(relaxed = true, relaxUnitFun = true)
        val audit = mockk<AuditService>(relaxed = true)
        val plugin = mockk<MayorPlugin>(relaxed = true)

        every { plugin.config } returns config
        every { plugin.settings } answers { settings }
        every { plugin.store } returns store
        every { plugin.perks } returns perks
        every { plugin.audit } returns audit
        every { plugin.actionCoordinator } returns ActionCoordinator()
        every { plugin.logger } returns Logger.getLogger("AdminActionsTest")
        every { plugin.mainDispatcher } returns PaperMainDispatcher(plugin)
        every { plugin.hasDisplayRewardTags() } returns false
        every { plugin.hasMayorUsernamePrefix() } returns false
        every { plugin.saveConfig() } just runs
        every { plugin.reloadSettingsOnly() } answers {
            settings = Settings.from(config)
        }

        val result = runBlocking {
            AdminActions(plugin).setDisplayRewardDefaultMode(null, DisplayRewardMode.BOTH)
        }

        assertTrue(result.isSuccess)
        assertEquals("BOTH", config.getString("display_reward.default_mode"))
        verify(exactly = 1) { plugin.reloadSettingsOnly() }
    }

    @Test
    fun `reward appearance editors cannot change the reward assignment policy`() {
        val plugin = mockAdminActionsPlugin(mockk(relaxed = true))
        val editor = mockk<Player>(relaxed = true)
        every { editor.hasPermission(Perms.ADMIN_REWARD_EDIT) } returns true
        val actions = AdminActions(plugin)

        val result = runBlocking { actions.setDisplayRewardDefaultMode(editor, DisplayRewardMode.BOTH) }

        assertTrue(result is ActionResult.Rejected)
        assertEquals("errors.no_permission", result.key)
        assertNull(plugin.config.getString("display_reward.default_mode"))
        verify(exactly = 0) { plugin.saveConfig() }
    }

    @Test
    fun `reward authority holders can change the reward assignment policy`() {
        val plugin = mockAdminActionsPlugin(mockk(relaxed = true))
        val editor = mockk<Player>(relaxed = true)
        every { editor.hasPermission(any<String>()) } returns false
        every { editor.hasPermission(Perms.ADMIN_REWARD_EDIT) } returns true
        every { editor.hasPermission(Perms.REWARD_AUTHORITY) } returns true

        val result = runBlocking { AdminActions(plugin).setDisplayRewardDefaultMode(editor, DisplayRewardMode.BOTH) }

        assertTrue(result.isSuccess)
        assertEquals("BOTH", plugin.config.getString("display_reward.default_mode"))
    }

    @Test
    fun `settings editors cannot write reward group paths through the generic config writer`() {
        val plugin = mockAdminActionsPlugin(mockk(relaxed = true))
        val editor = mockk<Player>(relaxed = true)
        every { editor.hasPermission(any<String>()) } returns false
        every { editor.hasPermission(Perms.ADMIN_SETTINGS_EDIT) } returns true
        val actions = AdminActions(plugin)

        for (path in listOf("display_reward.rank.luckperms_group", "title.username_group", "display_reward.default_mode")) {
            val result = runBlocking { actions.updateConfig(editor, path, "owner", reload = false) }
            assertTrue(result is ActionResult.Rejected, path)
            assertEquals("errors.no_permission", result.key)
        }
        assertNull(plugin.config.getString("display_reward.rank.luckperms_group"))
        verify(exactly = 0) { plugin.saveConfig() }
    }

    @Test
    fun `reward tag text cannot carry click actions`() {
        val plugin = mockAdminActionsPlugin(mockk(relaxed = true))
        val editor = mockk<Player>(relaxed = true)
        every { editor.hasPermission(Perms.ADMIN_REWARD_EDIT) } returns true

        val result = runBlocking {
            AdminActions(plugin).updateDisplayRewardConfig(
                editor,
                "display_reward.tag.display",
                "<click:run_command:'/op Eve'><gold>[Mayor]</gold></click>",
                "admin.settings.display_reward_tag_display_set"
            )
        }

        assertTrue(result is ActionResult.Rejected)
        assertEquals("admin.settings.display_reward_text_interactive", result.key)
        assertNull(plugin.config.getString("display_reward.tag.display"))
    }

    @Test
    fun `reward appearance editors can still update a tag description`() {
        val plugin = mockAdminActionsPlugin(mockk(relaxed = true))
        val editor = mockk<Player>(relaxed = true)
        every { editor.hasPermission(Perms.ADMIN_REWARD_EDIT) } returns true

        val result = runBlocking {
            AdminActions(plugin).updateDisplayRewardConfig(
                editor,
                "display_reward.tag.description",
                "Elected mayor",
                "admin.settings.display_reward_tag_description_set"
            )
        }

        assertTrue(result.isSuccess)
        assertEquals("Elected mayor", plugin.config.getString("display_reward.tag.description"))
    }

    @Test
    fun `display reward user target rejects unknown never joined names`() {
        val store = mockk<MayorStore>(relaxed = true)
        val plugin = mockAdminActionsPlugin(store)

        every { plugin.playerIdentities.knownUuidByName("definitely_not_a_real_player") } returns null

        val result = runBlocking {
            AdminActions(plugin).setDisplayRewardTarget(
                null,
                DisplayRewardTargetType.USER,
                "definitely_not_a_real_player",
                DisplayRewardMode.RANK
            )
        }

        assertTrue(result is ActionResult.Rejected)
        assertEquals("admin.settings.display_reward_target_invalid", result.key)
        verify(exactly = 0) { plugin.saveConfig() }
    }

    @Test
    fun `display reward user target accepts cached known names`() {
        val uuid = UUID.fromString("00000000-0000-0000-0000-000000000777")
        val store = mockk<MayorStore>(relaxed = true)
        val plugin = mockAdminActionsPlugin(store)

        every { plugin.playerIdentities.knownUuidByName("Alice") } returns uuid
        every { plugin.playerDisplayNames.resolve(uuid, "Alice") } returns PlayerDisplayNameService.ResolvedPlayerName(
            mini = "Alice",
            plain = "Alice",
            usesLuckPermsPrefix = false
        )

        val result = runBlocking {
            AdminActions(plugin).setDisplayRewardTarget(null, DisplayRewardTargetType.USER, "Alice", DisplayRewardMode.RANK)
        }

        assertTrue(result.isSuccess)
        assertEquals("RANK", plugin.config.getString("display_reward.targets.users.${uuid.toString().lowercase()}"))
        assertEquals("Alice", plugin.config.getString("admin.display_reward.target_user_names.${uuid.toString().lowercase()}"))
        verify(atLeast = 1) { plugin.saveConfig() }
    }

    @Test
    fun `display reward user inspect reports effective default mode when no user override exists`() {
        val uuid = UUID.fromString("00000000-0000-0000-0000-000000000777")
        val store = mockk<MayorStore>(relaxed = true)
        val plugin = mockAdminActionsPlugin(store)

        every { plugin.playerIdentities.knownUuidByName("Alice") } returns uuid
        every { plugin.playerDisplayNames.resolve(uuid, "Alice") } returns PlayerDisplayNameService.ResolvedPlayerName(
            mini = "Alice",
            plain = "Alice",
            usesLuckPermsPrefix = false
        )

        val result = AdminActions(plugin).inspectDisplayRewardTarget(null, DisplayRewardTargetType.USER, "Alice")

        assertTrue(result is ActionResult.Success)
        assertEquals("admin.settings.display_reward_target_inspect", result.key)
        assertEquals("Alice", result.placeholders["target"])
        assertEquals("Rank", result.placeholders["mode"])
    }

    @Test
    fun `perk config update reloads catalog and rebuilds inactive effects when schedule missing`() {
        val store = mockk<MayorStore>(relaxed = true)
        val perks = mockk<PerkService>(relaxed = true, relaxUnitFun = true)
        val plugin = mockAdminActionsPlugin(store, perks)

        val result = runBlocking {
            AdminActions(plugin).setPerkSectionEnabled(null, "farming", false)
        }

        assertTrue(result.isSuccess)
        assertEquals(false, plugin.config.getBoolean("perks.sections.farming.enabled"))
        verify(exactly = 1) { perks.reloadFromConfig() }
        verify(exactly = 0) { perks.rebuildActiveEffectsForTerm(any()) }
    }

    @Test
    fun `settlement serializes approval and reset and rechecks staff access`() = runBlocking {
        val store = mockk<MayorStore>(relaxed = true)
        val plugin = mockAdminActionsPlugin(store)
        val actor = mockk<Player>(relaxed = true)
        var allowed = true
        every { plugin.hasTermService() } returns true
        every { actor.hasPermission(any<String>()) } answers { allowed }
        val actions = AdminActions(plugin)
        val pending = plugin.termService.withElectionWrite {
            listOf(
                async(start = CoroutineStart.UNDISPATCHED) { actions.setRequestStatus(actor, 1, 7, RequestStatus.DENIED) },
                async(start = CoroutineStart.UNDISPATCHED) { actions.resetElectionTerms(actor) }
            ).also { allowed = false }
        }
        pending.forEach { assertTrue(it.await() is ActionResult.Rejected) }
        verify(exactly = 0) { store.setRequestStatus(any(), any(), any()) }
        verify(exactly = 0) { store.resetTermData() }
    }

    @Test
    fun `an already promoted request cannot be reported as denied`() = runBlocking {
        val store = mockk<MayorStore>(relaxed = true)
        val plugin = mockAdminActionsPlugin(store)
        every { store.requestById(1, 7) } returns null
        val result = AdminActions(plugin).setRequestStatus(null, 1, 7, RequestStatus.DENIED)
        assertTrue(result is ActionResult.Rejected)
        verify(exactly = 0) { store.setRequestStatus(any(), any(), any()) }
    }

    @Test
    fun `setRequestStatus writes request status with permission guard`() {
        val store = mockk<MayorStore>(relaxed = true)
        val plugin = mockAdminActionsPlugin(store)
        val actor = mockk<Player>(relaxed = true)

        every { store.requestById(1, 7) } returns mockk()
        every { actor.hasPermission(Perms.ADMIN_PERKS_REQUESTS) } returns false

        val denied = runBlocking {
            AdminActions(plugin).setRequestStatus(actor, 1, 7, RequestStatus.APPROVED)
        }

        assertTrue(denied is ActionResult.Rejected)
        verify(exactly = 0) { store.setRequestStatus(any(), any(), any()) }

        every { actor.hasPermission(Perms.ADMIN_PERKS_REQUESTS) } returns true

        val approved = runBlocking {
            AdminActions(plugin).setRequestStatus(actor, 1, 7, RequestStatus.APPROVED)
        }

        assertTrue(approved.isSuccess)
        verify(exactly = 1) { store.setRequestStatus(1, 7, RequestStatus.APPROVED) }
    }

    @Test
    fun `setRequestStatus failure logs throwable and returns failure`() {
        val store = mockk<MayorStore>(relaxed = true)
        val logger = CapturingLogger()
        val plugin = mockAdminActionsPlugin(store, logger = logger)
        val boom = IllegalStateException("storage unavailable")

        every { store.requestById(1, 7) } returns mockk()
        every { store.setRequestStatus(1, 7, RequestStatus.APPROVED) } throws boom

        val result = runBlocking {
            AdminActions(plugin).setRequestStatus(null, 1, 7, RequestStatus.APPROVED)
        }

        assertTrue(result is ActionResult.Failure)
        val record = logger.records.single { it.message == "Failed to set request status for #7." }
        assertEquals(Level.SEVERE, record.level)
        assertTrue(record.thrown is IllegalStateException)
        assertEquals(boom.message, record.thrown.message)
    }

    @Test
    fun `setFakeVoteAdjustment writes storage and refreshes leaderboard when active`() {
        val term = 6
        val candidate = UUID.fromString("00000000-0000-0000-0000-000000000777")
        val store = mockk<MayorStore>(relaxed = true)
        val plugin = mockAdminActionsPlugin(store)

        val result = runBlocking {
            AdminActions(plugin).setFakeVoteAdjustment(null, term, candidate, "Dana", 5)
        }

        assertTrue(result.isSuccess)
        verify(exactly = 1) { store.setFakeVoteAdjustment(term, candidate, 5) }
    }

    @Test
    fun `setFakeVoteAdjustment rejects values outside existing vote bounds`() {
        val term = 6
        val candidate = UUID.fromString("00000000-0000-0000-0000-000000000778")
        val store = mockk<MayorStore>(relaxed = true)
        val plugin = mockAdminActionsPlugin(store)

        every { store.realVoteCounts(term) } returns mapOf(candidate to 2)

        val tooLow = runBlocking {
            AdminActions(plugin).setFakeVoteAdjustment(null, term, candidate, "Dana", -3)
        }
        val tooHigh = runBlocking {
            AdminActions(plugin).setFakeVoteAdjustment(null, term, candidate, "Dana", 1_000_001)
        }

        assertTrue(tooLow is ActionResult.Rejected)
        assertEquals("admin.election.fake_votes_invalid", tooLow.key)
        assertTrue(tooHigh is ActionResult.Rejected)
        assertEquals("admin.election.fake_votes_invalid", tooHigh.key)
        verify(exactly = 0) { store.setFakeVoteAdjustment(any(), any(), any()) }
    }

    @Test
    fun `moderation waits for settlement and checks permission again after waiting`() = runBlocking {
        val store = mockk<MayorStore>(relaxed = true)
        val plugin = mockAdminActionsPlugin(store)
        val candidate = UUID.randomUUID()
        val actor = mockk<Player>(relaxed = true)
        var allowed = true
        every { store.candidateEntry(2, candidate) } returns CandidateEntry(candidate, "Alice", CandidateStatus.PROCESS)
        every { actor.hasPermission(Perms.ADMIN_CANDIDATES_PROCESS) } answers { allowed }

        val pending = plugin.termService.withElectionWrite {
            async(start = CoroutineStart.UNDISPATCHED) {
                AdminActions(plugin).setCandidateStatus(actor, 2, candidate, CandidateStatus.ACTIVE, "Alice")
            }.also { allowed = false }
        }

        assertTrue(pending.await() is ActionResult.Rejected)
        verify(exactly = 0) { store.setCandidateStatus(any(), any(), any()) }
    }

    @Test
    fun `setCandidateStatus requires restore permission when reviving removed candidate`() {
        val term = 2
        val candidate = UUID.fromString("00000000-0000-0000-0000-000000000111")
        val actorId = UUID.fromString("00000000-0000-0000-0000-000000000222")
        val store = mockk<MayorStore>(relaxed = true)
        val plugin = mockAdminActionsPlugin(store)
        val actor = mockk<Player>(relaxed = true)

        every { store.candidateEntry(term, candidate) } returns CandidateEntry(candidate, "Alice", CandidateStatus.REMOVED)
        every { actor.uniqueId } returns actorId
        every { actor.name } returns "Moderator"
        every { actor.hasPermission(Perms.ADMIN_CANDIDATES_PROCESS) } returns true
        every { actor.hasPermission(Perms.ADMIN_CANDIDATES_RESTORE) } returns false
        every { actor.hasPermission(Perms.ADMIN_CANDIDATES_REMOVE) } returns false

        val rejected = runBlocking {
            AdminActions(plugin).setCandidateStatus(actor, term, candidate, CandidateStatus.ACTIVE, "Alice")
        }

        assertTrue(rejected is ActionResult.Rejected)
        assertEquals("errors.no_permission", rejected.key)
        verify(exactly = 0) { store.setCandidateStatus(any(), any(), any()) }

        every { actor.hasPermission(Perms.ADMIN_CANDIDATES_RESTORE) } returns true

        val restored = runBlocking {
            AdminActions(plugin).setCandidateStatus(actor, term, candidate, CandidateStatus.ACTIVE, "Alice")
        }

        assertTrue(restored.isSuccess)
        verify(exactly = 1) { store.setCandidateStatus(term, candidate, CandidateStatus.ACTIVE) }
    }

    @Test
    fun `setCandidateStatus allows process permission to return process candidate to active`() {
        val term = 3
        val candidate = UUID.fromString("00000000-0000-0000-0000-000000000333")
        val actorId = UUID.fromString("00000000-0000-0000-0000-000000000444")
        val store = mockk<MayorStore>(relaxed = true)
        val plugin = mockAdminActionsPlugin(store)
        val actor = mockk<Player>(relaxed = true)

        every { store.candidateEntry(term, candidate) } returns CandidateEntry(candidate, "Bob", CandidateStatus.PROCESS)
        every { actor.uniqueId } returns actorId
        every { actor.name } returns "Moderator"
        every { actor.hasPermission(Perms.ADMIN_CANDIDATES_PROCESS) } returns true
        every { actor.hasPermission(Perms.ADMIN_CANDIDATES_RESTORE) } returns false
        every { actor.hasPermission(Perms.ADMIN_CANDIDATES_REMOVE) } returns false

        val result = runBlocking {
            AdminActions(plugin).setCandidateStatus(actor, term, candidate, CandidateStatus.ACTIVE, "Bob")
        }

        assertTrue(result.isSuccess)
        verify(exactly = 1) { store.setCandidateStatus(term, candidate, CandidateStatus.ACTIVE) }
    }

    @Test
    fun `setCandidateStatus requires remove permission for removals`() {
        val term = 4
        val candidate = UUID.fromString("00000000-0000-0000-0000-000000000555")
        val actorId = UUID.fromString("00000000-0000-0000-0000-000000000666")
        val store = mockk<MayorStore>(relaxed = true)
        val plugin = mockAdminActionsPlugin(store)
        val actor = mockk<Player>(relaxed = true)

        every { store.candidateEntry(term, candidate) } returns CandidateEntry(candidate, "Cara", CandidateStatus.PROCESS)
        every { actor.uniqueId } returns actorId
        every { actor.name } returns "Moderator"
        every { actor.hasPermission(Perms.ADMIN_CANDIDATES_PROCESS) } returns true
        every { actor.hasPermission(Perms.ADMIN_CANDIDATES_RESTORE) } returns false
        every { actor.hasPermission(Perms.ADMIN_CANDIDATES_REMOVE) } returns false

        val rejected = runBlocking {
            AdminActions(plugin).setCandidateStatus(actor, term, candidate, CandidateStatus.REMOVED, "Cara")
        }

        assertTrue(rejected is ActionResult.Rejected)
        assertEquals("errors.no_permission", rejected.key)
        verify(exactly = 0) { store.setCandidateStatus(any(), any(), CandidateStatus.REMOVED) }

        every { actor.hasPermission(Perms.ADMIN_CANDIDATES_REMOVE) } returns true

        val removed = runBlocking {
            AdminActions(plugin).setCandidateStatus(actor, term, candidate, CandidateStatus.REMOVED, "Cara")
        }

        assertTrue(removed.isSuccess)
        verify(exactly = 1) { store.setCandidateStatus(term, candidate, CandidateStatus.REMOVED) }
    }

    private fun mockAdminActionsPlugin(
        store: MayorStore,
        perks: PerkService = mockk(relaxed = true, relaxUnitFun = true),
        logger: Logger = Logger.getLogger("AdminActionsTest")
    ): MayorPlugin {
        val config = baseSettingsConfig()
        var settings = Settings.from(config)
        val audit = mockk<AuditService>(relaxed = true)
        val playerIdentities = mockk<PlayerIdentityService>(relaxed = true)
        val playerDisplayNames = mockk<PlayerDisplayNameService>(relaxed = true)
        return mockk(relaxed = true) {
            every { this@mockk.config } returns config
            every { this@mockk.settings } answers { settings }
            every { this@mockk.store } returns store
            every { this@mockk.perks } returns perks
            every { this@mockk.audit } returns audit
            every { this@mockk.actionCoordinator } returns ActionCoordinator()
            every { this@mockk.logger } returns logger
            every { this@mockk.mainDispatcher } returns PaperMainDispatcher(this@mockk)
            every { this@mockk.playerIdentities } returns playerIdentities
            every { this@mockk.playerDisplayNames } returns playerDisplayNames
            every { this@mockk.hasTermService() } returns false
            every { this@mockk.termService } returns TermService(this@mockk)
            every { this@mockk.hasLeaderboardHologram() } returns false
            every { this@mockk.hasDisplayRewardTags() } returns false
            every { this@mockk.hasMayorUsernamePrefix() } returns false
            every { this@mockk.saveConfig() } just runs
            every { this@mockk.reloadSettingsOnly() } answers {
                settings = Settings.from(config)
            }
        }
    }

    private fun baseSettingsConfig(firstTermStart: String = "2026-01-01T00:00:00Z"): YamlConfiguration =
        YamlConfiguration().apply {
            set("title.name", "Mayor")
            set("title.player_prefix", "<gold><bold>%title_name%</bold></gold>")
            set("title.username_group_enabled", false)
            set("title.username_group", "mayor_current")
            set("title.chat_prefix", "<gold><bold>%title_name%</bold></gold> <dark_gray>>></dark_gray> ")
            set("enabled", true)
            set("public_enabled", true)
            set("pause.enabled", false)
            set("pause.options", listOf("SCHEDULE", "ACTIONS", "PERKS", "MAYOR_NPC", "BROADCASTS"))
            set("term.length", "P14D")
            set("term.vote_window", "P3D")
            set("term.election_after_term_end", false)
            set("term.first_term_start", firstTermStart)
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
        }

    private class CapturingLogger : Logger("AdminActionsTest", null) {
        val records = mutableListOf<LogRecord>()

        override fun log(record: LogRecord) {
            records += record
        }
    }
}
