package mayorSystem.monitoring.ui

import mayorSystem.MayorPlugin
import mayorSystem.monitoring.HealthCheck
import mayorSystem.monitoring.HealthSeverity
import mayorSystem.ui.Menu
import mayorSystem.monitoring.ui.AdminMonitoringMenu
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory

class AdminHealthMenu(plugin: MayorPlugin) : Menu(plugin, "admin_health") {

    override val title: Component get() = gc("menus.admin_health.title")
    override val rows: Int = 6

    override fun draw(player: Player, inv: Inventory) {
        border(inv)

        val checks = plugin.health.run()
        val counts = checks.groupingBy { it.severity }.eachCount()
        val economyProvider = plugin.economy.providerName()
        val economyLine = if (plugin.economy.isAvailable()) {
            g("menus.admin_health.economy", mapOf("value" to mmSafe(economyProvider ?: "<unknown>")))
        } else {
            g("menus.admin_health.economy_unavailable")
        }

        inv.setItem(
            4,
            icon(
                Material.SPYGLASS,
                g("menus.admin_health.system_health"),
                listOf(
                    g("menus.admin_health.ok", mapOf("value" to (counts[HealthSeverity.OK] ?: 0).toString())),
                    g("menus.admin_health.warn", mapOf("value" to (counts[HealthSeverity.WARN] ?: 0).toString())),
                    g("menus.admin_health.error", mapOf("value" to (counts[HealthSeverity.ERROR] ?: 0).toString())),
                    economyLine,
                    "",
                    g("menus.admin_health.click_entries_for_details")
                )
            )
        )

        val slots = contentSlots(inv.size)
        var idx = 0
        for (check in checks) {
            if (idx >= slots.size) break
            val slot = slots[idx]
            idx++

            val mat = when (check.severity) {
                HealthSeverity.OK -> Material.LIME_DYE
                HealthSeverity.WARN -> Material.YELLOW_DYE
                HealthSeverity.ERROR -> Material.RED_DYE
            }

            val name = when (check.severity) {
                HealthSeverity.OK -> g("menus.admin_health.ok_2", mapOf("check" to mmSafe(check.title)))
                HealthSeverity.WARN -> g("menus.admin_health.warn_2", mapOf("check" to mmSafe(check.title)))
                HealthSeverity.ERROR -> g("menus.admin_health.error_2", mapOf("check" to mmSafe(check.title)))
            }

            val lore = mutableListOf<String>()
            lore += "<dark_gray>${check.id}</dark_gray>"
            if (check.details.isNotEmpty()) {
                lore += ""
                lore += check.details.take(6).map { "<gray>${mmSafe(it)}</gray>" }
            }
	            val suggestion = check.suggestion
	            if (!suggestion.isNullOrBlank()) {
                lore += ""
                lore += g("menus.admin_health.fix")
	                lore += wrapLore(suggestion, 34).map { "<gray>${mmSafe(it)}</gray>" }
            }
            lore += ""
            lore += g("menus.admin_health.click_print_full_to_console")

            val item = icon(mat, name, lore)
            inv.setItem(slot, item)
            // Clicking a row is informational; keep it as a simple UI click.
            set(slot, item) { p, _ ->
                val report = buildReport(listOf(check))
                plugin.logger.info("HealthCheck\n$report")
                plugin.messages.msg(p, "admin.monitoring.health_printed_for", mapOf("id" to mmSafe(check.id)))
            }
        }

        // Buttons
        val copy = icon(Material.PAPER, g("menus.admin_health.copy_report"), listOf(g("menus.admin_health.prints_full_report_to_console")))
        inv.setItem(49, copy)
        setConfirm(49, copy) { p, _ ->
            val report = buildReport(checks)
            plugin.logger.info("HealthCheck\n$report")
            plugin.messages.msg(p, "admin.monitoring.health_printed")
        }

        val back = icon(Material.ARROW, g("menus.common.back.name"))
        inv.setItem(45, back)
        set(45, back) { p, _ -> plugin.gui.open(p, AdminMonitoringMenu(plugin)) }

        val refresh = icon(Material.SPYGLASS, g("menus.admin_health.refresh"))
        inv.setItem(53, refresh)
        set(53, refresh) { p, _ -> plugin.gui.open(p, AdminHealthMenu(plugin)) }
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

    private fun buildReport(checks: List<HealthCheck>): String {
        val sb = StringBuilder()
        for (c in checks) {
            sb.append("[").append(c.severity.name).append("] ").append(c.id).append(" - ").append(c.title).append("\n")
            for (d in c.details) sb.append("  - ").append(d).append("\n")
            if (!c.suggestion.isNullOrBlank()) sb.append("  Fix: ").append(c.suggestion).append("\n")
            sb.append("\n")
        }
        return sb.toString().trimEnd()
    }

}

