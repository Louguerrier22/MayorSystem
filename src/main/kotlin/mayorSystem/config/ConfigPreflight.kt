package mayorSystem.config

import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.time.Duration
import java.time.OffsetDateTime
import mayorSystem.domain.election.MAX_CURRENT_TERM
import mayorSystem.rewards.DisplayRewardMode
import mayorSystem.showcase.ShowcaseMode
import org.bukkit.configuration.ConfigurationSection
import org.bukkit.configuration.InvalidConfigurationException
import org.bukkit.configuration.file.YamlConfiguration

internal class ConfigPreflight(private val directory: File, private val resource: (String) -> InputStream?) {
    sealed interface Result

    data class Ready(
        val config: YamlConfiguration,
        val settings: Settings,
        val messages: YamlConfiguration,
        val messageDefaults: YamlConfiguration,
        val gui: GuiTexts.ConfigHolder,
        val defaultsChanged: Set<String>
    ) : Result

    data class Invalid(val issues: List<Issue>) : Result

    data class Issue(val file: String, val path: String?, val reason: String) {
        val location: String get() = if (path == null) file else "$file ($path)"
    }

    fun prepare(edit: Pair<String, Any?>? = null): Result {
        val issues = Issues()
        val config = read("config.yml", issues)
        val messages = read("messages.yml", issues)
        val gui = read("gui.yml", issues)
        val languages = readLanguages(issues)
        if (config == null || messages == null || gui == null) return Invalid(issues.values)

        for ((name, file) in listOf("config.yml" to config, "messages.yml" to messages, "gui.yml" to gui)) {
            validateKnown(name, file.yaml, file.defaults, issues)
        }
        for ((locale, yaml) in languages) {
            validateKnown("lang/$locale.yml", yaml, gui.defaults, issues, translation = true)
        }
        validateSettings(config.yaml, issues)
        val layouts = validateLayouts(gui, issues)
        if (issues.values.isNotEmpty()) return Invalid(issues.values)

        if (edit != null) {
            config.yaml.set(edit.first, edit.second)
            validateKnown("config.yml", config.yaml, config.defaults, issues)
            validateSettings(config.yaml, issues)
            if (issues.values.isNotEmpty()) return Invalid(issues.values)
        }

        val changed = mutableSetOf<String>()
        val legacyReward = !config.yaml.isConfigurationSection("display_reward")
        val legacyGroupEnabled = config.yaml.getBoolean("title.username_group_enabled", true)
        val legacyGroup = config.yaml.getString("title.username_group")?.trim()?.takeIf(String::isNotEmpty) ?: "mayor_current"
        val legacyNoCandidatesChat = config.yaml.getString("election.broadcast.no_candidates.chat")
            ?.takeUnless { config.yaml.isSet("election.broadcast.no_candidates.chat_lines") }
        if (ConfigDefaultsSync.copyMissingKeys(config.yaml, config.defaults)) changed += "config.yml"
        if (legacyReward && config.yaml.isConfigurationSection("display_reward")) {
            config.yaml.set("display_reward.enabled", legacyGroupEnabled)
            config.yaml.set("display_reward.rank.enabled", legacyGroupEnabled)
            config.yaml.set("display_reward.rank.luckperms_group", legacyGroup)
        }
        if (legacyNoCandidatesChat != null) {
            config.yaml.set("election.broadcast.no_candidates.chat_lines", listOf(legacyNoCandidatesChat))
        }
        config.yaml.setDefaults(config.defaults)
        val settings = Settings.from(config.yaml)
        for (invalid in settings.displayReward.targets.invalid) {
            issues.add("config.yml", invalid.path, "Expected valid reward targets and modes.")
        }
        if (issues.values.isNotEmpty()) return Invalid(issues.values)

        completeText("messages.yml", messages, legacyMessageDefaults, changed)
        completeText("gui.yml", gui, legacyGuiDefaults, changed)
        return Ready(
            config.yaml,
            settings,
            messages.yaml,
            messages.defaults,
            GuiTexts.ConfigHolder(gui.yaml, gui.defaults, languages, layouts),
            changed
        )
    }

