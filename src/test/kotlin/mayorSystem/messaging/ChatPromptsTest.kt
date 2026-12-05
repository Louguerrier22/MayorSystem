package mayorSystem.messaging

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import io.papermc.paper.event.player.AsyncChatEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import mayorSystem.MayorPlugin
import mayorSystem.config.Settings
import mayorSystem.data.CandidateEntry
import mayorSystem.data.CandidateStatus
import mayorSystem.data.MayorStore
import mayorSystem.security.Perms
import mayorSystem.util.PaperMainDispatcher
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test

class ChatPromptsTest {
    private val term = 3
    private val playerId = UUID.randomUUID()
    private val scope = CoroutineScope(SupervisorJob())
    private val store = mockk<MayorStore>(relaxed = true)
    private var candidatePermission = true
    private lateinit var player: Player
    private lateinit var prompts: ChatPrompts

    @BeforeTest
    fun setUp() {
        mockkStatic(Bukkit::class)
        every { Bukkit.isPrimaryThread() } returns true

        val config = YamlConfiguration().apply {
            set("custom_requests.request_condition", "NONE")
            set("custom_requests.limit_per_term", 0)
        }
        val settings = Settings.from(config)
        every { store.candidateEntry(term, playerId) } returns
            CandidateEntry(playerId, "Alice", CandidateStatus.ACTIVE)
        every { store.addRequest(any(), any(), any(), any()) } returns 1

        val plugin = mockk<MayorPlugin>(relaxed = true)
        every { plugin.settings } returns settings
        every { plugin.store } returns store
        every { plugin.scope } returns scope
        every { plugin.mainDispatcher } returns PaperMainDispatcher(plugin)
        every { plugin.termService.isElectionOpen(any(), term) } returns true

        player = mockk(relaxed = true)
        every { player.uniqueId } returns playerId
        every { player.isOnline } returns true
        every { player.hasPermission(any<String>()) } returns false
        every { player.hasPermission(Perms.CANDIDATE) } answers { candidatePermission }

        prompts = ChatPrompts(plugin)
    }

    @AfterTest
    fun tearDown() {
        unmockkStatic(Bukkit::class)
    }

    @Test
    fun `bio prompt saves while the candidate permission is held`() {
        prompts.beginBioEditFlow(player, term)
        settle()

        chat("Vote for parks")

        verify(exactly = 1) { store.setCandidateBio(term, playerId, "Vote for parks") }
    }

    @Test
    fun `bio prompt is dropped when the candidate permission is revoked mid-prompt`() {
        prompts.beginBioEditFlow(player, term)
        settle()

        candidatePermission = false
        chat("Vote for parks")
        candidatePermission = true
        chat("Second try")

        verify(exactly = 0) { store.setCandidateBio(any(), any(), any()) }
    }

    @Test
    fun `custom perk request is dropped when the candidate permission is revoked before the description`() {
        prompts.beginCustomPerkRequestFlow(player, term)
        settle()
        chat("Free diamonds")

        candidatePermission = false
        chat("Everyone gets diamonds")

        verify(exactly = 0) { store.addRequest(any(), any(), any(), any()) }
        verify(exactly = 0) { store.addRequestIfUnderLimit(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `custom perk request is submitted while the candidate permission is held`() {
        prompts.beginCustomPerkRequestFlow(player, term)
        settle()
        chat("Free diamonds")
        chat("Everyone gets diamonds")

        verify(exactly = 1) { store.addRequest(term, playerId, "Free diamonds", "Everyone gets diamonds") }
    }

    private fun chat(text: String) {
        val event = mockk<AsyncChatEvent>(relaxed = true)
        every { event.player } returns player
        every { event.message() } returns Component.text(text)
        prompts.onChat(event)
        settle()
    }

    private fun settle() = runBlocking {
        scope.coroutineContext.job.children.toList().joinAll()
    }
}
