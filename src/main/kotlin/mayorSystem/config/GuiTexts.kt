package mayorSystem.config

import mayorSystem.MayorPlugin
import org.bukkit.configuration.file.YamlConfiguration
import java.io.File
import java.io.InputStreamReader
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Locale

internal val legacyGuiDefaults = mapOf(
    "menus.main.header.lore.click_view" to "<gray>Click to view:</gray> <white>Status & Timeline</white>",
    "menus.main.header.name" to "<gold>🏛 %title_name% System</gold>",
    "menus.main.vote.lore.pick" to "<gray>Pick a candidate.</gray>",
    "menus.main.apply.name" to "<yellow>📜 Apply</yellow>",
    "menus.main.apply.lore" to "<gray>Run for the next term.</gray>",
    "menus.main.candidate.name" to "<gradient:#ff512f:#dd2476>👑 Candidate</gradient>",
    "menus.main.staff.lore" to "<gray>Staff tools.</gray>",
    "menus.mayor_profile.title" to
        "<gradient:#f7971e:#ffd200>👑 %title_name%</gradient> <gray>• %name%</gray>",
    "menus.mayor_profile.head.name" to
        "<gold>%title_name%</gold> <yellow>%name%</yellow>",
)

class GuiTexts internal constructor(private val plugin: MayorPlugin, prepared: ConfigHolder?) {
    constructor(plugin: MayorPlugin) : this(plugin, null)

    private val file = File(plugin.dataFolder, "gui.yml")
    @Volatile private var holder: ConfigHolder = ConfigHolder(YamlConfiguration(), YamlConfiguration())

    init {
        if (prepared == null) reload() else holder = prepared
    }

    fun reload() {
        if (!file.exists()) {
            plugin.saveResource("gui.yml", false)
        }
        val defaults = runCatching {
            plugin.getResource("gui.yml")?.use { stream ->
                YamlConfiguration.loadConfiguration(InputStreamReader(stream, Charsets.UTF_8))
            }
        }.getOrNull() ?: YamlConfiguration()
        val yaml = readYaml(file) ?: run {
            if (holder.defaults.getKeys(false).isEmpty()) holder = ConfigHolder(YamlConfiguration(), defaults)
            return
        }
        if (ConfigDefaultsSync.syncMissingKeys(file, yaml, defaults, plugin.logger)) {
            plugin.logger.info("Added missing default keys to gui.yml.")
        }
        if (ConfigDefaultsSync.migrateLegacyDefaults(file, yaml, defaults, plugin.logger, legacyGuiDefaults)) {
            plugin.logger.info("Updated obsolete default gui values in gui.yml.")
        }
        holder = ConfigHolder(yaml, defaults, loadLanguages(), readLayouts(yaml))
    }

    private fun readYaml(source: File): YamlConfiguration? = try {
        YamlConfiguration().apply { load(source) }
    } catch (ex: Exception) {
        plugin.logger.warning("Could not read ${source.name} (${ex.javaClass.simpleName}). Check YAML syntax and file access.")
        null
    }

    private fun loadLanguages(): Map<String, YamlConfiguration> {
        val dir = File(plugin.dataFolder, "lang")
        if (!Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) return emptyMap()
        val languages = mutableMapOf<String, YamlConfiguration>()
        dir.listFiles()?.forEach { source ->
            if (!languageFilename.matches(source.name) || !Files.isRegularFile(source.toPath(), LinkOption.NOFOLLOW_LINKS)) return@forEach
            if (source.length() > languageMaxBytes || languages.size >= languageMaxFiles) {
                plugin.logger.warning("Ignoring ${source.name}. GUI translations support up to 128 files of 1 MiB each.")
                return@forEach
            }
            readYaml(source)?.let { languages[source.nameWithoutExtension] = it }
        }
        return languages
    }

    private fun readLayouts(yaml: YamlConfiguration): Map<String, Map<Int, Int>> {
        val layouts = yaml.getConfigurationSection("layouts") ?: return emptyMap()
        return buildMap {
            for (id in layouts.getKeys(false)) {
                val slots = parseLayout(layouts.get(id))
                if (slots == null) {
                    plugin.logger.warning("Ignoring layouts.$id. Use groups of distinct slot numbers from 0 to 53.")
                } else if (slots.isNotEmpty()) put(id, slots)
            }
        }
    }

    internal fun layout(id: String, size: Int): Map<Int, Int> {
        val current = holder
        val slots = current.layouts[id] ?: return emptyMap()
        if (slots.keys.all { it < size }) return slots
        if (current.warned.add(id)) plugin.logger.warning("Ignoring layouts.$id. This menu has slots 0 to ${size - 1}.")
        return emptyMap()
    }

    fun get(key: String, placeholders: Map<String, String> = emptyMap()): String =
        get(key, placeholders, Locale.ROOT)

    internal fun get(key: String, placeholders: Map<String, String>, locale: Locale): String {
        val current = holder
        val raw = current.translation(key, locale, list = false) as? String
            ?: current.yaml.getString(key) ?: current.defaults.getString(key) ?: key
        return format(raw, placeholders)
    }

    fun getList(key: String, placeholders: Map<String, String> = emptyMap()): List<String> =
        getList(key, placeholders, Locale.ROOT)

    internal fun getList(key: String, placeholders: Map<String, String>, locale: Locale): List<String> {
        val current = holder
        val raw = current.translation(key, locale, list = true) ?: current.yaml.get(key) ?: current.defaults.get(key)
        return when (raw) {
            is List<*> -> raw.filterIsInstance<String>().map { format(it, placeholders) }
            is String -> listOf(format(raw, placeholders))
            else -> emptyList()
        }
    }

    private fun format(text: String, placeholders: Map<String, String>): String {
        var out = plugin.settings.applyTitleTokens(text)
        placeholders.forEach { (k, v) ->
            out = out.replace("%$k%", v)
        }
        return out
    }

    internal data class ConfigHolder(
        val yaml: YamlConfiguration,
        val defaults: YamlConfiguration,
        val languages: Map<String, YamlConfiguration> = emptyMap(),
        val layouts: Map<String, Map<Int, Int>> = emptyMap()
    ) {
        val warned = mutableSetOf<String>()

        fun translation(key: String, locale: Locale, list: Boolean): Any? {
            if (languages.isEmpty() || locale.language.isEmpty()) return null
            fun read(config: YamlConfiguration?): Any? = config?.get(key)?.takeIf { value ->
                value is String || (list && value is List<*> && value.all { it is String })
            }
            val exact = locale.toLanguageTag().lowercase(Locale.ROOT).replace('-', '_')
            return read(languages[exact]) ?: read(languages[locale.language])
        }
    }

    internal companion object {
        val languageFilename = Regex("[a-z]{2,3}(_[a-z0-9]{2,8})*\\.yml")
        const val languageMaxBytes = 1024 * 1024
        const val languageMaxFiles = 128

        fun parseLayout(value: Any?, size: Int = 54): Map<Int, Int>? {
            if (value !is List<*> || value.size > size / 2) return null
            val slots = mutableMapOf<Int, Int>()
            for (group in value) {
                if (group !is List<*> || group.size !in 2..size) return null
                for (index in group.indices) {
                    val from = group[index] as? Int ?: return null
                    val to = group[(index + 1) % group.size] as? Int ?: return null
                    if (from !in 0 until size || slots.put(from, to) != null) return null
                }
            }
            return slots
        }
    }
}
