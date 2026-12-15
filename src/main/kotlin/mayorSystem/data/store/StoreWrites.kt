package mayorSystem.data.store

import java.sql.SQLException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class StoreWriteStats(
    val pending: Int,
    val completed: Long,
    val retries: Long,
    val failures: Long,
    val lastMicros: Long,
    val maxMicros: Long
)

internal class StoreWrites(private val backend: String) {
    private val pending = AtomicInteger()
    private val completed = AtomicLong()
    private val retries = AtomicLong()
    private val failures = AtomicLong()
    private val last = AtomicLong()
    private val max = AtomicLong()

    fun snapshot() = StoreWriteStats(
        pending.get(), completed.get(), retries.get(), failures.get(), last.get(), max.get()
    )

    fun track(queued: Boolean, operation: () -> Unit): () -> Unit {
        pending.incrementAndGet()
        val start = System.nanoTime()
        return {
            try {
                execute(queued, operation)
                completed.incrementAndGet()
            } catch (failure: Throwable) {
                failures.incrementAndGet()
                throw failure
            } finally {
                val elapsed = (System.nanoTime() - start) / 1000
                last.set(elapsed)
                max.accumulateAndGet(elapsed, ::maxOf)
                pending.decrementAndGet()
            }
        }
    }

    private fun execute(queued: Boolean, operation: () -> Unit) {
        var attempt = 0
        while (true) {
            try {
                return operation()
            } catch (failure: SQLException) {
                if (!queued || attempt == 2 || !isLockConflict(failure)) throw failure
                Thread.sleep(if (attempt == 0) 25L else 100L)
                retries.incrementAndGet()
                attempt++
            }
        }
    }

    private fun isLockConflict(failure: SQLException) = when (backend) {
        "sqlite" -> (failure.errorCode and 255) in 5..6
        "mysql" -> failure.errorCode == 1205 || failure.errorCode == 1213
        else -> false
    }
}