    private fun completeText(name: String, file: LoadedFile, legacy: Map<String, String>, changed: MutableSet<String>) {
        if (ConfigDefaultsSync.copyMissingKeys(file.yaml, file.defaults)) changed += name
        if (ConfigDefaultsSync.replaceLegacyValues(file.yaml, file.defaults, legacy)) changed += name
    }

    private fun read(name: String, issues: Issues): LoadedFile? {
        val defaults = readYaml(name, issues, source = {
            resource(name) ?: error("Bundled resource unavailable")
        }) ?: return null
        val data = readYaml(name, issues, emptyIfMissing = true, source = {
            Files.newInputStream(directory.toPath().resolve(name), NOFOLLOW_LINKS)
        }) ?: return null
        return LoadedFile(data, defaults)
    }

    private fun readLanguages(issues: Issues): Map<String, YamlConfiguration> {
        val directory = directory.toPath().resolve("lang")
        if (Files.notExists(directory, NOFOLLOW_LINKS) || Files.isSymbolicLink(directory)) return emptyMap()
        val languages = linkedMapOf<String, YamlConfiguration>()
        try {
            Files.newDirectoryStream(directory) { path ->
                GuiTexts.languageFilename.matches(path.fileName.toString()) && Files.isRegularFile(path, NOFOLLOW_LINKS)
            }.use { paths ->
                val sources = paths.asSequence().take(GuiTexts.languageMaxFiles + 1).toList()
                if (sources.size > GuiTexts.languageMaxFiles) {
                    issues.add("lang", null, "Too many translation files.")
                }
                for (path in sources.take(GuiTexts.languageMaxFiles).sorted()) {
                    val name = path.fileName.toString()
                    val yaml = readYaml("lang/$name", issues, maxBytes = GuiTexts.languageMaxBytes) {
                        Files.newInputStream(path, NOFOLLOW_LINKS)
                    }
                    if (yaml != null) languages[name.removeSuffix(".yml")] = yaml
                }
            }
        } catch (_: Exception) {
            issues.add("lang", null, "Could not read the translations directory.")
        }
        return languages
    }

    private fun readYaml(
        file: String,
        issues: Issues,
        maxBytes: Int = 4 * 1024 * 1024,
        emptyIfMissing: Boolean = false,
        source: () -> InputStream
    ): YamlConfiguration? = try {
        val bytes = source().use { it.readNBytes(maxBytes + 1) }
        if (bytes.size > maxBytes) {
            issues.add(file, null, "File exceeds the YAML size limit.")
            null
        } else {
            val text = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
            YamlConfiguration().apply { loadFromString(text) }
        }
    } catch (_: NoSuchFileException) {
        if (emptyIfMissing) YamlConfiguration() else unreadable(file, issues)
    } catch (_: InvalidConfigurationException) {
        issues.add(file, null, "Invalid YAML syntax or structure.")
        null
    } catch (_: Exception) {
        unreadable(file, issues)
    }

    private fun unreadable(file: String, issues: Issues): YamlConfiguration? {
        issues.add(file, null, "Could not read the YAML file as UTF-8.")
        return null
    }

    private fun validateKnown(
        name: String,
        yaml: ConfigurationSection,
        defaults: ConfigurationSection,
        issues: Issues,
        translation: Boolean = false,
        prefix: String = ""
    ) {
        for (key in defaults.getKeys(false)) {
            val path = if (prefix.isEmpty()) key else "$prefix.$key"
            if (path == "layouts" && (translation || name == "gui.yml")) continue
            val value = yaml.get(key) ?: continue
            val fallback = defaults.get(key)
            if (fallback is ConfigurationSection && value is ConfigurationSection) {
                validateKnown(name, value, fallback, issues, translation, path)
            } else if (!validType(name, path, fallback, value, translation)) {
                issues.add(name, path, "Value has the wrong type.")
            }
        }
    }

