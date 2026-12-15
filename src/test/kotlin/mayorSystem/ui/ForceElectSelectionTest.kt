package mayorSystem.ui

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import mayorSystem.elections.ui.AdminForceElectFlow
import mayorSystem.elections.ui.AdminForceElectSectionsMenu
import mayorSystem.elections.ui.openForceElectSections
import mayorSystem.perks.PerkDef
import org.bukkit.entity.Player

class ForceElectSelectionTest {
    @Test
    fun `force election keeps only available choices in selected order for existing candidates`() = withGuiPlugin { plugin, _ ->
        val admin = mockk<Player>()
        val adminId = UUID.randomUUID()
        val target = UUID.randomUUID()
        val gui = plugin.gui
        every { admin.uniqueId } returns adminId
        every { plugin.perks.availablePerksForCandidate(3, target) } returns listOf("a", "b").map { key ->
            mockk<PerkDef> { every { id } returns key }
        }
        every { plugin.store.chosenPerks(3, target) } returns linkedSetOf("b", "removed", "a")

        try {
            for (mode in AdminForceElectFlow.Mode.entries) {
                for (candidate in listOf(false, true)) {
                    every { plugin.store.isCandidate(3, target) } returns candidate
                    runBlocking { openForceElectSections(plugin, admin, 3, target, "Mayor", mode) }
                    val session = requireNotNull(AdminForceElectFlow.get(adminId))
                    assertEquals(mode, session.mode)
                    assertEquals(target, session.target)
                    assertEquals(if (candidate) listOf("b", "a") else emptyList(), session.chosenPerks.toList())
                }
            }
            verify(exactly = 4) { gui.open(admin, ofType<AdminForceElectSectionsMenu>()) }
        } finally {
            AdminForceElectFlow.clear(adminId)
        }
    }
}
