package mayorSystem.integration.election

import github.scarsz.discordsrv.DiscordSRV
import github.scarsz.discordsrv.util.DiscordUtil
import mayorSystem.api.events.ElectionExtendedEvent
import mayorSystem.api.events.ElectionFinalizedEvent
import mayorSystem.api.events.ElectionLifecycleEvent
import mayorSystem.api.events.ElectionOpenedEvent

internal object DiscordElectionAnnouncements {
    fun send(channelName: String, message: String) {
        if (!DiscordSRV.isReady) return
        val channel = DiscordSRV.getPlugin().getDestinationTextChannelForGameChannelName(channelName) ?: return
        DiscordUtil.sendMessage(channel, message)
    }
}

internal fun electionAnnouncement(event: ElectionLifecycleEvent): String {
    val term = event.term.toLong() + 1
    return when (event) {
        is ElectionOpenedEvent -> "Voting opened for term $term."
        is ElectionExtendedEvent -> "The election for term $term was extended."
        is ElectionFinalizedEvent -> when (event.outcome) {
            ElectionFinalizedEvent.Outcome.ELECTED -> "Voting closed for term $term. A mayor was elected."
            ElectionFinalizedEvent.Outcome.VACANT -> "Voting closed for term $term. The office is vacant."
        }
    }
}