    private fun validType(name: String, path: String, fallback: Any?, value: Any, translation: Boolean): Boolean =
        when {
            fallback is ConfigurationSection -> false
            translation -> value is String || (fallback is List<*> && value is List<*> && value.all { it is String })
            name == "gui.yml" -> when (fallback) {
                is List<*> -> value is String || (value is List<*> && value.all { it is String || it is Number || it is Boolean })
                else -> value is String || value is Number || value is Boolean
            }
            name == "messages.yml" && path != "prefix" && !path.startsWith("styles.") ->
                value is String || (value is List<*> && value.all { it is String })
            path == "apply.cost" || fallback is Double ->
                value is Number && value.toDouble().isFinite()
            fallback is Int -> value is Number && value.toDouble() == value.toInt().toDouble()
            fallback is List<*> -> value is List<*> && value.all { it is String }
            else -> fallback == null || fallback.javaClass.isInstance(value)
        }

    private fun validateSettings(yaml: YamlConfiguration, issues: Issues) {
        fun check(path: String, reason: String, valid: (Any) -> Boolean) {
            val value = yaml.get(path) ?: return
            if (!valid(value)) issues.add("config.yml", path, reason)
        }
        fun choices(path: String, values: Collection<String>, trim: Boolean = false) {
            check(path, "Expected a supported option.") { value ->
                value is String && values.any { it.equals(if (trim) value.trim() else value, ignoreCase = true) }
            }
        }
        fun integer(path: String, range: IntRange) {
            check(path, "Expected an integer from ${range.first} to ${range.last}.") { value ->
                value is Number && value.toInt() in range
            }
        }

        scheduleIssue { yaml.get(it) }?.let { issues.add(it.file, it.path, it.reason) }
        for (path in listOf("enable_options", "pause.options")) {
            check(path, "Expected a list of supported subsystem names.") {
                it is List<*> && it.all { option -> SystemGateOption.parse(option as? String) != null }
            }
        }
        choices("data.store.type", listOf("sqlite", "mysql"))
        choices("data.store.sqlite.journal_mode", listOf("DELETE", "TRUNCATE", "PERSIST", "MEMORY", "WAL", "OFF"), trim = true)
        choices("data.store.sqlite.synchronous", listOf("OFF", "NORMAL", "FULL", "EXTRA"), trim = true)
        choices("election.tie_policy", TiePolicy.entries.map { it.name })
        integer("election.term_limits.consecutive", 1..Int.MAX_VALUE)
        check("election.runoff.duration", "Expected an ISO-8601 duration from 1 second to 7 days.") { value ->
            value is String && runCatching { java.time.Duration.parse(value) in java.time.Duration.ofSeconds(1)..java.time.Duration.ofDays(7) }.getOrDefault(false)
        }
        choices("election.mayor_stepdown", MayorStepdownPolicy.entries.map { it.name })
        choices("custom_requests.request_condition", CustomRequestCondition.entries.map { it.name })
        choices("sell_bonus.stack_mode", listOf("MAX", "PRODUCT"), trim = true)
        choices("showcase.mode", ShowcaseMode.entries.map { it.name }, trim = true)
        choices("npc.mayor.provider", listOf("auto", "citizens", "fancynpcs", "disabled"), trim = true)
        choices("hologram.leaderboard.provider", listOf("auto", "decentholograms", "fancyholograms", "disabled"), trim = true)
        for (path in listOf("election.broadcast.mode", "election.broadcast.vote.mode", "election.broadcast.apply.mode", "election.broadcast.runoff.mode")) {
            choices(path, listOf("DISABLED", "NONE", "OFF", "CHAT", "TITLE", "BOTH"))
        }
        check("display_reward.default_mode", "Expected a supported reward mode.") {
            it is String && DisplayRewardMode.parse(it) != null
        }
        check("display_reward.targets.ranks", "Expected a section of reward targets.") { it is ConfigurationSection }
        integer("data.store.mysql.port", 1..65535)
        integer("data.store.mysql.pool_size", 1..Int.MAX_VALUE)
        integer("data.store.sqlite.busy_timeout_ms", 0..60_000)
        integer("term.bonus_term.every_x_terms", 0..Int.MAX_VALUE)
        for (path in listOf("term.perks_per_term", "term.bonus_term.perks_per_bonus_term", "apply.playtime_minutes", "custom_requests.limit_per_term")) {
            integer(path, 0..Int.MAX_VALUE)
        }
        integer("ux.chat_prompt_timeout_seconds", 30..Int.MAX_VALUE)
        for (field in listOf("bio", "title", "description")) {
            integer("ux.chat_prompts.max_length.$field", 1..500)
        }
        check("apply.cost", "Expected a finite non-negative amount.") { it is Number && it.toDouble() >= 0 }
    }

