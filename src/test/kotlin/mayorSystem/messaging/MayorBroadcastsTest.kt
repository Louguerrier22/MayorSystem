package mayorSystem.messaging

import io.mockk.mockk
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.bukkit.plugin.Plugin

class MayorBroadcastsTest {
    private val plugin = mockk<Plugin>(relaxed = true)

    @AfterTest
    fun resetState() {
        MayorBroadcasts.setCommandRoot(plugin, "mayor", aliasEnabled = false)
    }

    @Test
    fun `unstyled announcements display escape sequences exactly once`() {
        val plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
        for (text in listOf("Alex <Builder", "Alex \\ Builder", "<gold>Alex</gold>")) {
            val escaped = MiniMessageSafety.escapeUntrustedMiniMessage(text)
            assertEquals(text, plain.serialize(MayorBroadcasts.deserialize(escaped)))
        }
    }

    @Test
    fun `blocked alias falls back to mayor footer`() {
        MayorBroadcasts.setCommandRoot(plugin, "stop", aliasEnabled = true)

        assertEquals("Use /mayor for more info!", footerText())
    }

    @Test
    fun `disabled alias falls back to mayor footer`() {
        MayorBroadcasts.setCommandRoot(plugin, "citizen", aliasEnabled = false)

        assertEquals("Use /mayor for more info!", footerText())
    }

    @Test
    fun `enabled alias footer does not advertise mayor fallback`() {
        assertEquals("Use /emperor for more info!", mayorBroadcastFooter("emperor"))
    }

    private fun footerText(): String {
        val method = MayorBroadcasts::class.java.getDeclaredMethod("footerText")
        method.isAccessible = true
        return method.invoke(MayorBroadcasts) as String
    }
}
