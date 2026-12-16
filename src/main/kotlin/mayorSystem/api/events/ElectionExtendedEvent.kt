package mayorSystem.api.events

import org.bukkit.event.HandlerList

class ElectionExtendedEvent(term: Int) : ElectionLifecycleEvent(term) {
    override fun getHandlers(): HandlerList = HANDLERS

    companion object {
        private val HANDLERS = HandlerList()

        @JvmStatic
        fun getHandlerList(): HandlerList = HANDLERS
    }
}
