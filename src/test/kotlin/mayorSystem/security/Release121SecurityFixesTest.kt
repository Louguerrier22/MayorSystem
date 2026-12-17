package mayorSystem.security

import io.mockk.every
import io.mockk.mockk
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.runBlocking
import mayorSystem.MayorPlugin
import mayorSystem.config.ConfigPreflight
import mayorSystem.config.MayorStepdownPolicy
import mayorSystem.config.Settings
import mayorSystem.elections.TermService
import mayorSystem.messaging.ui.AdminSettingsChatPromptsMenu
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.event.inventory.ClickType
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Release121SecurityFixesTest {

    @Test
    fun `settings caps custom perk title max length at 128 to match MySQL VARCHAR(128)`() {
        val cfg = YamlConfiguration().apply {
            set("ux.chat_prompts.max_length.title", 500)
        }
        assertEquals(128, Settings.from(cfg).chatPromptMaxTitleChars)
    }

    @Test
    fun `config preflight rejects title length above 128 and invalid mysql ssl_mode`() {
        val dir = createTempDirectory("mayorsystem-preflight-121-")
        try {
            val defaultConfig = Files.readString(Path.of("src/main/resources/config.yml"))
            val badConfig = defaultConfig
                .replace("title: 50", "title: 129")
                .replace("ssl_mode: \"\"", "ssl_mode: \"BOGUS\"")
            Files.writeString(dir.resolve("config.yml"), badConfig)
            Files.writeString(dir.resolve("gui.yml"), Files.readString(Path.of("src/main/resources/gui.yml")))
            Files.writeString(dir.resolve("messages.yml"), Files.readString(Path.of("src/main/resources/messages.yml")))

            val result = ConfigPreflight(dir.toFile()) { name ->
                val p = Path.of("src/main/resources/$name")
                if (Files.exists(p)) Files.newInputStream(p) else null
            }.prepare()

            assertTrue(result is ConfigPreflight.Invalid)
            assertTrue(result.issues.any { it.path == "ux.chat_prompts.max_length.title" })
            assertTrue(result.issues.any { it.path == "data.store.mysql.ssl_mode" })
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `forceMayorStepdownNow rejects stale non-OFF policy when live setting is OFF`() = runBlocking {
        val cfg = YamlConfiguration().apply {
            set("election.mayor_stepdown", "OFF")
        }
        val plugin = mockk<MayorPlugin>(relaxed = true) {
            every { settings } returns Settings.from(cfg)
        }
        val service = TermService(plugin)
        val ok = service.forceMayorStepdownNow(UUID.randomUUID(), MayorStepdownPolicy.NO_MAYOR)
        assertFalse(ok)
    }

    @Test
    fun `chat prompts admin menu clamps title increment at 128`() {
        val menu = AdminSettingsChatPromptsMenu(mockk(relaxed = true))
        assertEquals(128, menu.nextInt(128, ClickType.LEFT, 128))
        assertEquals(128, menu.nextInt(120, ClickType.SHIFT_LEFT, 128))
        assertEquals(103, menu.nextInt(128, ClickType.SHIFT_RIGHT, 128))
    }

    @Test
    fun `build gradle passes gpg passphrase via stdin fd instead of argv and marks property internal`() {
        val buildFile = Files.readString(Path.of("build.gradle.kts")).replace("\r\n", "\n")
        assertFalse(buildFile.contains("\"--passphrase\","))
        assertTrue(buildFile.contains("\"--passphrase-fd\""))
        assertTrue(buildFile.contains("@get:Internal\n    abstract val signingPassword: Property<String>"))
    }
}
