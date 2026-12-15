package mayorSystem.monitoring

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import io.mockk.verifySequence
import java.util.UUID
import mayorSystem.MayorPlugin
import mayorSystem.config.Settings
import mayorSystem.economy.EconomyHook
import mayorSystem.elections.TermService
import mayorSystem.monitoring.HealthSeverity.ERROR
import mayorSystem.monitoring.HealthSeverity.OK
import mayorSystem.monitoring.HealthSeverity.WARN
import org.bukkit.Server
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.PluginManager
import kotlin.test.Test
import kotlin.test.assertEquals

class HealthServiceTest {
    @Test
    fun `closed election with disabled features reports diagnostics in sequence`() {
        val fixture = Fixture()
        fixture.config.set("term.first_term_start", "2026-02-01T00:00:00-05:00")
        fixture.config.set("term.length", "P14D")
        fixture.config.set("term.vote_window", "P3D")
        fixture.config.set("perks.enabled", false)

        assertEquals(
            listOf(
                HealthCheck("config.first_term_start", OK, "term.first_term_start OK", listOf("2026-02-01T00:00-05:00")),
                HealthCheck("config.term_length", OK, "term.length OK", listOf("P14D")),
                HealthCheck("config.vote_window", OK, "term.vote_window OK", listOf("P3D")),
                HealthCheck(
                    "perks.enabled", WARN, "Perks are disabled",
                    suggestion = "Set perks.enabled=true if your server expects term perks."
                ),
                HealthCheck("economy.not_needed", OK, "Economy not required (apply.cost = 0)"),
                HealthCheck(
                    "display_reward.state", WARN, "Display reward is disabled",
                    listOf("default_mode=RANK", "rank=false", "tag=false")
                ),
                HealthCheck("skyblock_style.perks_disabled", OK, "Perks are disabled"),
                HealthCheck(
                    "npc.mayor.disabled", OK, "Mayor NPC is disabled",
                    listOf("provider=auto", "backend=<unknown>")
                ),
                HealthCheck(
                    "hologram.leaderboard.disabled", OK, "Leaderboard hologram is disabled",
                    listOf("available=none", "provider=auto", "backend=<unknown>", "mode=SWITCHING")
                ),
                HealthCheck("store.election_closed", OK, "Election currently closed")
            ),
            fixture.run()
        )
        verifySequence {
            fixture.plugins.getPlugin("Citizens")
            fixture.plugins.getPlugin("FancyNpcs")
            fixture.plugins.getPlugin("FancyNPCs")
            fixture.plugins.getPlugin("DecentHolograms")
            fixture.plugins.getPlugin("FancyHolograms")
        }
    }

    @Test
    fun `misconfigured integrations report exact errors and advice`() {
        val fixture = Fixture()
        fixture.config.set("term.first_term_start", "invalid")
        fixture.config.set("term.length", "two weeks")
        fixture.config.set("perks.sections.skyblock_style.enabled", true)
        fixture.config.set("apply.cost", 15.0)
        fixture.config.set("display_reward.default_mode", "invalid")
        fixture.config.set("npc.mayor.enabled", true)
        fixture.config.set("hologram.leaderboard.enabled", true)
        every { fixture.plugin.perks } returns mockk {
            every { presetPerks() } returns emptyMap()
            every { skyblockStyleAddonName() } returns null
        }
        val economy = mockk<EconomyHook>()
        every { fixture.plugin.economy } returns economy
        every { economy.isAvailable() } returns false
        every { fixture.terms.isElectionOpen(any(), 1) } returns true
        every { fixture.plugin.store.candidates(1, includeRemoved = false) } returns emptyList()

        assertEquals(
            listOf(
                HealthCheck(
                    "config.first_term_start", WARN, "term.first_term_start is missing/invalid",
                    listOf("Current value: invalid"),
                    "Set term.first_term_start to a valid OffsetDateTime (example: 2026-02-01T00:00:00-05:00)."
                ),
                HealthCheck(
                    "config.term_length", ERROR, "term.length is invalid",
                    listOf("Current value: two weeks"), "Use ISO-8601 duration like P14D."
                ),
                HealthCheck(
                    "config.vote_window", ERROR, "term.vote_window is invalid",
                    listOf("Current value: "), "Use ISO-8601 duration like P3D."
                ),
                HealthCheck(
                    "perks.none", ERROR, "No enabled perks found",
                    suggestion = "Enable at least one perk in perks.sections.*.perks.*.enabled."
                ),
                HealthCheck(
                    "economy.vault_missing", ERROR, "Vault plugin not found",
                    listOf("apply.cost is 15.0"), "Install Vault + a Vault-compatible economy plugin, or set apply.cost=0."
                ),
                HealthCheck(
                    "display_reward.state", WARN, "Display reward is disabled",
                    listOf("default_mode=RANK", "rank=false", "tag=false")
                ),
                HealthCheck(
                    "display_reward.default_mode.invalid", ERROR, "Reward Mode is invalid",
                    listOf("display_reward.default_mode=invalid"), "Use RANK, TAG, or BOTH."
                ),
                HealthCheck(
                    "skyblock_style.missing", WARN, "Skyblock-style perks enabled, but addon is missing",
                    listOf("section=skyblock_style"),
                    "Install SystemSkyblockStyleAddon (or SystemSkyblockStyleSystem) or disable the skyblock_style section."
                ),
                HealthCheck(
                    "npc.mayor.no_provider", ERROR, "Mayor NPC enabled but no supported NPC plugin is installed",
                    listOf("provider=auto", "backend=<unknown>"),
                    "Install Citizens or FancyNpcs (then restart), or set npc.mayor.enabled=false."
                ),
                HealthCheck(
                    "hologram.leaderboard.no_plugin", ERROR,
                    "Leaderboard hologram is enabled but no supported hologram plugin is installed",
                    listOf("provider=auto", "backend=<unknown>", "mode=SWITCHING"),
                    "Install/enable DecentHolograms or FancyHolograms, or set hologram.leaderboard.enabled=false."
                ),
                HealthCheck(
                    "store.no_candidates", WARN, "Election is open, but there are no candidates",
                    suggestion = "This is OK for fresh terms, but check if applications are being blocked unexpectedly."
                )
            ),
            fixture.run()
        )
        verifySequence {
            fixture.plugins.getPlugin("Vault")
            economy.isAvailable()
            fixture.plugins.getPlugin("Citizens")
            fixture.plugins.getPlugin("FancyNpcs")
            fixture.plugins.getPlugin("FancyNPCs")
            fixture.plugins.getPlugin("DecentHolograms")
            fixture.plugins.getPlugin("FancyHolograms")
        }
    }

