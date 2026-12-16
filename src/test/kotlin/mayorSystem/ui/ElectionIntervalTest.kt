package mayorSystem.ui

import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

class ElectionIntervalTest {
    @Test
    fun `countdown uses at most two units and never rounds a live ballot down to zero`() {
        assertEquals("1s", electionInterval(Duration.ofMillis(50)))
        assertEquals("59s", electionInterval(Duration.ofSeconds(59)))
        assertEquals("1m 0s", electionInterval(Duration.ofMinutes(1)))
        assertEquals("2h 3m", electionInterval(Duration.ofMinutes(123)))
        assertEquals("2d 1h", electionInterval(Duration.ofHours(49)))
    }
}
