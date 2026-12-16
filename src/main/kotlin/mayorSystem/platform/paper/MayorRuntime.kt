package mayorSystem.platform.paper

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import mayorSystem.MayorPlugin
import mayorSystem.application.usecase.AdminUseCases
import mayorSystem.config.ConfigPreflight
import mayorSystem.config.GuiLayouts
import mayorSystem.config.GuiTexts
import mayorSystem.config.Messages
import mayorSystem.config.Settings
import mayorSystem.config.SystemGateOption
import mayorSystem.data.MayorStore
import mayorSystem.data.repository.MayorStoreElectionRepository
import mayorSystem.economy.EconomyHook
import mayorSystem.elections.TermService
import mayorSystem.elections.VoteReminderService
import mayorSystem.hologram.LeaderboardHologramService
import mayorSystem.integration.economy.VaultEconomyProvider
import mayorSystem.integration.election.ElectionIntegrations
import mayorSystem.integration.permissions.LuckPermsPermissionGroupProvider
import mayorSystem.integration.text.NexoTextIntegration
import mayorSystem.messaging.ChatPrompts
import mayorSystem.messaging.MayorBroadcasts
import mayorSystem.monitoring.AuditService
import mayorSystem.monitoring.HealthService
import mayorSystem.npc.MayorNpcService
import mayorSystem.papi.MayorPlaceholderExpansion
import mayorSystem.perks.PerkService
import mayorSystem.platform.paper.addon.AddonPerkSourceRegistry
import mayorSystem.platform.paper.api.MayorSystemApiImpl
import mayorSystem.service.ActionCoordinator
import mayorSystem.service.ActionResult
import mayorSystem.service.AdminActions
import mayorSystem.service.ApplyFlowService
import mayorSystem.service.DisplayRewardTagResolver
import mayorSystem.service.MayorUsernamePrefixService
import mayorSystem.service.OfflinePlayerCache
import mayorSystem.service.PlayerIdentityService
import mayorSystem.service.PlayerDisplayNameService
import mayorSystem.service.SkinService
import mayorSystem.service.UpdateNotifier
import mayorSystem.service.VoteAccessService
import mayorSystem.showcase.ShowcaseService
import mayorSystem.ui.GuiManager
import mayorSystem.util.PaperMainDispatcher
import mayorSystem.util.loggedTask
import org.bukkit.Bukkit
import org.bukkit.scheduler.BukkitTask
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.atomic.AtomicInteger

class MayorRuntime(private val plugin: MayorPlugin) {

    enum class ReadyState { LOADING, READY, FAILED }

    val services = MayorServices()
    internal val voteReminders by lazy { VoteReminderService(plugin) }

    private val configuration by lazy { ConfigPreflight(plugin.dataFolder, plugin::getResource) }
    private val configurationCheck = Mutex()
    private var configStaging = ConfigStaging()
    private val externalPerks = ExternalPerkSectionSeeder(plugin, services)
    private val listenerRegistrar = PaperListenerRegistrar(plugin, services, externalPerks)

    @Volatile
    private var readyState: ReadyState = ReadyState.LOADING

    private var bootstrapJob: Job? = null
    private val bootstrapGen = AtomicInteger(0)
    private var termRunnerTaskId: Int = -1
    private var voteReminderTask: BukkitTask? = null
    private var papiExpansion: MayorPlaceholderExpansion? = null
    private var apiService: MayorSystemApiImpl? = null
    private val nexoText = NexoTextIntegration(plugin)
    private val electionIntegrations = ElectionIntegrations(plugin)

    fun isReady(): Boolean = readyState == ReadyState.READY && services.store.isReady()

    fun isLoading(): Boolean = readyState == ReadyState.LOADING