    @Test
    fun `enabled rewards report configuration and provider status before mayor verification`() {
        val fixture = Fixture()
        fixture.config.set("perks.enabled", false)
        fixture.config.set("display_reward.enabled", true)
        fixture.config.set("display_reward.default_mode", "BOTH")
        fixture.config.set("display_reward.rank.enabled", true)
        fixture.config.set("display_reward.rank.luckperms_group", "bad group")
        fixture.config.set("display_reward.tag.enabled", true)
        fixture.config.set("display_reward.tag.deluxe_tag_id", "bad tag")
        fixture.config.set("display_reward.tag.render_before_luckperms", false)
        every { fixture.plugin.isReady() } returns false

        assertEquals(
            listOf(
                HealthCheck(
                    "display_reward.state", OK, "Display reward is enabled",
                    listOf("default_mode=BOTH", "rank=true", "tag=true")
                ),
                HealthCheck(
                    "luckperms.group.invalid", ERROR, "Rank reward group is invalid",
                    listOf("display_reward.rank.luckperms_group=bad group"),
                    "Use only letters, numbers, _, -, . for the rank group."
                ),
                HealthCheck(
                    "luckperms.plugin.missing", WARN, "LuckPerms is not enabled",
                    listOf("rank_reward=true", "tag_access=true"), "Enable LuckPerms for rank rewards and tag access."
                ),
                HealthCheck(
                    "deluxetags.tag_id.stable", ERROR, "Tag ID setting checked",
                    listOf("configured=true", "uses_default=false")
                ),
                HealthCheck(
                    "deluxetags.description.checked", OK, "Tag description setting checked",
                    listOf("description=Awarded to the only Mayor", "default=Awarded to the only Mayor")
                ),
                HealthCheck(
                    "deluxetags.display.placeholder_order", OK, "Display placeholder order",
                    listOf(
                        "Use %deluxetags_tag% before LuckPerms prefix/rank in visible formats.",
                        "If brace placeholders are required, use {deluxetags_tag}."
                    )
                ),
                HealthCheck(
                    "display_reward.tag_before_rank", OK, "MayorSystem tag placement is off",
                    listOf("Setting: Off", "External display formatting is expected to place the tag.")
                ),
                HealthCheck(
                    "deluxetags.tag_id.invalid", ERROR, "Tag ID is invalid",
                    listOf("The configured tag ID cannot be used."), "Use letters, numbers, _, or - for the tag ID."
                ),
                HealthCheck(
                    "deluxetags.plugin.missing", WARN, "DeluxeTags is not enabled",
                    listOf("The tag reward is unavailable."), "Enable DeluxeTags, then use Sync Reward Now."
                ),
                HealthCheck(
                    "display_reward.mayor_state.skipped", WARN, "Skipped current reward verification",
                    listOf("reason=plugin not ready yet"), "Run Health again after startup finishes."
                )
            ),
            fixture.run().drop(5).dropLast(4)
        )
        verifyOrder {
            fixture.plugins.getPlugin("LuckPerms")
            fixture.plugins.getPlugin("DeluxeTags")
            fixture.plugins.getPlugin("DeluxeTags")
            fixture.server.getPluginCommand("tags")
            fixture.server.getPluginCommand("deluxetags:tags")
            fixture.plugins.getPlugin("Citizens")
            fixture.plugins.getPlugin("FancyNpcs")
            fixture.plugins.getPlugin("FancyNPCs")
            fixture.plugins.getPlugin("DecentHolograms")
            fixture.plugins.getPlugin("FancyHolograms")
        }
        verify(exactly = 2) { fixture.plugins.getPlugin("DeluxeTags") }
    }

