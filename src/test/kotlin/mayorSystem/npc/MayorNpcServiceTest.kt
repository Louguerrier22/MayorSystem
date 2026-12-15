package mayorSystem.npc

import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import java.util.UUID
import mayorSystem.MayorPlugin
import mayorSystem.data.MayorStore
import mayorSystem.elections.TermService
import mayorSystem.config.Messages
import mayorSystem.npc.provider.MayorNpcProvider
import mayorSystem.security.Perms
import mayorSystem.service.PlayerDisplayNameService.ResolvedPlayerName
import mayorSystem.service.SkinService
import net.luckperms.api.LuckPermsProvider
import org.bukkit.OfflinePlayer
import mayorSystem.ui.GuiManager
import mayorSystem.ui.menus.MainMenu
import org.bukkit.entity.Player
import kotlin.test.Test

class MayorNpcServiceTest {
    @Test
    fun `openMayorCard opens main menu fallback when no mayor is elected`() {
        val player = mockk<Player>(relaxed = true)
        val plugin = mockk<MayorPlugin>(relaxed = true)
        val termService = mockk<TermService>()
        val store = mockk<MayorStore>()
        val gui = mockk<GuiManager>(relaxed = true)
        val messages = mockk<Messages>(relaxed = true, relaxUnitFun = true)

        every { player.uniqueId } returns UUID.fromString("00000000-0000-0000-0000-000000000123")
        every { player.hasPermission(Perms.USE) } returns true
        every { plugin.termService } returns termService
        every { plugin.store } returns store
        every { plugin.gui } returns gui
        every { plugin.messages } returns messages
        every { termService.computeCached(any()) } returns (0 to 1)
        every { store.winner(0) } returns null
        every { gui.open(player, any()) } just runs

        MayorNpcService(plugin).openMayorCard(player)

        verify(exactly = 1) { gui.open(player, ofType(MainMenu::class)) }
        verify(exactly = 0) { messages.msg(player, "npc.no_mayor_elected", any<Map<String, String>>(), any()) }
    }

    @Test
    fun `explicit and scheduled updates share identity changes but only explicit empty updates repeat`() {
        val plugin = mockk<MayorPlugin>(relaxed = true)
        val provider = mockk<MayorNpcProvider>(relaxUnitFun = true)
        val mayor = UUID.randomUUID()
        val offline = mockk<OfflinePlayer>()
        val skin = mockk<SkinService.SkinRecord>(relaxed = true)
        every { plugin.isReady() } returns true
        every { plugin.config.getBoolean("npc.mayor.enabled", false) } returns true
        every { plugin.config.getString("npc.mayor.world") } returns null
        every { plugin.termService.computeCached(any()) } returns (2 to 3)
        every { plugin.store.winner(2) } returns mayor
        every { plugin.store.winnerName(2) } returns "Alice"
        every { plugin.playerIdentities.offlinePlayerForProfile(mayor) } returns offline
        every { offline.uniqueId } returns mayor
        every { plugin.skins.get(mayor) } returns skin
        every { plugin.skins.isFresh(skin) } returns true
        every { plugin.playerDisplayNames.resolve(offline, "Alice") } returns ResolvedPlayerName("Alice", "Alice", false)
        val service = MayorNpcService(plugin)
        MayorNpcService::class.java.getDeclaredField("provider").apply { isAccessible = true }.set(service, provider)
        val tick = MayorNpcService::class.java.getDeclaredMethod("tick").apply { isAccessible = true }

        mockkStatic(LuckPermsProvider::class)
        try {
            every { LuckPermsProvider.get() } returns mockk(relaxed = true)
            service.forceUpdateMayorForTerm(2)
            tick.invoke(service)
            verify(exactly = 1) { provider.updateMayor(match { it.uuid == mayor && it.displayNamePlain == "Alice" }) }
            every { plugin.playerDisplayNames.resolve(offline, "Alice") } returns ResolvedPlayerName("Mayor Alice", "Mayor Alice", true)
            tick.invoke(service)
            verify(exactly = 1) { provider.updateMayor(match { it.usesLuckPermsPrefix }) }
            every { plugin.store.winner(2) } returns null
            tick.invoke(service)
            tick.invoke(service)
            verify(exactly = 1) { provider.updateMayor(null) }
            service.forceUpdateMayorForTerm(-1)
            service.forceUpdateMayorForTerm(2)
            verify(exactly = 3) { provider.updateMayor(null) }
        } finally {
            unmockkStatic(LuckPermsProvider::class)
        }
    }
}
