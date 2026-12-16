package mayorSystem.ui

import mayorSystem.MayorPlugin
import mayorSystem.elections.ui.AdminForceElectConfirmMenu
import mayorSystem.elections.ui.AdminForceElectFlow
import mayorSystem.elections.ui.AdminForceElectMenu
import mayorSystem.elections.ui.AdminForceElectPerksMenu
import mayorSystem.elections.ui.AdminForceElectSectionsMenu
import mayorSystem.messaging.MiniMessageSafety
import mayorSystem.security.Perms
import mayorSystem.ui.menus.ApplyConfirmMenu
import mayorSystem.ui.menus.ApplyPerksMenu
import mayorSystem.ui.menus.ApplySectionsMenu
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.InventoryType
import org.bukkit.event.inventory.PrepareAnvilEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.InventoryView
import org.bukkit.inventory.AnvilInventory
import org.bukkit.inventory.ItemStack
import org.bukkit.Material
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.MenuType
import org.bukkit.inventory.view.AnvilView
import org.bukkit.persistence.PersistentDataType
import java.lang.reflect.Modifier
import java.util.logging.Level
import java.util.UUID
import java.util.WeakHashMap

class GuiManager(private val plugin: MayorPlugin) : Listener {

    private val mm = MiniMessage.miniMessage()
    private val promptPaperKey = NamespacedKey(plugin, "anvil_prompt_paper")
    private val getRenameTextMethod = runCatching {
        AnvilView::class.java.getMethod("getRenameText")
    }.getOrNull()

    private enum class PermFingerprintScope { ADMIN, PUBLIC }

    private sealed class OpenView(
        val viewer: UUID,
        val permFingerprint: String?,
        val permFingerprintScope: PermFingerprintScope?
    ) {
        var clickQueued = false
    }

    private class OpenMenu(
        val menu: Menu,
        viewer: UUID,
        permFingerprint: String?,
        permFingerprintScope: PermFingerprintScope?
    ) : OpenView(viewer, permFingerprint, permFingerprintScope)

    private val open = WeakHashMap<Inventory, OpenMenu>()
    private val viewTokens = mutableMapOf<UUID, Any>()

    internal fun viewToken(player: Player): Any? = viewTokens[player.uniqueId]
    private val bedrock = BedrockMenus(plugin, ::canOpenMenus, { permissionFingerprint(it, PermFingerprintScope.PUBLIC) })

    private class OpenAnvilPrompt(
        viewer: UUID,
        permFingerprint: String?,
        permFingerprintScope: PermFingerprintScope?,
        var latestText: String,
        val onResult: (Player, String?) -> Unit
    ) : OpenView(viewer, permFingerprint, permFingerprintScope)

    private val openAnvil = WeakHashMap<Inventory, OpenAnvilPrompt>()

    fun track(inv: Inventory, menu: Menu, viewer: UUID) {
        val viewerPlayer = org.bukkit.Bukkit.getPlayer(viewer)
        val scope = when {
            viewerPlayer == null -> null
            AdminMenuAccess.isAdminMenu(menu) -> PermFingerprintScope.ADMIN
            isPublicMenu(menu) -> PermFingerprintScope.PUBLIC
            else -> null
        }
        val fingerprint = if (viewerPlayer != null && scope != null) {
            permissionFingerprint(viewerPlayer, scope)
        } else {
            null
        }
        open[inv] = OpenMenu(menu, viewer, fingerprint, scope)
    }

    internal fun closeLiveResults() {
        for ((inventory, session) in open.toMap()) {
            when (session.menu) {
                is mayorSystem.ui.menus.StatusMenu, is mayorSystem.ui.menus.ElectionRankingMenu,
                is mayorSystem.ui.menus.CandidateMenu, is mayorSystem.ui.menus.CandidatePerksViewMenu,
                is mayorSystem.ui.menus.StepDownConfirmMenu -> {
                    val player = org.bukkit.Bukkit.getPlayer(session.viewer) ?: continue
                    if (player.openInventory.topInventory == inventory) player.closeInventory()
                }
            }
        }
    }

    fun reopenIfViewing(viewer: UUID, menu: Menu) {
        val player = org.bukkit.Bukkit.getPlayer(viewer) ?: return
        val top = player.openInventory.topInventory
        val data = open[top] ?: return
        if (data.viewer != viewer || data.menu !== menu) return
        if (!isFingerprintValid(player, data.permFingerprint, data.permFingerprintScope)) {
            open.remove(top)
            denyNoPermission(player, close = true)
            return
        }
        open(player, menu)
    }