    @Test
    fun `active mayor reports stale tracking then deferred cleanup and redacted failure`() {
        val fixture = Fixture()
        val mayor = UUID.randomUUID()
        val previous = UUID.randomUUID()
        val plugin = fixture.plugin
        fixture.config.apply {
            set("perks.enabled", false)
            set("display_reward.enabled", true)
            set("display_reward.rank.enabled", true)
            set("display_reward.tag.deluxe_tag_id", "special_mayor")
            set("admin.display_reward.tracked_uuid", previous.toString())
            set("admin.display_reward.deferred_tag_cleanup.$previous.last_known_name", "Former")
            set("admin.display_reward.last_deluxetags_failure.message", "Failed special_mayor for $previous")
        }
        every { plugin.isReady() } returns true
        every { plugin.hasTermService() } returns true
        every { plugin.store.winner(0) } returns mayor
        every { plugin.playerIdentities } returns mockk()
        every { plugin.playerIdentities.displayName(mayor) } returns "Current"
        every { plugin.playerDisplayNames } returns mockk()
        every { plugin.playerDisplayNames.resolve(mayor, null).plain } returns "Current"
        every { plugin.playerDisplayNames.resolve(previous, any()).plain } returns "Former"

        val cleanup = fixture.run().dropWhile { it.id != "display_reward.tracked.stale" }.take(3)
        assertEquals(listOf("display_reward.tracked.stale", "deluxetags.cleanup.deferred", "deluxetags.last_failure"), cleanup.map { it.id })
        assertEquals(listOf(WARN, WARN, WARN), cleanup.map { it.severity })
        assertEquals(listOf("tracked=Former", "current_mayor=Current"), cleanup[0].details)
        assertEquals(listOf("Former"), cleanup[1].details)
        assertEquals(listOf("Failed configured tag for Unknown player"), cleanup[2].details)
    }

    @Test
    fun `store health exposes queue time and counts without player or database details`() {
        val fixture = Fixture()
        fixture.config.set("perks.enabled", false)
        every { fixture.plugin.store.writeStats() } returns mayorSystem.data.store.StoreWriteStats(2, 7, 1, 1, 500, 1000)
        val check = fixture.run().single { it.id == "store.writes" }
        assertEquals(WARN, check.severity)
        assertEquals(listOf("pending=2, completed=7", "retries=1, failures=1", "last=500 us, max=1000 us (includes queue time)"), check.details)
    }

    @Test
    fun `a failed store reports write failures without reading the disabled backend`() {
        val fixture = Fixture()
        fixture.config.set("perks.enabled", false)
        every { fixture.plugin.store.isReady() } returns false
        every { fixture.plugin.store.writeStats() } returns mayorSystem.data.store.StoreWriteStats(0, 1, 2, 1, 500, 1000)
        val ids = fixture.run().map { it.id }
        assertEquals("config.first_term_start", ids.first())
        assertEquals(listOf("store.unavailable", "store.writes"), ids.takeLast(2))
    }

    @Test
    fun `a write failure during diagnostics still reports the queue`() {
        val fixture = Fixture()
        fixture.config.set("perks.enabled", false)
        every { fixture.terms.isElectionOpen(any(), 1) } returns true
        every { fixture.plugin.store.isReady() } returnsMany listOf(true, false)
        every { fixture.plugin.store.candidates(1, false) } throws mayorSystem.data.StoreUnavailable("Store unavailable")
        every { fixture.plugin.store.writeStats() } returns mayorSystem.data.store.StoreWriteStats(0, 1, 2, 1, 500, 1000)
        assertEquals(listOf("store.unavailable", "store.writes"), fixture.run().takeLast(2).map { it.id })
    }

    private class Fixture {
        val config = YamlConfiguration()
        val plugins = mockk<PluginManager>()
        val server = mockk<Server>()
        val terms = mockk<TermService>()
        val plugin = mockk<MayorPlugin>()

        init {
            config.set("title.username_group_enabled", false)
            every { server.pluginManager } returns plugins
            every { server.getPluginCommand(any()) } returns null
            every { plugins.getPlugin(any()) } returns null
            every { terms.computeCached(any()) } returns (0 to 1)
            every { terms.isElectionOpen(any(), 1) } returns false
            every { plugin.config } returns config
            every { plugin.server } returns server
            every { plugin.store } returns mockk()
            every { plugin.store.isReady() } returns true
            every { plugin.store.writeStats() } returns mayorSystem.data.store.StoreWriteStats(0, 0, 0, 0, 0, 0)
            every { plugin.termService } returns terms
            every { plugin.hasLeaderboardHologram() } returns false
        }

        fun run(): List<HealthCheck> {
            every { plugin.settings } returns Settings.from(config)
            return HealthService(plugin).run()
        }
    }
}