    private fun validateLayouts(gui: LoadedFile, issues: Issues): Map<String, Map<Int, Int>> {
        val raw = gui.yaml.get("layouts") ?: return emptyMap()
        if (raw !is ConfigurationSection) {
            issues.add("gui.yml", "layouts", "Expected a section of menu layouts.")
            return emptyMap()
        }
        val known = gui.defaults.getConfigurationSection("layouts")?.getKeys(false).orEmpty()
        return buildMap {
            for (id in raw.getKeys(false)) {
                val size = layoutSizes[id] ?: 54
                val slots = GuiTexts.parseLayout(raw.get(id), size)
                if (slots == null) {
                    val path = if (id in known) "layouts.$id" else "layouts"
                    issues.add("gui.yml", path, "Expected groups of distinct slot numbers from 0 to ${size - 1}.")
                } else {
                    put(id, slots)
                }
            }
        }
    }

    private data class LoadedFile(val yaml: YamlConfiguration, val defaults: YamlConfiguration)

    private class Issues {
        private val issues = linkedMapOf<Pair<String, String?>, Issue>()
        val values: List<Issue> get() = issues.values.toList()

        fun add(file: String, path: String?, reason: String) {
            if (issues.size < 32) issues.putIfAbsent(file to path, Issue(file, path, reason))
        }
    }

    companion object {
        fun scheduleIssue(get: (String) -> Any?): Issue? {
            val startKey = "term.first_term_start"
            val start = runCatching {
                OffsetDateTime.parse((get(startKey) ?: "9999-12-31T23:59:59-05:00") as String).toInstant().also {
                    it.toEpochMilli()
                    Duration.between(it, java.time.Instant.now()).toMillis()
                }
            }.getOrNull() ?: return Issue("config.yml", startKey, "Expected a supported ISO-8601 date and time with an offset.")
            fun duration(path: String, fallback: String) = runCatching {
                Duration.parse((get(path) ?: fallback) as String).also {
                    require(!it.isNegative && it.toMillis() >= if (path == "term.length") 1 else 0)
                }
            }.getOrNull()
            val reason = "Expected an ISO-8601 duration within the supported range."
            val length = duration("term.length", "P14D") ?: return Issue("config.yml", "term.length", reason)
            val window = duration("term.vote_window", "P3D") ?: return Issue("config.yml", "term.vote_window", reason)
            return try {
                val cycle = if (get("term.election_after_term_end") == true) length.plus(window) else length
                val elapsed = Duration.between(start, java.time.Instant.now()).toMillis()
                if (elapsed / cycle.toMillis() > MAX_CURRENT_TERM) {
                    return Issue("config.yml", "term.length", "The schedule exceeds the supported term count.")
                }
                start.minus(window).toEpochMilli()
                start.plus(cycle).plus(length).toEpochMilli()
                null
            } catch (_: ArithmeticException) {
                Issue("config.yml", "term.length", "The election schedule exceeds the supported date range.")
            }
        }

        private val layoutSizes = buildMap {
            for (id in listOf(
                "admin_apply_ban_duration", "admin_apply_ban_type", "admin_bonus_term", "admin_broadcast_settings",
                "admin_debug", "admin_display_reward_target_remove_confirm", "admin_election_settings",
                "admin_force_elect_confirm", "admin_messaging", "admin_monitoring", "admin_perks",
                "admin_reset_election_confirm", "admin_settings_apply", "admin_settings_chat_prompts",
                "admin_settings_custom_requests", "apply_confirm", "confirm_remove_candidate", "governance_settings",
                "mayor_step_down_confirm", "step_down_confirm", "vote_confirm"
            )) put(id, 27)
            for (id in listOf(
                "admin_display", "admin_settings_enable_options", "admin_settings_general", "admin_settings_pause_options",
                "admin_settings_term", "candidate", "candidate_perks_view", "mayor_profile", "status"
            )) put(id, 36)
            for (id in listOf("admin", "admin_election", "admin_fake_vote_adjust", "admin_settings", "candidate_comparison", "main")) put(id, 45)
        }
    }
}
