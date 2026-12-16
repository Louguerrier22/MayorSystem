package mayorSystem.integration.election

import mayorSystem.MayorPlugin
import mayorSystem.api.events.ElectionFinalizedEvent
import mayorSystem.api.events.ElectionLifecycleEvent
import mayorSystem.config.SystemGateOption
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.server.PluginDisableEvent
import org.bukkit.event.server.PluginEnableEvent

internal class ElectionIntegrations(private val plugin: MayorPlugin) : Listener {
    private var plan: PlanElectionAnalytics? = null
    private val reportedFailures = mutableSetOf<String>()

    fun publish(event: ElectionLifecycleEvent) {
        plugin.server.pluginManager.callEvent(event)
        announceOnDiscord(event)
        if (event is ElectionFinalizedEvent) refreshPlan()
    }

    fun refreshPlan() {
        val config = plugin.config
        if (!config.getBoolean("integrations.plan.enabled") || !plugin.server.pluginManager.isPluginEnabled("Plan")) {
            closePlan()
            return
        }

        if (!plugin.isReady()) return
        optional("Plan") {
            val summary = plugin.termService.latestFinalizedElection()?.let { (term, outcome) ->
                val ballots = if (config.getBoolean("election.anonymous_voting")) null else {
                    val store = plugin.store
                    val firstRound = store.realVoteCounts(term).values.sumOf(Int::toLong)
                    if (store.runoff(term) == null) firstRound
                    else firstRound + store.displayedVoteCounts(term).values.sumOf(Int::toLong)
                }
                PlanElectionSummary(term, outcome, ballots)
            }
            val current = plan
            if (current == null) {
                plan = PlanElectionAnalytics(summary)
            } else {
                current.update(summary)
            }
        }
    }

    fun closePlan() {
        val current = plan ?: return
        plan = null
        optional("Plan") { current.close() }
    }

    @EventHandler
    fun onProviderEnable(event: PluginEnableEvent) {
        if (event.plugin.name == "Plan") refreshPlan()
    }

    @EventHandler
    fun onProviderDisable(event: PluginDisableEvent) {
        if (event.plugin.name == "Plan") closePlan()
    }

    private fun announceOnDiscord(event: ElectionLifecycleEvent) {
        val config = plugin.config
        if (!config.getBoolean("integrations.discordsrv.enabled")) return
        if (plugin.settings.isBlocked(SystemGateOption.BROADCASTS)) return
        if (!plugin.server.pluginManager.isPluginEnabled("DiscordSRV")) return
        val channel = config.getString("integrations.discordsrv.channel")?.trim()?.takeIf(String::isNotEmpty) ?: return
        optional("DiscordSRV") { DiscordElectionAnnouncements.send(channel, electionAnnouncement(event)) }
    }

    private inline fun optional(provider: String, action: () -> Unit) {
        try {
            action()
        } catch (error: LinkageError) {
            reportFailure(provider, error)
        } catch (error: RuntimeException) {
            reportFailure(provider, error)
        }
    }

    private fun reportFailure(provider: String, error: Throwable) {
        if (reportedFailures.add(provider)) {
            plugin.logger.warning("$provider election integration unavailable (${error.javaClass.simpleName}).")
        }
    }
}
