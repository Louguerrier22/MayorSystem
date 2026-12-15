package mayorSystem.perks.ui

import kotlin.test.Test
import kotlin.test.assertContains
import mayorSystem.ui.withGuiPlugin
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer

class AdminPerkSectionMenuTest {

    @Test
    fun `section title preserves literal angle brackets`() = withGuiPlugin { plugin, _ ->
        val menu = AdminPerkSectionMenu(plugin, "<unsafe>")

        val plain = PlainTextComponentSerializer.plainText().serialize(menu.title)

        assertContains(plain, "<unsafe>")
    }
}
