package mayorSystem.service

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.logging.Level
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import mayorSystem.MayorPlugin
import mayorSystem.config.SystemGateOption
import mayorSystem.security.Perms
import java.time.Instant
import mayorSystem.data.store.RegistrationMode
import mayorSystem.data.store.RegistrationUncertain
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerQuitEvent
import java.util.UUID
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory apply wizard state.
 *
 * Why in-memory?
 * - It keeps the elections store clean (we only write once the player confirms + pays).
 * - It avoids half-applied candidates if a player closes the menu or disconnects mid-wizard.
 *
 * If you ever want to make this persistent (for restarts), you can dump/load this map to disk,
 * but for now "confirm" is the only moment we write anything permanent.
 */
class ApplyFlowService(private val plugin: MayorPlugin) : Listener {

    class Session(val termIndex: Int) {
        private val lock = Any()
        private val selectedPerks = LinkedHashSet<String>() // preserve order for nicer summaries

        val chosenPerks: Set<String>
            get() = synchronized(lock) { Collections.unmodifiableSet(LinkedHashSet(selectedPerks)) }

        fun setSelected(perkId: String, selected: Boolean) {
            synchronized(lock) {
                if (selected) selectedPerks.add(perkId) else selectedPerks.remove(perkId)
            }
        }

        fun replaceSelected(perks: Collection<String>) {
            synchronized(lock) {
                selectedPerks.clear()
                selectedPerks.addAll(perks)
            }
        }
    }

    private val sessions = ConcurrentHashMap<UUID, Session>()
    private val pendingReview = ConcurrentHashMap<UUID, Int>()
    private val payments = mutableSetOf<Payment>()

    private class Payment(val player: Player, val term: Int, val amount: Double) {
        val result = CompletableFuture<Result<Unit>>()
        var message: String? = null
    }

    internal fun isPendingReview(playerId: UUID, term: Int): Boolean = pendingReview[playerId] == term

    internal suspend fun submit(player: Player, term: Int, perks: Set<String>, reapply: Boolean): String? =
        plugin.termService.withElectionWrite { submitLocked(player, term, perks, reapply) }

    private suspend fun submitLocked(player: Player, term: Int, perks: Set<String>, reapply: Boolean): String? {
        val id = player.uniqueId
        if (isPendingReview(id, term)) return "public.apply_pending_review"
        val now = Instant.now()
        val settings = plugin.settings
        if (!player.isOnline || !player.hasPermission(Perms.APPLY)) return "errors.no_permission"
        if ((!settings.publicEnabled && !Perms.isAdmin(player)) || settings.isBlocked(SystemGateOption.ACTIONS) ||
            plugin.voteAccess.currentElectionTerm(now) != term || !plugin.voteAccess.isElectionOpen(now, term)
        ) return "public.apply_closed"
        plugin.voteAccess.applicationRuleDenial(term, id)?.let { return it }
        val name = player.name
        val mode = if (reapply) RegistrationMode.REAPPLY else RegistrationMode.NEW
        val cost = settings.applyCost
        val store = plugin.store
        if (cost > 0.0) {
            if (!plugin.economy.isAvailable()) return "public.economy_missing"
            if (!plugin.economy.has(player, cost)) return "public.apply_insufficient_funds"
            if (!plugin.economy.withdraw(player, cost)) return "public.apply_payment_failed"
        }

        val payment = Payment(player, term, cost)
        payments.add(payment)
        return withContext(NonCancellable) {
            withContext(Dispatchers.IO) {
                payment.result.complete(runCatching {
                    store.registerEligibleCandidate(term, id, name, perks, mode, settings.consecutiveTermLimit)
                })
            }
            settle(payment)
        }
    }

    internal fun settleBeforeShutdown() {
        val remaining = payments.toList()
        if (remaining.isEmpty()) return
        runCatching {
            CompletableFuture.allOf(*remaining.map { it.result }.toTypedArray()).get(2, TimeUnit.SECONDS)
        }
        remaining.forEach { settle(it) }
    }

    private fun settle(payment: Payment): String? {
        if (!payments.remove(payment)) return payment.message
        val result = payment.result.getNow(null)
        if (result?.isSuccess == true) return null
        val failure = result?.exceptionOrNull()
        val player = payment.player
        val id = player.uniqueId
        val cost = payment.amount
        val message = when {
            result == null || failure is RegistrationUncertain -> "public.apply_pending_review"
            cost <= 0.0 -> "errors.action_failed"
            runCatching { plugin.economy.deposit(player, cost) }.getOrDefault(false) -> "public.apply_failed_refunded"
            else -> "public.apply_failed_refund_failed"
        }
        if (message == "public.apply_pending_review" || message == "public.apply_failed_refund_failed") {
            pendingReview[id] = payment.term
        }
        payment.message = message
        plugin.logger.log(Level.SEVERE, "Application for $id term=${payment.term} amount=$cost result=$message", failure)
        return message
    }

    /**
     * Start (or reset) an apply session for this player.
     *
     * If they were already selecting perks for another term, we wipe it, because term windows
     * are term-specific and mixing them would be confusing.
     */
    fun start(player: Player, termIndex: Int): Session {
        val s = Session(termIndex = termIndex)
        sessions[player.uniqueId] = s
        return s
    }

    /**
     * Get an existing session if it's for the same term; otherwise create a fresh one.
     */
    fun getOrStart(player: Player, termIndex: Int): Session {
        return sessions.compute(player.uniqueId) { _, existing ->
            if (existing == null || existing.termIndex != termIndex) Session(termIndex) else existing
        }!!
    }

    fun get(playerId: UUID): Session? = sessions[playerId]

    fun clear(playerId: UUID) {
        sessions.remove(playerId)
    }

    @EventHandler
    fun onQuit(e: PlayerQuitEvent) {
        sessions.remove(e.player.uniqueId)
    }

    /**
     * Convenience helpers used by menus.
     */
    fun setSelected(playerId: UUID, termIndex: Int, perkId: String, selected: Boolean) {
        sessions.computeIfPresent(playerId) { _, session ->
            if (session.termIndex == termIndex) {
                session.setSelected(perkId, selected)
            }
            session
        }
    }

    fun replaceSelected(playerId: UUID, termIndex: Int, perks: Collection<String>) {
        sessions.computeIfPresent(playerId) { _, session ->
            if (session.termIndex == termIndex) {
                session.replaceSelected(perks)
            }
            session
        }
    }
}
