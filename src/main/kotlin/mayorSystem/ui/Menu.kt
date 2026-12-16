package mayorSystem.ui

import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import mayorSystem.MayorPlugin
import mayorSystem.config.SystemGateOption
import mayorSystem.messaging.DisplayTextParser
import mayorSystem.messaging.MiniMessageSafety
import mayorSystem.perks.PerkDef
import mayorSystem.platform.paper.BedrockPlayerDetector
import mayorSystem.service.ActionResult
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.OfflinePlayer
import org.bukkit.Sound
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.ItemFlag
import org.bukkit.inventory.meta.SkullMeta
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.Locale
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import kotlin.reflect.KMutableProperty0

typealias ClickAction = (Player, ClickType) -> Unit

data class Button(val item: ItemStack, val onClick: ClickAction)

enum class UiClickSound {
    NONE,
    NAV,
    CONFIRM,
    DENY,
    NOT_ALLOWED
}

abstract class Menu @JvmOverloads constructor(protected val plugin: MayorPlugin, private val menuId: String = "") {
    protected val mm = DisplayTextParser.miniMessage()

    abstract val title: Component
    abstract val rows: Int

    private var buttons = mutableMapOf<Int, Button>()
    private var visibleButtons: Map<Int, Button> = emptyMap()
    private var clock: ElectionClock? = null
    private var currentViewer: UUID? = null
    internal val renderedAsInventory: Boolean get() = currentViewer != null
    private var locale: Locale = Locale.ROOT

    private val clickSoundOverride = ThreadLocal<UiClickSound?>()

    protected open fun titleFor(player: Player): Component = title

    protected class InventoryRender(val title: Component, val draw: (Inventory) -> Unit)

    protected open fun prepareRender(player: Player): InventoryRender =
        InventoryRender(titleFor(player)) { draw(player, it) }

    fun open(player: Player) {
        // A cancelled redraw must leave click bindings for the still-visible inventory intact.
        buttons = mutableMapOf()
        currentViewer = player.uniqueId
        locale = player.locale()
        clock = null
        val render = prepareRender(player)
        val renderedTitle = DisplayTextParser.inventoryTitle(
            render.title,
            bedrock = BedrockPlayerDetector.isBedrock(player)
        )
        val inv = Bukkit.createInventory(null, rows * 9, renderedTitle)
        render.draw(inv)
        applyLayout(inv)
        player.openInventory(inv) ?: return
        visibleButtons = buttons
        plugin.gui.track(inv, this, player.uniqueId)
        if (player.isOnline) clock?.let { watchClock(player, inv, it) }
    }

    protected fun launchAndReopen(
        player: Player,
        destination: () -> Menu = { this },
        action: suspend () -> Unit
    ): Job {
        val origin = player.openInventory.topInventory
        return plugin.scope.launch(plugin.mainDispatcher) {
            action()
            if (player.isOnline && player.openInventory.topInventory == origin) {
                plugin.gui.open(player, destination())
            }
        }
    }

    private fun applyLayout(inv: Inventory) {
        val slots = plugin.guiTexts.layout(menuId, inv.size)
        if (slots.isEmpty()) return
        // Capture both before moving anything so cycles also preserve empty and permission-hidden slots.
        val items = slots.keys.associateWith { inv.getItem(it) }
        val actions = buttons.toMap()
        for ((from, to) in slots) {
            inv.setItem(to, items[from])
            val action = actions[from]
            if (action == null) buttons.remove(to) else buttons[to] = action
        }
    }

    private fun set(slot: Int, item: ItemStack, sound: UiClickSound, onClick: ClickAction? = null) {
        if (onClick == null) {
            buttons.remove(slot)
            return
        }

        val wrapped: ClickAction = { p, click ->
            // Decide click sound *after* running handler so "denied" actions can override.
            clickSoundOverride.remove()
            onClick(p, click)
            val decided = clickSoundOverride.get() ?: sound
            clickSoundOverride.remove()

            when (decided) {
                UiClickSound.NAV -> soundNav(p)
                UiClickSound.CONFIRM -> soundConfirm(p)
                UiClickSound.DENY -> soundDeny(p)
                UiClickSound.NOT_ALLOWED -> soundNotAllowed(p)
                UiClickSound.NONE -> {}
            }
        }
        buttons[slot] = Button(item, wrapped)
    }

    /** Default: navigation click sound. */
    protected fun set(slot: Int, item: ItemStack, onClick: ClickAction? = null) {
        set(slot, item, UiClickSound.NAV, onClick)
    }

