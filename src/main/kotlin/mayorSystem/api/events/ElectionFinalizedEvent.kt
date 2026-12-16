package mayorSystem.api.events

import org.bukkit.event.HandlerList

class ElectionFinalizedEvent(term: Int, val outcome: Outcome) : ElectionLifecycleEvent(term) {
    enum class Outcome { ELECTED, VACANT }

    override fun getHandlers(): HandlerList = HANDLERS

    companion object {
        private val HANDLERS = HandlerList()

        @JvmStatic
        fun getHandlerList(): HandlerList = HANDLERS
    }
}
