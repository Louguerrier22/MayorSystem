package mayorSystem.integration.election

import com.djrapitops.plan.extension.CallEvents
import com.djrapitops.plan.extension.Caller
import com.djrapitops.plan.extension.DataExtension
import com.djrapitops.plan.extension.ExtensionService
import com.djrapitops.plan.extension.annotation.PluginInfo
import com.djrapitops.plan.extension.annotation.StringProvider
import mayorSystem.api.events.ElectionFinalizedEvent

internal data class PlanElectionSummary(
    val term: Int,
    val outcome: ElectionFinalizedEvent.Outcome,
    val ballots: Long?
)

@PluginInfo(name = "MayorSystem")
internal class PlanElectionAnalytics(initial: PlanElectionSummary?) : DataExtension {
    @Volatile
    private var summary = initial
    private var published = initial

    private val service = ExtensionService.getInstance()
    private val caller: Caller? = service.register(this).orElse(null)

    override fun callExtensionMethodsOn(): Array<CallEvents> = arrayOf(CallEvents.SERVER_EXTENSION_REGISTER)

    @StringProvider(text = "Latest finalized election")
    fun latestElection(): String {
        val result = summary ?: return "Unavailable"
        val outcome = when (result.outcome) {
            ElectionFinalizedEvent.Outcome.ELECTED -> "Mayor elected"
            ElectionFinalizedEvent.Outcome.VACANT -> "Vacant"
        }
        return "Term ${result.term.toLong() + 1} ($outcome)"
    }

    @StringProvider(text = "Latest finalized election ballots")
    fun latestElectionBallots(): String {
        val result = summary ?: return "Unavailable"
        return result.ballots?.toString() ?: "Hidden"
    }

    fun update(next: PlanElectionSummary?) {
        summary = next
        if (published == next) return
        caller?.updateServerData()
        published = next
    }

    fun close() {
        summary = null
        if (caller != null) service.unregister(this)
    }
}
