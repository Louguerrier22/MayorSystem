package mayorSystem.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.sql.SQLException
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import mayorSystem.MayorPlugin
import mayorSystem.data.store.RegistrationMode
import mayorSystem.data.store.RegistrationUncertain
import org.bukkit.entity.Player

class ApplyPaymentTest {
    private val id = UUID.randomUUID()
    private val player = mockk<Player> {
        every { uniqueId } returns id
        every { name } returns "Alice"
    }
    private val plugin = mockk<MayorPlugin>(relaxed = true)
    private val store = plugin.store
    private val economy = plugin.economy
    private val flow = ApplyFlowService(plugin)
    private val perks = setOf("jump")

    init {
        every { plugin.settings.applyCost } returns 50.0
        every { economy.isAvailable() } returns true
        every { economy.has(player, 50.0) } returns true
        every { economy.withdraw(player, 50.0) } returns true
    }

    @Test
    fun `a rejected payment never registers or refunds`() = runBlocking {
        every { economy.withdraw(player, 50.0) } returns false
        assertEquals("public.apply_payment_failed", flow.submit(player, 1, perks, false))
        verify(exactly = 0) { store.registerCandidate(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { economy.deposit(any(), any()) }
    }

    @Test
    fun `a rolled back payment refunds once and a later reapplication succeeds`() = runBlocking {
        every { store.registerCandidate(1, id, "Alice", perks, RegistrationMode.NEW) } throws SQLException()
        every { economy.deposit(player, 50.0) } returns true
        assertEquals("public.apply_failed_refunded", flow.submit(player, 1, perks, false))
        assertNull(flow.submit(player, 1, perks, true))
        verify(exactly = 1) { store.registerCandidate(1, id, "Alice", perks, RegistrationMode.REAPPLY) }
        verify(exactly = 1) { economy.deposit(player, 50.0) }
    }

    @Test
    fun `failed refund blocks duplicate charges after reconnect`() = runBlocking {
        every { store.registerCandidate(any(), any(), any(), any(), any()) } throws SQLException()
        every { economy.deposit(player, 50.0) } returns false
        assertEquals("public.apply_failed_refund_failed", flow.submit(player, 1, perks, false))
        flow.clear(id)
        assertEquals("public.apply_pending_review", flow.submit(player, 1, perks, false))
        verify(exactly = 1) { economy.withdraw(player, 50.0) }
        verify(exactly = 1) { economy.deposit(player, 50.0) }
    }

    @Test
    fun `an unknown commit never triggers an automatic refund or a second charge`() = runBlocking {
        every { store.registerCandidate(any(), any(), any(), any(), any()) } throws RegistrationUncertain(SQLException())
        repeat(2) { assertEquals("public.apply_pending_review", flow.submit(player, 1, perks, false)) }
        verify(exactly = 1) { economy.withdraw(player, 50.0) }
        verify(exactly = 0) { economy.deposit(any(), any()) }
    }

    @Test
    fun `shutdown settles a rollback while main thread resumption is still queued`() = runBlocking {
        every { store.registerCandidate(any(), any(), any(), any(), any()) } throws SQLException()
        every { economy.deposit(player, 50.0) } returns true
        val attempt = async(start = CoroutineStart.UNDISPATCHED) { flow.submit(player, 1, perks, false) }
        flow.settleBeforeShutdown()
        verify(exactly = 1) { economy.deposit(player, 50.0) }
        assertEquals("public.apply_failed_refunded", attempt.await())
        verify(exactly = 1) { economy.deposit(player, 50.0) }
    }

    @Test
    fun `free applications never call the economy on failure`() = runBlocking {
        every { plugin.settings.applyCost } returns 0.0
        every { store.registerCandidate(any(), any(), any(), any(), any()) } throws SQLException()
        assertEquals("errors.action_failed", flow.submit(player, 1, perks, false))
        verify(exactly = 0) { economy.withdraw(any(), any()) }
        verify(exactly = 0) { economy.deposit(any(), any()) }
    }
}