    /** Confirmation: plays a stronger sound than normal navigation. */
    protected fun setConfirm(slot: Int, item: ItemStack, onClick: ClickAction) {
        set(slot, item, UiClickSound.CONFIRM, onClick)
    }

    /** Convenience: confirm handler that doesn't care about click type. */
    protected fun setConfirm(slot: Int, item: ItemStack, onClick: (Player) -> Unit) {
        setConfirm(slot, item) { p, _ -> onClick(p) }
    }

    /** Deny / cancel action: plays the deny sound (useful for confirmation menus). */
    protected fun setDeny(slot: Int, item: ItemStack, onClick: ClickAction) {
        set(slot, item, UiClickSound.DENY, onClick)
    }

    /** Convenience: deny handler that doesn't care about click type. */
    protected fun setDeny(slot: Int, item: ItemStack, onClick: (Player) -> Unit) {
        setDeny(slot, item) { p, _ -> onClick(p) }
    }

    // Convenience: old style click handlers still work
    protected fun set(slot: Int, item: ItemStack, onClick: (Player) -> Unit) {
        set(slot, item) { p, _ -> onClick(p) }
    }

    protected fun Inventory.button(slot: Int, item: ItemStack, action: ClickAction) {
        setItem(slot, item)
        set(slot, item, action)
    }

    protected fun Inventory.button(slot: Int, item: ItemStack, action: (Player) -> Unit) =
        button(slot, item) { player, _ -> action(player) }

    protected fun Inventory.confirmButton(slot: Int, item: ItemStack, action: ClickAction) {
        setItem(slot, item)
        setConfirm(slot, item, action)
    }

    protected fun Inventory.denyButton(slot: Int, item: ItemStack, action: ClickAction) {
        setItem(slot, item)
        setDeny(slot, item, action)
    }

    protected fun Inventory.link(slot: Int, item: ItemStack, destination: () -> Menu) =
        button(slot, item) { player -> plugin.gui.open(player, destination()) }

    protected fun Inventory.link(slot: Int, material: Material, name: String, lore: String? = null, destination: () -> Menu) =
        link(slot, icon(material, name, listOfNotNull(lore)), destination)

    protected fun Inventory.back(slot: Int, destination: () -> Menu) =
        link(slot, Material.ARROW, g("menus.common.back.name"), destination = destination)

    protected fun Inventory.info(slot: Int, material: Material, name: String, lore: String) =
        setItem(slot, icon(material, name, listOf(lore)))

    protected fun Inventory.pageButtons(
        page: KMutableProperty0<Int>,
        totalPages: Int,
        previousSlot: Int,
        previousName: String,
        nextSlot: Int,
        nextName: String
    ) {
        button(previousSlot, icon(Material.ARROW, g(previousName))) { player ->
            val current = page.get()
            if (current <= 0) denyClick() else {
                page.set(current - 1)
                plugin.gui.open(player, this@Menu)
            }
        }
        button(nextSlot, icon(Material.ARROW, g(nextName))) { player ->
            val current = page.get()
            if (current >= totalPages - 1) denyClick() else {
                page.set(current + 1)
                plugin.gui.open(player, this@Menu)
            }
        }
    }

    fun buttonAt(slot: Int): Button? = visibleButtons[slot]

    // ---------------------------------------------------------------------
    // UI sounds
    // ---------------------------------------------------------------------

    protected fun soundNav(player: Player) {
        player.playSound(player.location, Sound.UI_BUTTON_CLICK, 0.8f, 1.0f)
    }

    protected fun soundConfirm(player: Player) {
        player.playSound(player.location, Sound.BLOCK_NOTE_BLOCK_PLING, 0.9f, 1.2f)
    }

    protected fun soundDeny(player: Player) {
        player.playSound(player.location, Sound.BLOCK_NOTE_BLOCK_BASS, 0.9f, 0.8f)
    }

    protected fun soundNotAllowed(player: Player) {
        player.playSound(player.location, Sound.ENTITY_VILLAGER_NO, 0.9f, 1.0f)
    }

    /**
     * Mark the current click as denied (plays deny sound instead of default) and optionally message the player.
     */
    protected fun deny(player: Player, message: String? = null) {
        clickSoundOverride.set(UiClickSound.NOT_ALLOWED)
        if (message != null) player.sendMessage(message)
        player.closeInventory()
    }

