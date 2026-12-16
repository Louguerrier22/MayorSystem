package mayorSystem.config

import org.bukkit.configuration.ConfigurationSection
import org.bukkit.configuration.file.YamlConfiguration
import java.nio.ByteBuffer
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.WRITE

internal object GuiLayouts {
    val sizes = buildMap {
        for (id in listOf(
            "admin_apply_ban_duration", "admin_apply_ban_type", "admin_bonus_term", "admin_broadcast_settings",
            "admin_debug", "admin_display_reward_target_remove_confirm", "admin_election_settings", "admin_force_elect_confirm", "admin_messaging",
            "admin_monitoring", "admin_perks", "admin_reset_election_confirm", "admin_settings_apply",
            "admin_settings_chat_prompts", "admin_settings_custom_requests", "apply_confirm",
            "confirm_remove_candidate", "governance_settings", "mayor_step_down_confirm", "step_down_confirm",
            "vote_confirm"
        )) put(id, 27)
        for (id in listOf(
            "admin_display", "admin_settings_enable_options", "admin_settings_general",
            "admin_settings_pause_options", "admin_settings_term", "candidate", "candidate_perks_view",
            "mayor_profile"
        )) put(id, 36)
        for (id in listOf(
            "admin", "admin_election", "admin_fake_vote_adjust", "admin_settings", "candidate_comparison",
            "election_archive", "main", "status"
        )) put(id, 45)
        for (id in listOf(
            "admin_apply_ban_search", "admin_audit", "admin_candidates", "admin_display_reward",
            "admin_display_reward_targets", "admin_fake_votes",
            "admin_force_elect", "admin_force_elect_perks", "admin_force_elect_sections", "admin_health",
            "admin_perk_catalog", "admin_perk_refresh", "admin_perk_requests", "admin_perk_section", "apply_perks",
            "apply_sections", "candidate_custom", "candidate_perk_catalog", "candidate_perk_section",
            "candidate_picker", "election_ranking", "vote", "vote_perk_sort"
        )) put(id, 54)
    }

    private fun legacyGroups(gui: YamlConfiguration, id: String, warn: (String) -> Unit = {}): Any? {
        val groups = gui.get("layouts.$id") ?: return null
        if (id == "election_archive" && GuiTexts.parseLayout(groups, 54)?.keys?.any { it >= sizes.getValue(id) } == true) {
            warn("Ignoring legacy layouts.election_archive slots outside the five-row inventory.")
            return emptyList<Int>()
        }
        return groups
    }

    fun read(root: Path, gui: YamlConfiguration, issue: (String, String?, String) -> Unit): Map<String, Map<Int, Int>> {
        val folder = root.resolve("layouts")
        if (!Files.notExists(folder, NOFOLLOW_LINKS) && !Files.isDirectory(folder, NOFOLLOW_LINKS)) {
            issue("layouts", null, "Expected a directory without links.")
            return emptyMap()
        }
        val legacy = gui.get("layouts")
        if (legacy != null && legacy !is ConfigurationSection) {
            issue("gui.yml", "layouts", "Expected a section of menu layouts.")
        }
        return buildMap {
            for ((id, size) in sizes) {
                val file = folder.resolve("$id.yml")
                val separate = !Files.notExists(file, NOFOLLOW_LINKS)
                val value = if (separate) {
                    try {
                        require(Files.isRegularFile(file, NOFOLLOW_LINKS))
                        val bytes = Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readNBytes(65537) }
                        require(bytes.size <= 65536)
                        val yaml = YamlConfiguration()
                        yaml.loadFromString(Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF"))
                        yaml.get("groups")
                    } catch (_: Exception) {
                        issue("layouts/$id.yml", null, "Expected a regular UTF-8 YAML file up to 64 KiB.")
                        continue
                    }
                } else legacyGroups(gui, id) ?: continue
                val slots = GuiTexts.parseLayout(value, size)
                if (slots == null) {
                    issue(if (separate) "layouts/$id.yml" else "gui.yml", if (separate) "groups" else "layouts.$id",
                        "Expected groups of distinct slot numbers from 0 to ${size - 1}.")
                } else if (slots.isNotEmpty()) put(id, slots)
            }
        }
    }

    fun createMissing(root: Path, gui: YamlConfiguration, warn: (String) -> Unit = {}) {
        val folder = root.resolve("layouts")
        Files.createDirectories(folder)
        require(Files.isDirectory(folder, NOFOLLOW_LINKS))
        for ((id, size) in sizes) {
            val file = folder.resolve("$id.yml")
            if (!Files.notExists(file, NOFOLLOW_LINKS)) continue
            val groups = legacyGroups(gui, id, warn) ?: emptyList<Int>()
            require(GuiTexts.parseLayout(groups, size) != null)
            val staged = Files.createTempFile(folder, ".$id-", ".tmp")
            try {
                Files.writeString(staged, "groups: $groups\n", WRITE, NOFOLLOW_LINKS)
                if (!publish(staged, file)) {
                    warn("Cannot safely create missing layout files on this filesystem. Existing files and legacy layouts remain active.")
                    return
                }
            } finally {
                Files.deleteIfExists(staged)
            }
        }
    }

    internal fun publish(staged: Path, file: Path): Boolean = try {
        Files.createLink(file, staged)
        true
    } catch (_: FileAlreadyExistsException) {
        true
    } catch (_: UnsupportedOperationException) {
        false
    } catch (_: FileSystemException) {
        false
    }
}
