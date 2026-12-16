package mayorSystem.elections

import mayorSystem.messaging.MayorBroadcasts
import mayorSystem.messaging.MiniMessageSafety
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PerkSummaryLineTest {
    private fun hasAction(component: Component): Boolean =
        component.clickEvent() != null ||
            component.hoverEvent() != null ||
            component.children().any(::hasAction)

    @Test
    fun `custom perk title cannot add click or hover actions to the broadcast`() {
        val title = "<click:run_command:/op Mallory>Free diamonds"
        val escapedName = "<gold>${MiniMessageSafety.escapeUntrustedPlayerText(title)}</gold>"

        val line = perkSummaryLine(listOf(escapedName))!!
        val rendered = MayorBroadcasts.deserialize(line)

        assertTrue(!hasAction(rendered), "perk title produced an action: $line")
        assertTrue(line.contains("Free diamonds"))
    }

    @Test
    fun `hover and insertion tags in a title stay literal text`() {
        val title = "<hover:show_text:'x'>A</hover><insert:/home>B"
        val escapedName = "<gold>${MiniMessageSafety.escapeUntrustedPlayerText(title)}</gold>"

        val rendered = MayorBroadcasts.deserialize(perkSummaryLine(listOf(escapedName))!!)

        assertTrue(!hasAction(rendered))
        assertNull(rendered.insertion())
    }

    @Test
    fun `a perk title cannot insert an expansion into the elected announcement`() {
        val line = perkSummaryLine(listOf("<gold>%player_name%</gold>"))!!
        assertEquals(line, MiniMessageSafety.applyPlaceholderApiSafely(line) { error("unexpected expansion") })
        assertTrue("％player_name％" in line)
    }

    @Test
    fun `plain names are joined and blank names are dropped`() {
        val line = perkSummaryLine(listOf("<white>Haste</white>", "<gold> </gold>", "<aqua>Luck</aqua>"))
        assertEquals("<gray>Perks:</gray> <yellow>Haste, Luck", line)
        assertNull(perkSummaryLine(listOf("<white> </white>")))
    }
}
