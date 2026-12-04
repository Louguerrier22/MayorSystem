package mayorSystem.service

import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import mayorSystem.MayorPlugin
import org.bukkit.configuration.file.YamlConfiguration
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

class SkinServiceTest {
    @Test
    fun `flush replaces the cache without reusing a temporary pathname`() = runBlocking {
        val dataFolder = createTempDirectory("mayorsystem-skin-test-").toFile()
        try {
            val plugin = mockk<MayorPlugin>()
            every { plugin.config } returns YamlConfiguration()
            every { plugin.dataFolder } returns dataFolder
            every { plugin.scope } returns this@runBlocking
            val service = SkinService(plugin)
            val cache = dataFolder.resolve("skins-cache.json")
            val existingTemporaryFile = dataFolder.resolve("skins-cache.json.tmp")
            cache.writeText("stale cache")
            existingTemporaryFile.writeText("leave this alone")

            service.closeAndFlush().join()
            service.request(UUID.randomUUID(), null, null, null)

            assertEquals("{}", cache.readText())
            assertEquals("leave this alone", existingTemporaryFile.readText())
            assertEquals(setOf(cache.name, existingTemporaryFile.name), dataFolder.list()!!.toSet())
        } finally {
            dataFolder.deleteRecursively()
        }
    }
}