    /**
     * Deny with MiniMessage formatted text.
     */
    protected fun denyMm(player: Player, messageMm: String) {
        clickSoundOverride.set(UiClickSound.NOT_ALLOWED)
        player.sendMessage(mm.deserialize(themed(messageMm)))
        player.closeInventory()
    }

    protected fun denyMsg(player: Player, key: String, placeholders: Map<String, String> = emptyMap()) {
        clickSoundOverride.set(UiClickSound.NOT_ALLOWED)
        plugin.messages.msg(player, key, placeholders)
        player.closeInventory()
    }

    /**
     * Deny only the current click. Use for disabled controls where the menu should stay open.
     */
    protected fun denyClick() {
        clickSoundOverride.set(UiClickSound.NOT_ALLOWED)
    }

    protected fun saveSettingAndReopen(
        player: Player,
        path: String,
        value: Any,
        message: String,
        placeholders: Map<String, String> = mapOf("value" to value.toString()),
        destination: () -> Menu
    ) {
        plugin.scope.launch(plugin.mainDispatcher) {
            val result = plugin.adminUseCases.settings.updateSettingsConfig(player, path, value, message, placeholders)
            dispatchResult(player, result, denyOnNonSuccess = true)
            plugin.gui.open(player, destination())
        }
    }

    protected fun dispatchResult(player: Player, result: ActionResult, denyOnNonSuccess: Boolean = false) {
        if (denyOnNonSuccess && !result.isSuccess) {
            denyMsg(player, result.key, result.placeholders)
            return
        }
        result.send(plugin, player)
    }

    /**
     * Override the sound played for this click (useful for special cases).
     */
    protected fun overrideClickSound(sound: UiClickSound) {
        clickSoundOverride.set(sound)
    }

    /**
     * Permission guard for menu actions. Returns true when allowed.
     * If denied, plays NOT_ALLOWED sound and optionally sends a message.
     */
    protected fun requirePerm(player: Player, perm: String, messageKey: String? = "errors.no_permission"): Boolean {
        if (player.hasPermission(perm)) return true
        if (messageKey != null) {
            denyMsg(player, messageKey)
        } else {
            deny(player)
        }
        return false
    }

    /**
     * Any-permission guard for menu actions. Returns true when allowed.
     */
    protected fun requireAnyPerm(player: Player, perms: Iterable<String>, messageKey: String? = "errors.no_permission"): Boolean {
        if (perms.any { player.hasPermission(it) }) return true
        if (messageKey != null) {
            denyMsg(player, messageKey)
        } else {
            deny(player)
        }
        return false
    }

    /**
     * Generic guard for menu actions. Returns true when allowed.
     */
    protected fun requireAllowed(player: Player, allowed: Boolean, messageKey: String? = "errors.action_not_allowed"): Boolean {
        if (allowed) return true
        if (messageKey != null) {
            denyMsg(player, messageKey)
        } else {
            deny(player)
        }
        return false
    }

    /**
     * Gate guard based on system settings. Returns true when not blocked.
     */
    protected fun requireNotBlocked(player: Player, option: SystemGateOption): Boolean {
        val reason = blockedReason(option) ?: return true
        denyMm(player, reason)
        return false
    }

    protected fun isBlocked(option: SystemGateOption): Boolean =
        plugin.settings.isBlocked(option)

    protected fun blockedReason(option: SystemGateOption): String? {
        return when {
            plugin.settings.isDisabled(option) -> g("menus.common.blocked.disabled")
            plugin.settings.isPaused(option) -> g("menus.common.blocked.paused")
            else -> null
        }
    }

    protected fun themed(raw: String): String = plugin.settings.applyTitleTokens(raw)
    private data class ElectionClock(val term: Int, val open: Boolean, val lines: List<Pair<Int, Int>>)

    protected fun electionCountdown(now: Instant, term: Int, open: Boolean, vararg lines: Pair<Int, Int>): String {
        clock = ElectionClock(term, open, lines.toList())
        return plugin.clockLabel(now, term, open, locale)
    }

