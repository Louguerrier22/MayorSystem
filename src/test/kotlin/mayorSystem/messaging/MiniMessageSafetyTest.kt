package mayorSystem.messaging

import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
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
    fun `dynamic placeholders stay literal in tag arguments`() {
        val inputs = mutableListOf<String>()
        val template = "<hover:show_text:'<gold>%name%</gold>'>%name%</hover>"
        val rendered = MiniMessageSafety.applyPlaceholderApiSafely(template) { token ->
            inputs += token
            "Alice"
        }

        assertEquals(listOf("%name%"), inputs)
        assertEquals("<hover:show_text:'<gold>%name%</gold>'>Alice</hover>", rendered)
        assertEquals("Alice", plain.serialize(mini.deserialize(rendered)))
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
}
