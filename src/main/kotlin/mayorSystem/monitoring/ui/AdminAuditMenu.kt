package mayorSystem.monitoring.ui

import mayorSystem.MayorPlugin
import mayorSystem.monitoring.AuditEvent
import mayorSystem.ui.Menu
import mayorSystem.monitoring.ui.AdminMonitoringMenu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import java.time.format.DateTimeFormatter
import java.util.Locale

class AdminAuditMenu(
    plugin: MayorPlugin,
    private val page: Int = 0,
    private val termFilter: Int? = null,
    private val actorFilter: String? = null,
    private val actionFilter: String? = null
) : Menu(plugin, "admin_audit") {

    override val title: Component get() = gc("menus.admin_audit.title")
    override val rows: Int = 6

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val all = plugin.audit.recent()
        val filtered = all.asSequence()
            .filter { termFilter == null || it.term == termFilter }
            .filter { actorFilter.isNullOrBlank() || it.actorName.contains(actorFilter, ignoreCase = true) }
            .filter { actionFilter.isNullOrBlank() || it.action.contains(actionFilter, ignoreCase = true) }
            .toList()

        inv.setItem(
            4,
            icon(
                Material.PAPER,
                g("menus.admin_audit.events", mapOf("value" to filtered.size.toString())),
                listOf(
                    g("menus.admin_audit.term_filter", mapOf("value" to (termFilter?.let { "#${it + 1}" } ?: "<none>"))),
                    g("menus.admin_audit.actor_filter", mapOf("value" to mmSafe(actorFilter ?: "<none>"))),
                    g("menus.admin_audit.action_filter", mapOf("value" to mmSafe(actionFilter ?: "<none>"))),
                    "",
                    g("menus.admin_audit.newest_at_bottom_scroll_by_pages")
                )
            )
        )

        val slots = contentSlots(inv.size)
        // Keep stable ordering: oldest -> newest, page from the end.
        val perPage = slots.size
        val totalPages = ((filtered.size + perPage - 1) / perPage).coerceAtLeast(1)
        val safePage = page.coerceIn(0, totalPages - 1)

        val startFromEnd = (filtered.size - (safePage + 1) * perPage).coerceAtLeast(0)
        val endExclusive = (filtered.size - safePage * perPage).coerceAtMost(filtered.size)
        val pageEvents = filtered.subList(startFromEnd, endExclusive)

        var i = 0
        for (e in pageEvents) {
            if (i >= slots.size) break
            val slot = slots[i]
            i++
            val item = eventItem(e)
            inv.setItem(slot, item)
            // Viewing details is navigation / info, not a confirm action.
            set(slot, item) { p, _ ->
                val lines = describeEvent(e)
                plugin.messages.msg(p, "admin.monitoring.audit_event", mapOf("action" to mmSafe(e.action)))
                lines.forEach { p.sendMessage(mm.deserialize(it)) }
            }
        }

        // Paging + filter controls
        val prev = icon(Material.ARROW, g("menus.admin_audit.prev"))
        inv.setItem(46, prev)
        set(46, prev) { p, _ ->
            if (safePage >= totalPages - 1) {
                denyClick()
            } else {
                plugin.gui.open(p, AdminAuditMenu(plugin, safePage + 1, termFilter, actorFilter, actionFilter))
            }
        }

        val next = icon(Material.ARROW, g("menus.admin_audit.next"))
        inv.setItem(53, next)
        set(53, next) { p, _ ->
            if (safePage <= 0) {
                denyClick()
            } else {
                plugin.gui.open(p, AdminAuditMenu(plugin, safePage - 1, termFilter, actorFilter, actionFilter))
            }
        }

        val filterTerm = icon(Material.CLOCK, g("menus.admin_audit.filter_term"), listOf(g("menus.admin_audit.click_to_set_clear_term_filter")))
        inv.setItem(47, filterTerm)
        set(47, filterTerm) { p, _ ->
            plugin.gui.openAnvilPrompt(
                p,
                mm.deserialize(g("menus.admin_audit.filter_term_number")),
                termFilter?.let { (it + 1).toString() } ?: "") { who, text ->
                val parsed = text?.trim()?.takeIf { it.isNotBlank() }?.toIntOrNull()?.let { it - 1 }
                val nextPage = if (text == null) safePage else 0
                plugin.gui.open(who, AdminAuditMenu(plugin, nextPage, if (text == null) termFilter else parsed, actorFilter, actionFilter))
            }
        }

        val filterActor = icon(Material.PLAYER_HEAD, g("menus.admin_audit.filter_actor"), listOf(g("menus.admin_audit.partial_name_match")))
        inv.setItem(48, filterActor)
        set(48, filterActor) { p, _ ->
            plugin.gui.openAnvilPrompt(
                p,
                mm.deserialize(g("menus.admin_audit.filter_actor")),
                actorFilter ?: "") { who, text ->
                val nextVal = text?.trim()?.takeIf { it.isNotBlank() }
                val nextPage = if (text == null) safePage else 0
                plugin.gui.open(who, AdminAuditMenu(plugin, nextPage, termFilter, if (text == null) actorFilter else nextVal, actionFilter))
            }
        }

        val filterAction = icon(Material.NAME_TAG, g("menus.admin_audit.filter_action"), listOf(g("menus.admin_audit.partial_match_ex_request_config")))
        inv.setItem(49, filterAction)
        set(49, filterAction) { p, _ ->
            plugin.gui.openAnvilPrompt(
                p,
                mm.deserialize(g("menus.admin_audit.filter_action")),
                actionFilter ?: "") { who, text ->
                val nextVal = text?.trim()?.takeIf { it.isNotBlank() }
                val nextPage = if (text == null) safePage else 0
                plugin.gui.open(who, AdminAuditMenu(plugin, nextPage, termFilter, actorFilter, if (text == null) actionFilter else nextVal))
            }
        }

        val clear = icon(Material.BARRIER, g("menus.admin_audit.clear_filters"))
        inv.setItem(50, clear)
        set(50, clear) { p, _ -> plugin.gui.open(p, AdminAuditMenu(plugin, 0, null, null, null)) }

        val export = icon(Material.WRITABLE_BOOK, g("menus.admin_audit.export"), listOf(g("menus.admin_audit.writes_a_jsonl_export_file")))
        inv.setItem(51, export)
        setConfirm(51, export) { p, _ ->
            val f = plugin.audit.export(filtered)
            plugin.messages.msg(p, "admin.monitoring.exported", mapOf("file" to mmSafe(f.name)))
        }

        val back = icon(Material.ARROW, g("menus.common.back.name"))
        inv.setItem(45, back)
        set(45, back) { p, _ -> plugin.gui.open(p, AdminMonitoringMenu(plugin)) }

        val refresh = icon(Material.SPYGLASS, g("menus.admin_audit.refresh"))
        inv.setItem(52, refresh)
        set(52, refresh) { p, _ -> plugin.gui.open(p, AdminAuditMenu(plugin, safePage, termFilter, actorFilter, actionFilter)) }
    }

    private fun contentSlots(size: Int): List<Int> {
        val rows = size / 9
        val slots = mutableListOf<Int>()
        for (r in 1 until rows - 1) {
            for (c in 1..7) {
                slots += r * 9 + c
            }
        }
        return slots
    }

    private fun eventItem(e: AuditEvent): org.bukkit.inventory.ItemStack {
        val mat = when {
            e.action.contains("CONFIG", ignoreCase = true) -> Material.PAPER
            e.action.contains("REQUEST", ignoreCase = true) -> Material.WRITABLE_BOOK
            e.action.contains("CANDIDATE", ignoreCase = true) -> Material.NAME_TAG
            e.action.contains("ELECTION", ignoreCase = true) -> Material.COMPARATOR
            e.action.contains("BAN", ignoreCase = true) -> Material.BARRIER
            else -> Material.BOOK
        }

        val ts = TS_FMT.format(e.timestamp)
        val name = "<white>${mmSafe(e.action)}</white>"
        val lore = mutableListOf<String>()
        lore += g("menus.admin_audit.time", mapOf("ts" to ts.toString()))
        lore += g("menus.admin_audit.actor", mapOf("actor" to mmSafe(e.actorName)))
        if (e.term != null) lore += g("menus.admin_audit.term", mapOf("term" to (e.term + 1).toString()))
        if (!e.target.isNullOrBlank()) lore += g("menus.admin_audit.target", mapOf("value" to mmSafe(e.target)))
        if (e.details.isNotEmpty()) {
            lore += ""
            for ((k, v) in e.details.entries.take(6)) {
                lore += "<dark_gray>$k:</dark_gray> <gray>${mmSafe(v)}</gray>"
            }
            if (e.details.size > 6) lore += g("menus.admin_audit.more", mapOf("value" to (e.details.size - 6).toString()))
        }
        lore += ""
        lore += g("menus.admin_audit.click_details_in_chat")

        return icon(mat, name, lore)
    }

    private fun describeEvent(e: AuditEvent): List<String> {
        val lines = mutableListOf<String>()
        lines += g("menus.admin_audit.time_2", mapOf("value" to (TS_FMT.format(e.timestamp)).toString()))
        lines += g("menus.admin_audit.actor", mapOf("actor" to mmSafe(e.actorName)))
        if (e.actorUuid != null) lines += g("menus.admin_audit.actor_uuid", mapOf("value" to e.actorUuid))
        if (e.term != null) lines += g("menus.admin_audit.term", mapOf("term" to (e.term + 1).toString()))
        if (!e.target.isNullOrBlank()) lines += g("menus.admin_audit.target", mapOf("value" to mmSafe(e.target)))

        if (e.details.isNotEmpty()) {
            lines += g("menus.admin_audit.details")
            for ((k, v) in e.details) {
                lines += "<dark_gray>-</dark_gray> <white>${mmSafe(k)}</white><dark_gray>:</dark_gray> <gray>${mmSafe(v)}</gray>"
            }
        }

        return lines
    }

    private companion object {
        private val TS_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)
    }
}