    private fun watchClock(player: Player, inventory: Inventory, snapshot: ElectionClock) {
        val layout = plugin.guiTexts.layout(menuId, inventory.size)
        val settings = plugin.settings
        plugin.scope.launch(plugin.mainDispatcher) {
            while (true) {
                delay(1000)
                if (!player.isOnline || player.openInventory.topInventory != inventory) return@launch
                if (!plugin.isReady()) {
                    player.closeInventory()
                    return@launch
                }
                if (plugin.settings !== settings) {
                    if (plugin.gui.canOpenMenus(player)) plugin.gui.reopenIfViewing(player.uniqueId, this@Menu)
                    else player.closeInventory()
                    return@launch
                }
                val now = Instant.now()
                val term = plugin.voteAccess.currentElectionTerm(now)
                val open = plugin.voteAccess.isElectionOpen(now, term)
                if (term != snapshot.term || open != snapshot.open) {
                    plugin.gui.reopenIfViewing(player.uniqueId, this@Menu)
                    return@launch
                }
                val label = mm.deserialize(themed(plugin.clockLabel(now, term, open, locale)))
                for ((slot, index) in snapshot.lines) {
                    val actual = layout[slot] ?: slot
                    val item = inventory.getItem(actual) ?: continue
                    val meta = item.itemMeta
                    val lore = meta.lore()?.toMutableList() ?: continue
                    if (index !in lore.indices || lore[index] == label) continue
                    lore[index] = label
                    meta.lore(lore)
                    item.itemMeta = meta
                    inventory.setItem(actual, item)
                }
            }
        }
    }

    protected fun g(key: String, placeholders: Map<String, String> = emptyMap()): String =
        plugin.guiTexts.get(key, placeholders, locale)

    protected fun gl(key: String, placeholders: Map<String, String> = emptyMap()): List<String> =
        plugin.guiTexts.getList(key, placeholders, locale)

    protected fun gc(key: String, placeholders: Map<String, String> = emptyMap()): Component =
        mm.deserialize(g(key, placeholders))

    protected fun booleanLabel(value: Boolean): String =
        g(if (value) "menus.common.enabled_true" else "menus.common.enabled_false")

    protected fun filler(name: Component = Component.empty()): ItemStack =
        ItemStack(Material.GRAY_STAINED_GLASS_PANE).apply {
            itemMeta = itemMeta.apply { displayName(name) }
        }

    protected fun mmSafe(raw: String): String = MiniMessageSafety.escapeUntrustedMiniMessage(raw)

    protected fun displayName(player: Player): String =
        plugin.playerDisplayNames.resolve(player).mini

    protected fun displayName(uuid: UUID, lastKnownName: String? = null): String =
        plugin.playerDisplayNames.resolve(uuid, lastKnownName).mini

    protected fun displayName(player: OfflinePlayer, fallbackName: String? = null): String =
        plugin.playerDisplayNames.resolve(player, fallbackName).mini

    protected fun displayNamePlain(player: Player): String =
        plugin.playerDisplayNames.resolve(player).plain

    protected fun displayNamePlain(uuid: UUID, lastKnownName: String? = null): String =
        plugin.playerDisplayNames.resolve(uuid, lastKnownName).plain

    protected fun displayNamePlain(player: OfflinePlayer, fallbackName: String? = null): String =
        plugin.playerDisplayNames.resolve(player, fallbackName).plain

    protected fun icon(mat: Material, nameMm: String, loreMm: List<String> = emptyList()): ItemStack =
        ItemStack(mat).apply {
            itemMeta = itemMeta.apply {
                displayName(mm.deserialize(themed(nameMm)))
                lore(loreMm.map { mm.deserialize(themed(it)) })
            }
        }

    protected fun profilePerks(term: Int, candidate: UUID): List<PerkDef> {
        val chosen = plugin.store.chosenPerks(term, candidate)
        val available = plugin.perks.availablePerksForCandidate(term, candidate).associateBy { it.id }
        return chosen.map { available[it] ?: unknownProfilePerk(it) }.sortedBy { it.displayNameMm.lowercase() }
    }

    private fun unknownProfilePerk(id: String): PerkDef = PerkDef(
        id = id,
        displayNameMm = g("menus.$menuId.unknown_perk.name"),
        loreMm = listOf(
            g("menus.$menuId.unknown_perk.lore.id", mapOf("id" to mmSafe(id))),
            g("menus.$menuId.unknown_perk.lore.reason")
        ),
        adminLoreMm = emptyList(),
        icon = Material.BARRIER,
        onStart = emptyList(),
        onEnd = emptyList(),
        sectionId = "unknown",
        origin = mayorSystem.perks.PerkOrigin.INTERNAL,
        enabled = false
    )

