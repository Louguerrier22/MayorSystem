package mayorSystem.api.events

import org.bukkit.event.Event

sealed class ElectionLifecycleEvent(val term: Int) : Event()