    fun enable() {
        configStaging = ConfigStaging()
        nexoText.enable()
        services.mainDispatcher = PaperMainDispatcher(plugin)
        services.scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        services.actionCoordinator = ActionCoordinator()
        services.addonPerkSources = AddonPerkSourceRegistry(
            config = { plugin.config },
            logger = plugin.logger,
            saveConfig = { plugin.saveConfig() },
            reloadPerks = {
                if (services.hasPerks()) {
                    services.perks.reloadFromConfig()
                }
            }
        )

        when (val prepared = configuration.prepare()) {
            is ConfigPreflight.Invalid -> {
                reportInvalidConfiguration(prepared)
                error("MayorSystem configuration failed validation.")
            }
            is ConfigPreflight.Ready -> {
                persistStartupDefaults(prepared)
                applyConfiguration(prepared)
            }
        }

        services.offlinePlayers = OfflinePlayerCache(plugin)
        services.playerIdentities = PlayerIdentityService(plugin)
        services.gui = GuiManager(plugin)
        services.prompts = ChatPrompts(plugin)
        services.updateNotifier = UpdateNotifier(plugin)

        services.termService = TermService(plugin, electionIntegrations::publish, electionIntegrations::refreshPlan)
        services.mayorUsernamePrefix = MayorUsernamePrefixService(plugin)
        services.displayRewardTags = DisplayRewardTagResolver(plugin)
        services.playerDisplayNames = PlayerDisplayNameService(plugin, identityService = services.playerIdentities)
        apiService = listenerRegistrar.registerApiService(MayorSystemApiImpl(plugin))
        services.applyFlow = ApplyFlowService(plugin)
        services.mayorNpc = MayorNpcService(plugin)
        services.showcase = ShowcaseService(plugin)
        services.leaderboardHologram = LeaderboardHologramService(plugin)

        listenerRegistrar.registerStartupListeners()
        plugin.server.pluginManager.registerEvents(electionIntegrations, plugin)
        services.mayorUsernamePrefix.onEnable()
        services.mayorNpc.onEnable()
        services.leaderboardHologram.onEnable()

        listenerRegistrar.registerCommands()
        voteReminderTask = plugin.server.scheduler.runTaskTimer(
            plugin,
            plugin.loggedTask("vote reminders") { voteReminders.sendDue() },
            20L * 30L,
            20L * 30L
        )
        listenerRegistrar.registerEconomyRefreshListener()
        papiExpansion = listenerRegistrar.registerPlaceholderExpansion()
        listenerRegistrar.registerExternalPerkRefreshListener()
        listenerRegistrar.scheduleOneTimeExternalPerkRefresh()

        bootstrapAsync()
    }

    fun disable() {
        try {
            configStaging.close()
        } catch (_: IOException) {
            plugin.logger.warning("Could not delete the staged config.yml on shutdown.")
        }
        voteReminderTask?.cancel()
        voteReminderTask = null
        nexoText.disable()
        electionIntegrations.closePlan()
        listenerRegistrar.unregisterApiService(apiService)
        apiService = null
        stopTermRunner()
        papiExpansion?.unregister()
        if (services.hasMayorNpc()) {
            services.mayorNpc.onDisable()
        }
        if (services.hasMayorUsernamePrefix()) {
            services.mayorUsernamePrefix.onDisable()
        }
        if (services.hasDisplayRewardTags()) {
            services.displayRewardTags.clear()
        }
        if (services.hasLeaderboardHologram()) {
            services.leaderboardHologram.onDisable()
        }
        val skinFlushJob = if (services.hasSkins()) {
            services.skins.closeAndFlush()
        } else {
            null
        }
        if (services.hasScope()) {
            if (skinFlushJob != null) {
                runBlocking {
                    withTimeoutOrNull(3000L) {
                        skinFlushJob.join()
                    }
                }
            }
            val job = services.scope.coroutineContext[Job]
            services.scope.cancel("Plugin disable")
            runBlocking {
                withTimeoutOrNull(3000L) {
                    job?.children?.toList()?.joinAll()
                }
            }
        }
        if (services.hasAudit()) {
            services.audit.shutdown()
        }
        stopStore()
    }

    private fun stopStore() {
        try {
            if (services.hasStore()) services.store.shutdown()
        } finally {
            if (services.hasApplyFlow()) services.applyFlow.settleBeforeShutdown()
        }
    }

