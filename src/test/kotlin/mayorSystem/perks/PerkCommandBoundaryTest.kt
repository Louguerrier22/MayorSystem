package mayorSystem.perks

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.nio.file.Path
import java.util.UUID
import java.util.logging.Logger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import mayorSystem.MayorPlugin
import mayorSystem.data.MayorStore
import mayorSystem.data.RequestStatus
import mayorSystem.data.store.RegistrationMode
import org.bukkit.Bukkit
import org.bukkit.command.ConsoleCommandSender
import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.io.TempDir

class PerkCommandBoundaryTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `only approved command lists run and dispatch errors keep arguments private`() = runBlocking {
        val plugin = mockk<MayorPlugin>(relaxed = true)
        val config = YamlConfiguration()
        every { plugin.config } returns config
        every { plugin.name } returns "MayorSystem"
        every { plugin.dataFolder } returns directory.toFile()
        val warnings = mutableListOf<String>()
        val logger = mockk<Logger>(relaxed = true)
        every { logger.warning(capture(warnings)) } returns Unit
        every { plugin.logger } returns logger
        val store = MayorStore(plugin)
        every { plugin.store } returns store
        val perks = PerkService(plugin)
        val mayor = UUID.randomUUID()
        val console = mockk<ConsoleCommandSender>()
        val sent = mutableListOf<String>()
        mockkStatic(Bukkit::class)
        try {
            every { Bukkit.getOnlinePlayers() } returns mutableSetOf()
            every { Bukkit.getPluginManager() } returns mockk(relaxed = true)
            every { Bukkit.getConsoleSender() } returns console
            every { Bukkit.dispatchCommand(console, capture(sent)) } answers {
                if (lastArg<String>().startsWith("fixture fail")) error("private failure context")
                true
            }
            assertTrue(store.loadAsync())
            store.setCandidate(1, mayor, "Alice")
            store.setWinner(1, mayor, "Alice")
            val request = store.addRequest(1, mayor, "fixture title", "fixture description")
            fun cycle() {
                perks.applyPerks(1, suppressSayBroadcast = true)
                perks.clearPerks(1)
            }
            store.setRequestStatus(1, request, RequestStatus.APPROVED)
            store.setChosenPerks(1, mayor, setOf("custom:$request"))
            cycle()
            assertTrue(sent.isEmpty())
            store.setRequestCommands(1, request, listOf("fixture start", "fixture fail private-value"), listOf("fixture end"))
            store.setRequestStatus(1, request, RequestStatus.DENIED)
            store.setChosenPerks(1, mayor, setOf("custom:$request"))
            assertTrue(store.chosenPerks(1, mayor).isEmpty())
            cycle()
            assertTrue(sent.isEmpty())
            store.setRequestStatus(1, request, RequestStatus.APPROVED)
            assertTrue(store.chosenPerks(1, mayor).isEmpty())
            store.setChosenPerks(1, mayor, setOf("Custom:$request"))
            cycle()
            assertEquals(listOf("fixture start", "fixture fail private-value", "fixture end"), sent)
            sent.clear()
            store.setRequestStatus(1, request, RequestStatus.DENIED)
            store.setRequestStatus(1, request, RequestStatus.APPROVED)
            assertTrue(store.chosenPerks(1, mayor).isEmpty())
            val other = store.addRequest(1, UUID.randomUUID(), "other", "description")
            store.setRequestCommands(1, other, listOf("fixture other"), listOf("fixture other end"))
            store.setRequestStatus(1, other, RequestStatus.APPROVED)
            kotlin.test.assertFailsWith<IllegalStateException> {
                store.registerCandidate(1, mayor, "Alice", setOf("custom:$other"), RegistrationMode.FORCE)
            }
            store.setChosenPerks(1, mayor, setOf("custom:$other", "custom:999", "preset"))
            assertEquals(setOf("preset"), store.chosenPerks(1, mayor))
            cycle()
            assertTrue(sent.isEmpty())
            store.setChosenPerks(1, mayor, setOf("custom:$request"))
            assertTrue(warnings.any { "IllegalStateException" in it })
            assertTrue(warnings.none { "private" in it })
            config.set("perks.command_execution.enable_console_commands", false)
            cycle()
            assertTrue(sent.isEmpty())
        } finally {
            unmockkStatic(Bukkit::class)
            store.shutdown()
        }
    }
}
