package mayorSystem.messaging

import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MiniMessageSafetyTest {
    private val mini = MiniMessage.miniMessage()
    private val plain = PlainTextComponentSerializer.plainText()

    @Test
    fun `placeholder expansions cannot inject minimessage tags`() {
        val safe = MiniMessageSafety.applyPlaceholderApiSafely("<gold>Hello %prefix%%name%</gold>") { input ->
            input
                .replace("%prefix%", "<click:run_command:'/op me'><red>[Admin]</red></click> ")
                .replace("%name%", "<green>Alice</green>")
        }

        assertTrue(safe.contains("\\<click:run_command:'/op me'>"))
        assertEquals(
            "Hello <click:run_command:'/op me'><red>[Admin]</red></click> <green>Alice</green>",
            plain.serialize(mini.deserialize(safe))
        )
    }

    @Test
    fun `placeholder resolution preserves the trusted template around adjacent expansions`() {
        val inputs = mutableListOf<String>()
        val rendered = MiniMessageSafety.applyPlaceholderApiSafely("<gold>Hello %prefix%%name%</gold>") { placeholder ->
            inputs += placeholder
            if (placeholder == "%prefix%") "<red>Builder</red> " else "Alice"
        }

        assertEquals(listOf("%prefix%", "%name%"), inputs)
        assertTrue(rendered.startsWith("<gold>Hello "))
        assertTrue(rendered.endsWith("</gold>"))
        assertEquals("Hello <red>Builder</red> Alice", plain.serialize(mini.deserialize(rendered)))
    }

    @Test
    fun `complex or incomplete tags leave dynamic placeholders literal`() {
        val inputs = mutableListOf<String>()
        val templates = listOf(
            "<hover:show_text:'<gold>%name%</gold>'>%name%</hover>",
            "<gradient:%color%:gold>%name%</gradient>",
            "<blue %name%",
            "\\<gold> %name%"
        )
        for (template in templates) {
            val rendered = MiniMessageSafety.applyPlaceholderApiSafely(template) { token ->
                inputs += token
                "Alice"
            }
            assertEquals(template, rendered)
        }

        assertTrue(inputs.isEmpty())
    }

    @Test
    fun `untrusted minimessage escaping preserves literal angle brackets`() {
        val escaped = MiniMessageSafety.escapeUntrustedMiniMessage("Builder bio: <redstone> and <farmer> <")

        assertEquals("Builder bio: <redstone> and <farmer> <", plain.serialize(mini.deserialize(escaped)))
    }

    @Test
    fun `trusted formatting keeps color tags but blocks click tags`() {
        val escaped = MiniMessageSafety.sanitizeTrustedFormattingMiniMessage(
            "<dark_purple>[Mod]</dark_purple> <click:run_command:'/op me'>Alice</click>"
        )

        assertEquals(
            "[Mod] <click:run_command:'/op me'>Alice</click>",
            plain.serialize(mini.deserialize(escaped))
        )
    }

    @Test
    fun `player text cannot form placeholder api tokens`() {
        val safe = MiniMessageSafety.escapeUntrustedPlayerText("Free %server_online% <red>stuff")

        assertFalse('%' in safe, safe)
        assertEquals("Free ％server_online％ <red>stuff", plain.serialize(mini.deserialize(safe)))
    }
}