    private fun beginConfigurationReload() {
        readyState = ReadyState.LOADING
        electionIntegrations.closePlan()
        invalidateBootstrap()
        stopTermRunner()
    }

    private fun applyConfiguration(prepared: ConfigPreflight.Ready) {
        installSettings(prepared.settings, prepared.config.getString("hologram.leaderboard.name"))
        plugin.installConfig(prepared.config)
        externalPerks.seedExternalPerkSectionsIfMissing()

        MayorBroadcasts.setTitleName(services.settings.titleName)
        MayorBroadcasts.setCommandRoot(plugin, services.settings.titleCommand, services.settings.titleCommandAliasEnabled)
        applyTexts(prepared)

        stopStore()
        services.store = MayorStore(plugin)
        services.electionRepository = MayorStoreElectionRepository(services.store)
        services.perks = PerkService(plugin)
        services.economy = EconomyHook(plugin)
        services.economyProvider = VaultEconomyProvider(services.economy)
        services.permissionGroups = LuckPermsPermissionGroupProvider(plugin)

        if (services.hasAudit()) {
            services.audit.shutdown()
        }
        services.audit = AuditService(plugin)
        services.health = HealthService(plugin)
        services.adminUseCases = AdminUseCases(plugin, services.electionRepository)
        services.adminActions = AdminActions(plugin, services.adminUseCases)
        services.voteAccess = VoteAccessService(plugin)

        if (services.hasDisplayRewardTags()) {
            services.displayRewardTags.clear()
        }
        if (!services.hasSkins()) {
            services.skins = SkinService(plugin)
        }

        if (services.hasMayorNpc()) {
            services.mayorNpc.onReload()
        }
        if (services.hasLeaderboardHologram()) {
            services.leaderboardHologram.onReload()
        }
        if (services.hasMayorUsernamePrefix()) {
            services.mayorUsernamePrefix.onReloadSettings()
        }
        if (services.hasOfflinePlayers()) {
            // Offline cache refresh is on-demand in admin menus.
        }
        if (services.hasTermService()) {
            bootstrapAsync()
        }
    }

    private fun installSettings(settings: Settings, nextName: String? = plugin.config.getString("hologram.leaderboard.name")) {
        val conceal = services.hasTermService() && !services.settings.hideLiveResults && settings.hideLiveResults
        services.settings = settings
        if (conceal) services.gui.closeLiveResults()
        if (services.hasLeaderboardHologram()) services.leaderboardHologram.beforeSettingsChange(conceal, nextName)
    }

    fun reloadSettingsOnly() {
        installSettings(Settings.from(plugin.config, plugin.logger))
        MayorBroadcasts.setTitleName(services.settings.titleName)
        MayorBroadcasts.setCommandRoot(plugin, services.settings.titleCommand, services.settings.titleCommandAliasEnabled)
        if (services.hasDisplayRewardTags()) {
            services.displayRewardTags.clear()
        }
        if (services.hasTermService()) {
            services.termService.invalidateScheduleCache()
        }
        if (services.settings.isDisabled(SystemGateOption.PERKS)) {
            if (services.hasPerks()) {
                services.perks.rebuildActiveEffectsForTerm(-1)
            }
        }
        if (services.settings.isDisabled(SystemGateOption.MAYOR_NPC)) {
            if (services.hasMayorNpc()) {
                services.mayorNpc.forceUpdateMayorForTerm(-1)
            }
        }
        if (services.hasMayorUsernamePrefix()) {
            services.mayorUsernamePrefix.onReloadSettings()
        }
        updateTermRunnerState()
        if (services.hasShowcase()) {
            services.showcase.sync()
        }
        electionIntegrations.refreshPlan()
    }

    private fun applyTexts(prepared: ConfigPreflight.Ready) {
        services.messages = Messages(plugin, prepared.messages, prepared.messageDefaults)
        services.guiTexts = GuiTexts(plugin, prepared.gui)
    }