    fun open(player: Player, menu: Menu) {
        if (!canOpenMenus(player)) return
        if (AdminMenuAccess.isAdminMenu(menu) && !AdminMenuAccess.canOpen(player, menu)) {
            denyNoPermission(player, close = false)
            return
        }
        viewTokens[player.uniqueId] = Any()
        bedrock.clear(player.uniqueId)
        if (plugin.config.getBoolean("bedrock.forms.enabled", false) &&
            mayorSystem.platform.paper.BedrockPlayerDetector.isBedrock(player) && bedrock.open(player, menu)
        ) return
        menu.open(player)
    }

    /**
     * Opens a simple anvil prompt that returns a single line of text.
     *
     * - Clicking the output slot (right) confirms.
     * - Closing the inventory cancels.
     * - The callback runs next tick and can open its destination directly.
     */
    fun openAnvilPrompt(player: Player, title: net.kyori.adventure.text.Component, initialText: String, onResult: (Player, String?) -> Unit) {
        if (!canOpenMenus(player)) return
        viewTokens[player.uniqueId] = Any()
        val view = MenuType.ANVIL.builder()
            .title(title)
            .checkReachable(false)
            .build(player)
        val inv = view.topInventory

        trackAnvil(player, inv, initialText, onResult)
        inv.setItem(0, promptPaper(initialText))
        view.setRepairCost(0)
        player.openInventory(view)
        if (player.openInventory.topInventory != inv) openAnvil.remove(inv)
    }

    private fun promptPaper(text: String): ItemStack {
        val safe = MiniMessageSafety.escapeUntrustedMiniMessage(text)
        return ItemStack(Material.PAPER).apply {
            itemMeta = itemMeta.apply {
                displayName(mm.deserialize("<gray>${safe.ifBlank { " " }}</gray>"))
                persistentDataContainer.set(promptPaperKey, PersistentDataType.BYTE, 1)
            }
        }
    }

    internal fun trackAnvil(player: Player, inv: Inventory, initialText: String, onResult: (Player, String?) -> Unit) {
        val sourceMenu = open[player.openInventory.topInventory]
            ?.takeIf { it.viewer == player.uniqueId }
        openAnvil[inv] = OpenAnvilPrompt(
            viewer = player.uniqueId,
            permFingerprint = sourceMenu?.permFingerprint,
            permFingerprintScope = sourceMenu?.permFingerprintScope,
            latestText = initialText,
            onResult = onResult
        )
    }

    internal fun canOpenMenus(player: Player): Boolean {
        if (!plugin.isReady()) {
            plugin.messages.msg(player, "public.loading")
            return false
        }
        if (plugin.settings.isDisabled(mayorSystem.config.SystemGateOption.ACTIONS) && !Perms.isAdmin(player)) {
            plugin.messages.msg(player, "public.disabled")
            return false
        }
        if (!plugin.settings.publicEnabled && !Perms.isAdmin(player)) {
            plugin.messages.msg(player, "public.closed")
            return false
        }
        return true
    }

