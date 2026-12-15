package mayorSystem.elections.ui

import mayorSystem.MayorPlugin
import mayorSystem.data.CustomPerkRequest
import mayorSystem.data.RequestStatus
import mayorSystem.ui.Menu
import mayorSystem.ui.menus.ApplyPerksMenu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.PotionMeta
import org.bukkit.potion.PotionType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AdminForceElectPerksMenu(
    plugin: MayorPlugin,
    private val sectionId: String,
    private val customRequests: List<CustomPerkRequest>? = null
) : Menu(plugin, "admin_force_elect_perks") {

    override val title: Component get() = gc("menus.admin_force_elect_perks.title")
    override val rows: Int = 6

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val session = AdminForceElectFlow.get(player.uniqueId)
        if (session == null) {
            plugin.gui.open(player, AdminForceElectMenu(plugin))
            return
        }

        val term = session.termIndex
        val allowed = plugin.settings.perksAllowed(term)
        val chosen = session.chosenPerks
        val sectionLimit = plugin.perks.sectionPickLimit(sectionId)
        val sectionSelected = plugin.perks.countSelectedInSection(chosen, sectionId)
        val modeLabel = if (session.mode == AdminForceElectFlow.Mode.SET_FORCED) g("menus.admin_force_elect_perks.set_forced") else g("menus.admin_force_elect_perks.elect_now")
        if (sectionId == ApplyPerksMenu.CUSTOM_SECTION_ID && customRequests == null) {
            plugin.scope.launch(plugin.mainDispatcher) {
                val approved = withContext(Dispatchers.IO) {
                    plugin.store.listRequests(term, RequestStatus.APPROVED)
                        .filter { it.candidate == session.target }
                        .sortedBy { it.id }
                }
                if (player.isOnline) {
                    plugin.gui.open(player, AdminForceElectPerksMenu(plugin, sectionId, approved))
                }
            }
        }

        inv.setItem(
            4,
            icon(
                Material.DIAMOND,
                g("menus.admin_force_elect_perks.selected", mapOf("selected" to chosen.size.toString(), "allowed" to allowed.toString())),
                buildList {
                    add(g("menus.admin_force_elect_perks.target", mapOf("target" to session.targetName)))
                    add(g("menus.admin_force_elect_perks.mode", mapOf("mode_label" to modeLabel)))
                    add(g("menus.admin_force_elect_perks.section", mapOf("section_id" to sectionId)))
                    if (sectionLimit != null) {
                        add(g("menus.admin_force_elect_perks.section_limit", mapOf("section_selected" to sectionSelected.toString(), "section_limit" to sectionLimit.toString())))
                    }
                }
            )
        )

        val perkItems: List<Pair<String, Triple<String, List<String>, Material>>> = when (sectionId) {
            ApplyPerksMenu.CUSTOM_SECTION_ID -> {
                val approved = customRequests ?: emptyList()

                approved.map { req ->
                    val perkId = "custom:${req.id}"
                    val safeTitle = mmSafe(req.title)
                    val safeDesc = mmSafe(req.description)
                    val name = "<gold>$safeTitle</gold>"
                    val lore = buildList {
                        add(g("menus.admin_force_elect_perks.custom_perk_request", mapOf("id" to req.id.toString())))
                        if (safeDesc.isNotBlank()) {
                            add("")
                            add("<dark_gray>$safeDesc</dark_gray>")
                        }
                    }
                    perkId to Triple(name, lore, Material.ANVIL)
                }
            }

            else -> {
                val base = "perks.sections.$sectionId"
                val enabled = plugin.config.getBoolean("$base.enabled", true)
                if (!enabled) emptyList() else {
                    val perksSec = plugin.config.getConfigurationSection("$base.perks")
                    if (perksSec == null) emptyList() else {
                        perksSec.getKeys(false)
                            .sorted()
                            .mapNotNull { perkId ->
                                val pBase = "$base.perks.$perkId"
                                if (!plugin.config.getBoolean("$pBase.enabled", true)) return@mapNotNull null
                                val name = plugin.config.getString("$pBase.display_name") ?: "<white>$perkId</white>"
                                val lore = plugin.config.getStringList("$pBase.lore")

                                val iconKey = (plugin.config.getString("$pBase.icon")
                                    ?: plugin.config.getString("$base.icon")
                                    ?: "POTION").uppercase()
                                val iconMat = runCatching { Material.valueOf(iconKey) }.getOrDefault(Material.POTION)

                                perkId to Triple(name, lore, iconMat)
                            }
                    }
                }
            }
        }

        if (perkItems.isEmpty()) {
            inv.setItem(
                22,
                icon(
                    Material.BARRIER,
                    g("menus.admin_force_elect_perks.no_perks_found"),
                    listOf(g("menus.admin_force_elect_perks.this_section_has_no_enabled_perks"))
                )
            )
        } else {
            val slots = contentSlots(inv)
            for ((index, entry) in perkItems.take(slots.size).withIndex()) {
                val slot = slots[index]
                val (perkId, triple) = entry
                val (name, lore, fallback) = triple
                val selected = chosen.contains(perkId)

                val item = perkIcon(
                    fallback,
                    perkId,
                    (if (selected) g("menus.admin_force_elect_perks.x") else "<gray>[ ]</gray> ") + name,
                    lore + listOf(
                        "",
                        g("menus.admin_force_elect_perks.click_to", mapOf("state" to (if (selected) g("menus.admin_force_elect_perks.remove") else g("menus.admin_force_elect_perks.select")))),
                        g("menus.admin_force_elect_perks.selected_2", mapOf("selected" to chosen.size.toString(), "allowed" to allowed.toString()))
                    )
                )
                if (selected) glow(item)
                inv.setItem(slot, item)
                set(slot, item) { p ->
                    val next = chosen.toMutableSet()
                    if (selected) {
                        next.remove(perkId)
                    } else {
                        if (next.size >= allowed) {
                            denyMsg(p, "admin.perks.perk_limit", mapOf("limit" to allowed.toString()))
                            return@set
                        }
                        if (sectionLimit != null) {
                            val sectionCount = plugin.perks.countSelectedInSection(next, sectionId)
                            if (sectionCount >= sectionLimit) {
                                denyMsg(p, "admin.perks.section_limit", mapOf("section" to sectionId, "limit" to sectionLimit.toString()))
                                return@set
                            }
                        }
                        next.add(perkId)
                    }
                    AdminForceElectFlow.setChosenPerks(p.uniqueId, next)
                    plugin.gui.open(p, AdminForceElectPerksMenu(plugin, sectionId))
                }
            }
        }

        val back = icon(Material.ARROW, g("menus.admin_force_elect_perks.back"), listOf(g("menus.admin_force_elect_perks.return_to_section_list")))
        inv.setItem(45, back)
        set(45, back) { p -> plugin.gui.open(p, AdminForceElectSectionsMenu(plugin)) }

        val next = icon(
            Material.LIME_WOOL,
            g("menus.admin_force_elect_perks.next"),
            listOf(
                g("menus.admin_force_elect_perks.go_to_confirmation"),
                g("menus.admin_force_elect_perks.force_elect_on_the_next_page")
            )
        )
        inv.setItem(53, next)
        set(53, next) { p ->
            val current = AdminForceElectFlow.get(p.uniqueId)
            val selected = current?.chosenPerks?.size ?: 0
            if (selected != allowed) {
                denyMsg(
                    p,
                    "admin.perks.perk_exact",
                    mapOf("limit" to allowed.toString(), "selected" to selected.toString())
                )
                return@set
            }
            plugin.gui.open(p, AdminForceElectConfirmMenu(plugin))
        }
    }

    private fun perkIcon(mat: Material, perkId: String, nameMm: String, loreMm: List<String>): ItemStack {
        val item = icon(mat, nameMm, loreMm)
        if (!isPotionMaterial(mat)) return item
        val potionType = potionTypeFor(perkId) ?: return item
        val meta = item.itemMeta as? PotionMeta ?: return item
        meta.setBasePotionType(potionType)
        item.itemMeta = meta
        return item
    }

    private fun isPotionMaterial(mat: Material): Boolean =
        mat == Material.POTION || mat == Material.SPLASH_POTION || mat == Material.LINGERING_POTION

    private fun potionTypeFor(perkId: String): PotionType? {
        val key = perkId.lowercase()
        return when {
            key.startsWith("speed") -> PotionType.SWIFTNESS
            key.startsWith("jump_boost") || key.startsWith("jump") -> PotionType.LEAPING
            key.startsWith("night_vision") -> PotionType.NIGHT_VISION
            key.startsWith("fire_resistance") -> PotionType.FIRE_RESISTANCE
            key.startsWith("water_breathing") -> PotionType.WATER_BREATHING
            key.startsWith("slow_falling") -> PotionType.SLOW_FALLING
            key.startsWith("luck") -> PotionType.LUCK
            key.startsWith("strength") -> PotionType.STRENGTH
            key.startsWith("regeneration") -> PotionType.REGENERATION
            else -> null
        }
    }
}