    private fun persistStartupDefaults(prepared: ConfigPreflight.Ready) {
        GuiLayouts.createMissing(plugin.dataFolder.toPath(), prepared.gui.yaml, plugin.logger::warning)
        for ((name, yaml) in listOf("config.yml" to prepared.config, "messages.yml" to prepared.messages, "gui.yml" to prepared.gui.yaml)) {
            val file = File(plugin.dataFolder, name)
            if (!file.exists()) {
                plugin.saveResource(name, false)
            } else if (name in prepared.defaultsChanged) {
                yaml.save(file)
            }
        }
    }

    fun reloadDisplaySettingsFromDisk() = reloadDisplaySettingsFromDisk(authorized = { true }) {}

    suspend fun reloadEverythingVerified(): Boolean = reloadEverythingVerified(edit = null).isSuccess

    fun reloadEverything() {
        services.scope.launch { reloadEverythingVerified() }
    }

    fun reloadDisplaySettingsFromDisk(
        authorized: () -> Boolean,
        rejected: (ActionResult) -> Unit = {},
        then: () -> Unit
    ) {
        services.scope.launch(services.mainDispatcher) {
            val result = inspectConfiguration(authorized = authorized) { prepared ->
                applyTexts(prepared)
                then()
                ActionResult.Success("admin.validation.passed")
            }
            if (!result.isSuccess) rejected(result)
        }
    }

    suspend fun validateConfiguration(authorized: () -> Boolean): ActionResult =
        inspectConfiguration(authorized = authorized) { ActionResult.Success("admin.validation.passed") }