    @EventHandler
    fun onPrepareAnvil(e: PrepareAnvilEvent) {
        val prompt = openAnvil[e.inventory] ?: return

        prompt.latestText = readRenameText(e.view, e.inventory) ?: prompt.latestText
        e.result = promptPaper(prompt.latestText)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onClick(e: InventoryClickEvent) {
        val top = e.view.topInventory
        val session = open[top] ?: openAnvil[top] ?: return
        val cancelled = e.isCancelled
        e.isCancelled = true
        val who = e.whoClicked as? Player ?: return
        if (cancelled || who.uniqueId != session.viewer || session.clickQueued) return

        val slot = e.rawSlot
        if (slot !in 0 until top.size) return
        val click = e.click
        when (session) {
            is OpenMenu -> {
                val button = session.menu.buttonAt(slot) ?: return
                if (!isAllowedMenuClick(click)) {
                    soundNotAllowed(who)
                    return
                }
                queueClick(who, top, session) {
                    if (session.menu.buttonAt(slot) !== button) return@queueClick
                    who.updateInventory()
                    button.onClick(who, click)
                }
            }
            is OpenAnvilPrompt -> {
                if (slot != 2 || (click != ClickType.LEFT && click != ClickType.RIGHT)) return
                if (!isPromptPaper(top.getItem(slot))) return
                val text = (readRenameText(e.view, top) ?: session.latestText).trim()
                queueClick(who, top, session) {
                    if (!isPromptPaper(top.getItem(slot))) return@queueClick
                    soundConfirm(who)
                    closePrompt(who, top)
                    if (!who.isOnline || !isDefaultView(who)) return@queueClick
                    if (!isFingerprintValid(who, session.permFingerprint, session.permFingerprintScope)) return@queueClick
                    session.onResult(who, text)
                }
            }
        }
    }

    // Keep the inventory protected until Paper has finished processing the click.
    private fun queueClick(player: Player, top: Inventory, session: OpenView, action: () -> Unit) {
        val authorized = isFingerprintValid(player, session.permFingerprint, session.permFingerprintScope)
        plugin.server.scheduler.runTask(plugin, Runnable {
            try {
                if (!player.isOnline || player.uniqueId != session.viewer) return@Runnable
                if ((open[top] ?: openAnvil[top]) !== session || player.openInventory.topInventory != top) return@Runnable
                if (!authorized || !isFingerprintValid(player, session.permFingerprint, session.permFingerprintScope)) {
                    if (session is OpenAnvilPrompt) closePrompt(player, top)
                    denyNoPermission(player, close = session is OpenMenu)
                    return@Runnable
                }
                action()
            } catch (t: Throwable) {
                plugin.logger.log(Level.SEVERE, "Inventory action failed for ${session.javaClass.simpleName}", t)
                soundNotAllowed(player)
                plugin.messages.msg(player, "errors.action_failed")
            } finally {
                session.clickQueued = false
            }
        })
        session.clickQueued = true
    }

    private fun closePrompt(player: Player, top: Inventory) {
        openAnvil.remove(top)
        clearPromptInventory(top)
        player.closeInventory()
        purgePromptItems(player)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onDrag(e: InventoryDragEvent) {
        val top = e.view.topInventory
        if (open[top] == null && openAnvil[top] == null) return
        if (e.rawSlots.any { it >= 0 && it < top.size }) {
            e.isCancelled = true
        }
    }

    @EventHandler
    fun onClose(e: InventoryCloseEvent) {
        val data = open.remove(e.inventory)

        if (data != null) {
            val player = e.player as? Player
            if (player != null && isApplyMenu(data.menu)) {
                val viewer = player.uniqueId
                plugin.server.scheduler.runTask(plugin, Runnable {
                    if (!isViewingApplyMenu(viewer)) {
                        clearApplyFlowState(viewer)
                    }
                })
            }
            if (player != null && isForceElectMenu(data.menu)) {
                val viewer = player.uniqueId
                plugin.server.scheduler.runTask(plugin, Runnable {
                    if (!isViewingForceElectMenu(viewer)) {
                        clearForceElectState(viewer)
                    }
                })
            }
        }

        val prompt = openAnvil[e.inventory] ?: return
        val player = e.player as? Player ?: return
        if (player.uniqueId != prompt.viewer) return
        openAnvil.remove(e.inventory)
        clearPromptInventory(e.inventory)
        val authorized = isFingerprintValid(player, prompt.permFingerprint, prompt.permFingerprintScope)
        plugin.server.scheduler.runTask(plugin, Runnable {
            if (!player.isOnline) return@Runnable
            try {
                purgePromptItems(player)
                if (!authorized || !isFingerprintValid(player, prompt.permFingerprint, prompt.permFingerprintScope)) return@Runnable
                if (!isDefaultView(player)) return@Runnable
                soundCancel(player)
                prompt.onResult(player, null)
            } catch (t: Throwable) {
                plugin.logger.log(Level.SEVERE, "Anvil prompt cancel callback crashed", t)
            }
        })
    }

    private fun isDefaultView(player: Player): Boolean {
        val type = player.openInventory.topInventory.type
        return type == InventoryType.CRAFTING || type == InventoryType.CREATIVE
    }

    @EventHandler
    fun onQuit(e: PlayerQuitEvent) {
        val viewer = e.player.uniqueId
        viewTokens.remove(viewer)
        bedrock.clear(viewer)
        clearApplyFlowState(viewer)
        clearForceElectState(viewer)
    }

    private fun readRenameText(view: InventoryView, inventory: Inventory): String? {
        if (inventory !is AnvilInventory) return null
        return if (view is AnvilView) {
            runCatching { getRenameTextMethod?.invoke(view) as? String }.getOrNull()
        } else {
            null
        }
    }

    private fun clearPromptInventory(inventory: Inventory) {
        for (slot in 0 until inventory.size) {
            inventory.setItem(slot, null)
        }
    }

    private fun purgePromptItems(player: Player) {
        val contents = player.inventory.contents
        var changed = false
        for (i in contents.indices) {
            val item = contents[i] ?: continue
            if (!isPromptPaper(item)) continue
            contents[i] = null
            changed = true
        }
        if (changed) {
            player.inventory.contents = contents
        }

        val cursor = player.itemOnCursor
        if (isPromptPaper(cursor)) {
            player.setItemOnCursor(null)
        }
        player.updateInventory()
    }

    private fun isPromptPaper(item: ItemStack?): Boolean {
        val meta = item?.itemMeta ?: return false
        return meta.persistentDataContainer.has(promptPaperKey, PersistentDataType.BYTE)
    }

    private fun isApplyMenu(menu: Menu): Boolean =
        menu is ApplySectionsMenu || menu is ApplyPerksMenu || menu is ApplyConfirmMenu

    private fun isViewingApplyMenu(viewer: UUID): Boolean =
        open.values.any { it.viewer == viewer && isApplyMenu(it.menu) }

    private fun clearApplyFlowState(viewer: UUID) {
        if (plugin.hasApplyFlow()) {
            plugin.applyFlow.clear(viewer)
        }
    }

    private fun isForceElectMenu(menu: Menu): Boolean =
        menu is AdminForceElectMenu ||
            menu is AdminForceElectSectionsMenu ||
            menu is AdminForceElectPerksMenu ||
            menu is AdminForceElectConfirmMenu

    private fun isViewingForceElectMenu(viewer: UUID): Boolean =
        open.values.any { it.viewer == viewer && isForceElectMenu(it.menu) }

    private fun clearForceElectState(viewer: UUID) {
        AdminForceElectMenu.clearState(viewer)
        AdminForceElectFlow.clear(viewer)
    }

    private fun isPublicMenu(menu: Menu): Boolean {
        val qn = menu::class.qualifiedName ?: return false
        return qn.startsWith("mayorSystem.") && qn.contains(".ui.menus.")
    }

    private fun isFingerprintValid(player: Player, expected: String?, scope: PermFingerprintScope?): Boolean {
        if (expected == null || scope == null) return true
        return expected == permissionFingerprint(player, scope)
    }

    private fun permissionFingerprint(player: Player, scope: PermFingerprintScope): String {
        val nodes = when (scope) {
            PermFingerprintScope.ADMIN -> trackedAdminPermNodes
            PermFingerprintScope.PUBLIC -> trackedPublicPermNodes
        }
        return nodes.joinToString("|") { perm ->
            if (player.hasPermission(perm)) "1" else "0"
        }
    }

    private fun denyNoPermission(player: Player, close: Boolean) {
        plugin.messages.msg(player, "errors.no_permission")
        soundNotAllowed(player)
        if (close) {
            player.closeInventory()
        }
    }

    private fun soundConfirm(player: Player) {
        player.playSound(player.location, org.bukkit.Sound.BLOCK_NOTE_BLOCK_PLING, 0.9f, 1.2f)
    }

    private fun soundCancel(player: Player) {
        player.playSound(player.location, org.bukkit.Sound.BLOCK_NOTE_BLOCK_BASS, 0.9f, 0.8f)
    }

    private fun soundNotAllowed(player: Player) {
        player.playSound(player.location, org.bukkit.Sound.ENTITY_VILLAGER_NO, 0.9f, 1.0f)
    }

    private fun isAllowedMenuClick(click: ClickType): Boolean =
        when (click) {
            ClickType.LEFT,
            ClickType.RIGHT,
            ClickType.SHIFT_LEFT,
            ClickType.SHIFT_RIGHT -> true
            else -> false
        }

    private companion object {
        val trackedAdminPermNodes: List<String> by lazy {
            Perms::class.java.declaredFields
                .filter { field ->
                    Modifier.isStatic(field.modifiers) &&
                        field.type == String::class.java &&
                        field.name.startsWith("ADMIN_")
                }
                .mapNotNull { field -> runCatching { field.get(null) as? String }.getOrNull() }
                .distinct()
                .sorted()
        }

        val trackedPublicPermNodes: List<String> = listOf(
            Perms.USE,
            Perms.APPLY,
            Perms.VOTE,
            Perms.CANDIDATE
        )
    }
}