    internal fun drawProfilePerkPage(player: Player, inv: Inventory, perks: List<PerkDef>, page: Int) {
        val pagePerks = perks.drop(page * PROFILE_PERKS_PER_PAGE).take(PROFILE_PERKS_PER_PAGE)
        val slots = profilePerkSlots(pagePerks.size)
        pagePerks.forEachIndexed { index, perk ->
            inv.setItem(slots[index], perkIcon(perkMenuItem(player, perk), showResistancePotion = true))
        }
    }

    internal fun perkMenuItem(player: Player, perk: PerkDef): PerkMenuItem = PerkMenuItem(
        perk.id,
        perk.icon,
        plugin.perks.resolveText(player, perk.displayNameMm),
        plugin.perks.resolveLore(player, perk.loreMm)
    )

    internal fun perkIcon(
        perk: PerkMenuItem,
        namePrefix: String = "",
        footer: List<String> = emptyList(),
        showResistancePotion: Boolean = false
    ): ItemStack {
        val lore = if (footer.isEmpty()) perk.lore else perk.lore + "" + footer
        return icon(perk.material, namePrefix + perk.name, lore)
            .withPerkPotion(perk.material, perk.id, showResistancePotion)
    }

    protected fun iconCfg(mat: Material, baseKey: String, placeholders: Map<String, String> = emptyMap()): ItemStack =
        icon(mat, g("$baseKey.name", placeholders), gl("$baseKey.lore", placeholders))

    protected fun selfHeadCfg(player: Player, baseKey: String, placeholders: Map<String, String> = emptyMap()): ItemStack =
        selfHead(player, g("$baseKey.name", placeholders), gl("$baseKey.lore", placeholders))

    protected fun playerHeadCfg(player: OfflinePlayer, baseKey: String, placeholders: Map<String, String> = emptyMap()): ItemStack =
        playerHead(player, g("$baseKey.name", placeholders), gl("$baseKey.lore", placeholders))

    protected fun playerHeadCfg(uuid: UUID, lastKnownName: String?, baseKey: String, placeholders: Map<String, String> = emptyMap()): ItemStack =
        playerHead(uuid, lastKnownName, g("$baseKey.name", placeholders), gl("$baseKey.lore", placeholders))

    protected fun glow(item: ItemStack): ItemStack {
        val meta = item.itemMeta ?: return item
        meta.addEnchant(Enchantment.UNBREAKING, 1, true)
        meta.addItemFlags(ItemFlag.HIDE_ENCHANTS)
        item.itemMeta = meta
        return item
    }

    /**
     * Player-head icon that uses the real skin.
     *
     * - If the skin isn't cached yet, Paper will usually fetch it over time.
     * - For offline / never-joined players, you typically won't have a skin to show.
     */
    protected fun playerHead(player: OfflinePlayer, nameMm: String, loreMm: List<String> = emptyList()): ItemStack =
        playerHead(player.uniqueId, player.name, nameMm, loreMm)

    /** Shortcut for known UUIDs. */
    protected fun playerHead(uuid: UUID, nameMm: String, loreMm: List<String> = emptyList()): ItemStack =
        playerHead(plugin.playerIdentities.offlinePlayerForProfile(uuid), nameMm, loreMm)

    /**
     * Player-head icon for a stored UUID + last-known name.
     *
     * Why this exists:
     * - Bukkit.getOfflinePlayer(uuid) does not always carry a name (especially on fresh caches),
     *   which can prevent Paper from resolving the correct skin/profile.
     * - Paper's PlayerProfile lets us provide both UUID and name, improving offline head rendering.
     */
    protected fun playerHead(uuid: UUID, lastKnownName: String?, nameMm: String, loreMm: List<String> = emptyList()): ItemStack {
        val item = icon(Material.PLAYER_HEAD, nameMm, loreMm)
        val meta = item.itemMeta as? SkullMeta ?: return item

        val online = Bukkit.getPlayer(uuid)
        if (online != null) {
            meta.owningPlayer = online
            item.itemMeta = meta
            return item
        }

        // Prefer cached textures for offline players (use public API to avoid reflection access issues).
        val profileName = sanitizeProfileName(lastKnownName)
        val profile: Any = if (profileName == null) {
            Bukkit.createProfile(uuid)
        } else {
            Bukkit.createProfile(uuid, profileName)
        }
        val applied = plugin.skins.applyToProfile(profile, uuid)
        if (!setProfile(meta, profile)) {
            meta.owningPlayer = plugin.playerIdentities.offlinePlayerForProfile(uuid)
        }
        item.itemMeta = meta
        if (!applied) {
            plugin.skins.request(uuid, lastKnownName, currentViewer, this)
        }
        return item

    }

