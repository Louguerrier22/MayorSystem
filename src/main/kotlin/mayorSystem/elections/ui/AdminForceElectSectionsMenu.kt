package mayorSystem.elections.ui

import java.util.UUID
import mayorSystem.MayorPlugin
import mayorSystem.data.RequestStatus
import mayorSystem.ui.Menu
import mayorSystem.ui.menus.ApplyPerksMenu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AdminForceElectSectionsMenu(
    plugin: MayorPlugin,
    private val approvedCustomLoaded: Boolean = false,
    private val approvedCustomAvailable: Boolean = false
) : Menu(plugin, "admin_force_elect_sections") {

    override val title: Component get() = gc("menus.admin_force_elect_sections.title")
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
        val modeLabel = if (session.mode == AdminForceElectFlow.Mode.SET_FORCED) g("menus.admin_force_elect_sections.set_forced") else g("menus.admin_force_elect_sections.elect_now")
        if (!approvedCustomLoaded) {
            plugin.scope.launch(plugin.mainDispatcher) {
                val approved = withContext(Dispatchers.IO) {
                    plugin.store.listRequests(term, RequestStatus.APPROVED)
                        .any { it.candidate == session.target }
                }
                if (player.isOnline) {
                    plugin.gui.open(player, AdminForceElectSectionsMenu(plugin, approvedCustomLoaded = true, approvedCustomAvailable = approved))
                }
            }
        }

        inv.setItem(
            4,
            icon(
                Material.NETHER_STAR,
                g("menus.admin_force_elect_sections.pick_perks_for", mapOf("target" to session.targetName)),
                listOf(
                    g("menus.admin_force_elect_sections.term", mapOf("term" to (term + 1).toString())),
                    g("menus.admin_force_elect_sections.mode", mapOf("mode_label" to modeLabel)),
                    g("menus.admin_force_elect_sections.selected", mapOf("selected" to chosen.size.toString(), "allowed" to allowed.toString())),
                    "",
                    g("menus.admin_force_elect_sections.admin_force_elect_flow")
                )
            )
        )

        val secRoot = plugin.config.getConfigurationSection("perks.sections")
        val slots = contentSlots(inv)
        var slotIndex = 0
        if (secRoot != null) {
            for (sectionId in secRoot.getKeys(false)) {
                if (slotIndex >= slots.size) break

                val base = "perks.sections.$sectionId"
                val enabled = plugin.config.getBoolean("$base.enabled", true)
                if (!enabled) continue
                val slot = slots[slotIndex++]

                val display = plugin.config.getString("$base.display_name") ?: "<white>$sectionId</white>"
                val iconMat = runCatching {
                    Material.valueOf((plugin.config.getString("$base.icon") ?: "CHEST").uppercase())
                }.getOrDefault(Material.CHEST)

                val item = icon(
                    iconMat,
                    display,
                    listOf(
                        g("menus.admin_force_elect_sections.click_to_browse_perks"),
                        g("menus.admin_force_elect_sections.section", mapOf("section_id" to sectionId.toString()))
                    )
                )
                inv.link(slot, item) { AdminForceElectPerksMenu(plugin, sectionId) }
            }
        }

        if (slotIndex < slots.size) {
            val slot = slots[slotIndex]
            if (!approvedCustomLoaded) {
                val item = icon(
                    Material.CLOCK,
                    g("menus.admin_force_elect_sections.custom_perks"),
                    listOf(g("menus.admin_force_elect_sections.loading_approved_custom_perks"))
                )
                inv.setItem(slot, item)
            } else if (approvedCustomAvailable) {
                val item = icon(
                    Material.ANVIL,
                    g("menus.admin_force_elect_sections.custom_perks_2"),
                    listOf(
                        g("menus.admin_force_elect_sections.approved_custom_perks"),
                        g("menus.admin_force_elect_sections.admins_must_approve_first")
                    )
                )
                inv.link(slot, item) { AdminForceElectPerksMenu(plugin, ApplyPerksMenu.CUSTOM_SECTION_ID) }
            } else {
                val item = icon(
                    Material.GRAY_DYE,
                    g("menus.admin_force_elect_sections.custom_perks"),
                    listOf(
                        g("menus.admin_force_elect_sections.no_approved_custom_perks"),
                        g("menus.admin_force_elect_sections.request_from_candidate_custom_perks")
                    )
                )
                inv.setItem(slot, item)
            }
        }

        val next = icon(
            Material.LIME_WOOL,
            g("menus.admin_force_elect_sections.next"),
            listOf(
                g("menus.admin_force_elect_sections.selected", mapOf("selected" to chosen.size.toString(), "allowed" to allowed.toString())),
                g("menus.admin_force_elect_sections.confirm_force_elect_on_next_page")
            )
        )
        inv.button(53, next) { p ->
            val current = AdminForceElectFlow.get(p.uniqueId)
            val selected = current?.chosenPerks?.size ?: 0
            if (selected != allowed) {
                denyMsg(
                    p,
                    "admin.perks.perk_exact",
                    mapOf("limit" to allowed.toString(), "selected" to selected.toString())
                )
                return@button
            }
            plugin.gui.open(p, AdminForceElectConfirmMenu(plugin))
        }

        inv.link(45, Material.ARROW,
            g("menus.admin_force_elect_sections.back"),
            g("menus.admin_force_elect_sections.return_to_player_list")
        ) { AdminForceElectMenu(plugin) }

        val cancel = icon(Material.RED_DYE, g("menus.common.cancel.name"), listOf(g("menus.admin_force_elect_sections.discard_changes")))
        inv.denyButton(49, cancel) { p, _ ->
            AdminForceElectFlow.clear(p.uniqueId)
            plugin.gui.open(p, AdminForceElectMenu(plugin))
        }
    }
}

internal suspend fun openForceElectSections(
    plugin: MayorPlugin,
    admin: Player,
    term: Int,
    uuid: UUID,
    name: String,
    mode: AdminForceElectFlow.Mode
) {
    val preselected = withContext(Dispatchers.IO) {
        val available = plugin.perks.availablePerksForCandidate(term, uuid).mapTo(hashSetOf()) { it.id }
        if (plugin.store.isCandidate(term, uuid)) {
            plugin.store.chosenPerks(term, uuid).filterTo(linkedSetOf()) { it in available }
        } else {
            emptySet()
        }
    }
    AdminForceElectFlow.start(admin.uniqueId, term, uuid, name, preselected, mode)
    plugin.gui.open(admin, AdminForceElectSectionsMenu(plugin))
}