    suspend fun reloadEverythingVerified(
        edit: Pair<String, Any?>? = null,
        authorized: () -> Boolean = { true },
        beforeApply: () -> Unit = {}
    ): ActionResult = inspectConfiguration(edit, authorized) { prepared ->
        if (edit != null) {
            val revision = plugin.configRevision
            val directory = plugin.dataFolder.toPath()
            val staging = configStaging
            try {
                val staged = withContext(Dispatchers.IO) { staging.save(directory, prepared.config::save) }
                if (!authorized()) return@inspectConfiguration ActionResult.Rejected("errors.no_permission")
                if (revision != plugin.configRevision) return@inspectConfiguration ActionResult.Rejected("admin.validation.changed")
                Files.move(staged, directory.resolve("config.yml"), ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: IOException) {
                plugin.logger.warning("Could not save the validated config.yml. The edit was not applied.")
                return@inspectConfiguration ActionResult.Failure()
            } finally {
                try {
                    staging.discard()
                } catch (_: IOException) {
                    plugin.logger.warning("Could not delete the staged config.yml.")
                }
            }
        }
        beforeApply()
        beginConfigurationReload()
        val bootstrap = try {
            applyConfiguration(prepared)
            bootstrapJob
        } catch (ex: CancellationException) {
            throw ex
        } catch (_: Exception) {
            readyState = ReadyState.FAILED
            plugin.logger.severe("MayorSystem reload failed after configuration validation.")
            return@inspectConfiguration ActionResult.Failure()
        }
        bootstrap?.join()
        if (isReady()) ActionResult.Success("admin.settings.reloaded") else ActionResult.Failure()
    }

    private suspend fun inspectConfiguration(
        edit: Pair<String, Any?>? = null,
        authorized: () -> Boolean = { true },
        onReady: suspend (ConfigPreflight.Ready) -> ActionResult
    ): ActionResult = withContext(services.mainDispatcher) {
        if (!authorized()) return@withContext ActionResult.Rejected("errors.no_permission")
        if (!configurationCheck.tryLock()) return@withContext ActionResult.Rejected("errors.action_in_progress")
        try {
            val revision = plugin.configRevision
            val prepared = withContext(Dispatchers.IO) { configuration.prepare(edit) }
            if (!authorized()) return@withContext ActionResult.Rejected("errors.no_permission")
            if (revision != plugin.configRevision) return@withContext ActionResult.Rejected("admin.validation.changed")
            when (prepared) {
                is ConfigPreflight.Invalid -> reportInvalidConfiguration(prepared)
                is ConfigPreflight.Ready -> onReady(prepared)
            }
        } finally {
            configurationCheck.unlock()
        }
    }

    private fun reportInvalidConfiguration(invalid: ConfigPreflight.Invalid): ActionResult {
        for (issue in invalid.issues) {
            plugin.logger.warning("Configuration validation: ${issue.location}. ${issue.reason}")
        }
        val first = invalid.issues.first()
        return ActionResult.Rejected(
            "admin.validation.failed",
            mapOf("location" to first.location, "reason" to first.reason)
        )
    }

    private fun startTermRunner() {
        if (termRunnerTaskId != -1) return
        termRunnerTaskId = Bukkit.getScheduler()
            .runTaskTimer(plugin, plugin.loggedTask("term runner") { services.termService.tick() }, 20L, 20L * 30L)
            .taskId
    }

    private fun stopTermRunner() {
        if (termRunnerTaskId != -1) {
            runCatching { Bukkit.getScheduler().cancelTask(termRunnerTaskId) }
            termRunnerTaskId = -1
        }
    }

    private fun updateTermRunnerState() {
        if (!plugin.isEnabled) return
        if (!services.hasSettings()) return
        if (services.settings.isBlocked(SystemGateOption.SCHEDULE)) {
            stopTermRunner()
        } else {
            startTermRunner()
        }
    }

    private fun bootstrapAsync() {
        readyState = ReadyState.LOADING
        val gen = bootstrapGen.incrementAndGet()
        bootstrapJob?.cancel()
        bootstrapJob = services.scope.launch {
            val ok = services.store.loadAsync()
            if (gen != bootstrapGen.get()) return@launch
            if (!ok) {
                readyState = ReadyState.FAILED
                plugin.logger.severe("Failed to load the configured data store. Disabling MayorSystem.")
                plugin.server.scheduler.runTask(plugin, Runnable {
                    if (plugin.isEnabled) {
                        plugin.server.pluginManager.disablePlugin(plugin)
                    }
                })
                return@launch
            }
            if (!plugin.isEnabled) return@launch
            withContext(services.mainDispatcher) {
                if (gen != bootstrapGen.get()) return@withContext
                if (!plugin.isEnabled) return@withContext

                services.termService.tickNow()

                val termForEffects = if (services.settings.isBlocked(SystemGateOption.PERKS)) {
                    -1
                } else {
                    services.termService.computeNow().first
                }
                services.perks.rebuildActiveEffectsForTerm(termForEffects)

                updateTermRunnerState()
                readyState = ReadyState.READY
                electionIntegrations.refreshPlan()
                if (services.hasMayorUsernamePrefix()) {
                    services.mayorUsernamePrefix.syncAllOnline()
                }
                if (services.hasShowcase()) {
                    services.showcase.sync()
                } else if (services.hasMayorNpc()) {
                    if (services.settings.isBlocked(SystemGateOption.MAYOR_NPC)) {
                        services.mayorNpc.forceUpdateMayorForTerm(-1)
                    } else {
                        services.mayorNpc.forceUpdateMayor()
                    }
                }
                plugin.logger.info("Ready.")
                if (services.hasUpdateNotifier()) {
                    services.updateNotifier.onPluginReady()
                }
            }
        }
    }

    private fun invalidateBootstrap() {
        bootstrapGen.incrementAndGet()
        bootstrapJob?.cancel()
        bootstrapJob = null
    }
}

internal class ConfigStaging {
    private var closed = false
    private var pending: Path? = null

    fun save(directory: Path, write: (File) -> Unit): Path {
        val file = Files.createTempFile(directory, ".config-", ".tmp")
        try {
            write(file.toFile())
            synchronized(this) {
                if (closed) throw CancellationException("Plugin disabled during config save")
                pending = file
            }
            return file
        } catch (failure: Throwable) {
            Files.deleteIfExists(file)
            throw failure
        }
    }

    @Synchronized
    fun discard() {
        pending?.let(Files::deleteIfExists)
        pending = null
    }

    @Synchronized
    fun close() {
        closed = true
        discard()
    }
}
