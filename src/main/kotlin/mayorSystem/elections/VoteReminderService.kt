package mayorSystem.elections

import mayorSystem.MayorPlugin
import mayorSystem.config.SystemGateOption
import mayorSystem.security.Perms
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.persistence.PersistentDataType
import java.time.Duration
import java.time.Instant

internal class VoteReminderService(
    private val plugin: MayorPlugin,
    private val preferenceKey: NamespacedKey = NamespacedKey(plugin, "vote_reminders")
) {
    private val receiptKey = NamespacedKey(preferenceKey.namespace, "vote_reminder_receipt")

    fun isEnabled(player: Player): Boolean =
        player.persistentDataContainer.get(preferenceKey, PersistentDataType.INTEGER) == 1

    fun setEnabled(player: Player, enabled: Boolean) {
        val data = player.persistentDataContainer
        if (enabled) data.set(preferenceKey, PersistentDataType.INTEGER, 1) else data.remove(preferenceKey)
    }

    fun toggle(player: Player, expected: Boolean) {
        if (!player.hasPermission(if (expected) Perms.USE else Perms.VOTE) || isEnabled(player) != expected) return
        setEnabled(player, !expected)
        plugin.messages.msg(player, if (expected) "election_reminder.disabled" else "election_reminder.enabled")
    }

    fun sendDue(now: Instant = Instant.now()) {
        if (!plugin.isReady()) return
        val settings = plugin.settings
        if (settings.isBlocked(SystemGateOption.ACTIONS) || settings.isBlocked(SystemGateOption.SCHEDULE)) return

        val term = plugin.voteAccess.currentElectionTerm(now)
        val timeline = plugin.termService
        if (term < 0 || !timeline.isElectionOpen(now, term, persistPause = false)) return
        if (timeline.isElectionOpen(now.plus(REMINDER_LEAD), term, persistPause = false)) return
        val store = plugin.store
        val runoff = store.runoff(term) != null
        if (runoff || settings.consecutiveTermLimit > 0) {
            if (plugin.voteAccess.roundCandidates(term).none { it.status == mayorSystem.data.CandidateStatus.ACTIVE }) return
        } else if (!store.hasActiveCandidate(term, null)) return

        val generation = plugin.config.getString("admin.election_generation", "initial")
        val receipt = "$generation:$term:$runoff"
        for (player in plugin.server.onlinePlayers) {
            if (!player.isOnline || !player.hasPermission(Perms.VOTE)) continue
            if (!settings.publicEnabled && !Perms.isAdmin(player)) continue
            if (!isEnabled(player)) continue
            val data = player.persistentDataContainer
            if (data.get(receiptKey, PersistentDataType.STRING) == receipt) continue
            if (plugin.voteAccess.currentChoice(term, player.uniqueId) != null) continue

            data.set(receiptKey, PersistentDataType.STRING, receipt)
            plugin.messages.msg(player, "election_reminder.due", mapOf("term" to (term + 1).toString()))
        }
    }

    private companion object {
        val REMINDER_LEAD: Duration = Duration.ofHours(24)
    }
}
