package mayorSystem.data.store

import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class StoreWritesTest {
    @Test
    fun `only queued statements with known lock failures can be retried`() {
        for ((backend, code) in listOf("sqlite" to 5, "sqlite" to 6, "mysql" to 1205, "mysql" to 1213)) {
            val writes = StoreWrites(backend)
            var attempts = 0
            val run = writes.track(queued = true) {
                attempts++
                throw SQLException("lock conflict", null, code)
            }
            assertEquals(1, writes.snapshot().pending)
            assertFailsWith<SQLException> { run() }
            val stats = writes.snapshot()
            assertEquals(3, attempts)
            assertEquals(0, stats.pending)
            assertEquals(2L, stats.retries)
            assertEquals(1L, stats.failures)
            assertEquals(0L, stats.completed)
        }
    }

    @Test
    fun `constraint errors and unknown outcomes never replay and strict writes never sleep`() {
        val writes = StoreWrites("sqlite")
        val failures = listOf(
            SQLException("constraint", null, 19),
            SQLException("connection lost", "08006"),
            RegistrationUncertain(SQLException("unknown", null, 5))
        )
        for (failure in failures) {
            assertFailsWith<Exception> { writes.track(queued = true) { throw failure }() }
        }
        assertFailsWith<SQLException> { writes.track(queued = false) { throw SQLException("busy", null, 5) }() }
        assertEquals(0L, writes.snapshot().retries)
        assertEquals(4L, writes.snapshot().failures)
        assertEquals(0, writes.snapshot().pending)
    }
}