    /** Convenience for "this player's head". */
    protected fun selfHead(player: Player, nameMm: String, loreMm: List<String> = emptyList()): ItemStack =
        playerHead(player.uniqueId, nameMm, loreMm)

    protected fun border(inv: Inventory) {
        val glass = filler()
        val size = inv.size
        for (i in 0 until size) {
            val isTop = i < 9
            val isBottom = i >= size - 9
            val isLeft = i % 9 == 0
            val isRight = i % 9 == 8
            if (isTop || isBottom || isLeft || isRight) inv.setItem(i, glass)
        }
    }

    protected fun contentSlots(inv: Inventory): List<Int> = borderedContentSlots(inv.size / 9)

    /**
     * Word-wrap a plain-text blob into lore-sized lines.
     *
     * This intentionally does NOT try to parse MiniMessage tags; treat input as plain text.
     */
    protected fun wrapLore(text: String, maxLineLen: Int = 36): List<String> {
        val cleaned = text.replace("\n", " ").replace("\r", " ").trim()
        if (cleaned.isEmpty()) return emptyList()

        val words = cleaned.split(Regex("\\s+")).filter { it.isNotBlank() }
        val lines = ArrayList<String>()
        var current = StringBuilder()

        for (w in words) {
            if (current.isEmpty()) {
                current.append(w)
                continue
            }

            if (current.length + 1 + w.length <= maxLineLen) {
                current.append(' ').append(w)
            } else {
                lines += current.toString()
                current = StringBuilder(w)
            }
        }
        if (current.isNotEmpty()) lines += current.toString()
        return lines
    }

    /**
     * Uniform name filtering used by menus:
     * - comparison is lowercase-only
     * - prefix matches win
     * - if no prefix matches exist, fall back to contains matches
     */
    protected fun <T> filterByName(items: List<T>, rawFilter: String, nameOf: (T) -> String): List<T> {
        val needle = rawFilter.trim().lowercase()
        if (needle.isBlank()) return items

        val prefixes = mutableListOf<T>()
        val substrings = mutableListOf<T>()
        for (item in items) {
            val name = nameOf(item).lowercase()
            if (name.startsWith(needle)) prefixes.add(item)
            else if (prefixes.isEmpty() && name.contains(needle)) substrings.add(item)
        }
        return prefixes.ifEmpty { substrings }
    }

    /**
     * Formats an [Instant] for UI display.
     *
     * We keep this in the UI base class so menus don't duplicate date formatting logic.
     * Uses the server's default timezone.
     */
    protected fun timeFmt(instant: Instant): String {
        val zdt = instant.atZone(ZoneId.systemDefault())
        return DATE_FMT.format(zdt)
    }

    abstract fun draw(player: Player, inv: Inventory)

    private fun setProfile(meta: SkullMeta, profile: Any): Boolean {
        for (setter in PROFILE_SETTERS) {
            if (!setter.profileType.isAssignableFrom(profile.javaClass)) continue
            try {
                setter.method.invoke(meta, profile)
                return true
            } catch (_: InvocationTargetException) {
                continue
            } catch (_: IllegalArgumentException) {
                continue
            } catch (_: IllegalAccessException) {
                continue
            }
        }
        return false
    }

    private fun sanitizeProfileName(raw: String?): String? {
        val normalized = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
        if (normalized.length > 16) return null
        if (!PROFILE_NAME_PATTERN.matches(normalized)) return null
        return normalized
    }

    private companion object {
        private val DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z")
        private val PROFILE_NAME_PATTERN = Regex("^[A-Za-z0-9._]{1,16}$")
        private val PROFILE_SETTERS: List<ProfileSetter> by lazy(LazyThreadSafetyMode.PUBLICATION) {
            listOf(
                "org.bukkit.profile.PlayerProfile",
                "com.destroystokyo.paper.profile.PlayerProfile"
            ).mapNotNull { name ->
                val type = runCatching { Class.forName(name) }.getOrNull() ?: return@mapNotNull null
                val method = SkullMeta::class.java.methods.firstOrNull {
                    (it.name == "setPlayerProfile" || it.name == "setOwnerProfile") &&
                        it.parameterCount == 1 &&
                        it.parameterTypes[0] == type
                } ?: return@mapNotNull null
                ProfileSetter(type, method)
            }
        }

        private data class ProfileSetter(
            val profileType: Class<*>,
            val method: Method
        )
    }
}

