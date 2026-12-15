package mayorSystem.config

import mayorSystem.MayorPlugin
import org.bukkit.configuration.file.YamlConfiguration
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Locale
import java.util.logging.Level

class GuiTexts(private val plugin: MayorPlugin) {
    private val file = File(plugin.dataFolder, "gui.yml")
    @Volatile private var holder: ConfigHolder = ConfigHolder(YamlConfiguration(), YamlConfiguration())

    init {
        reload()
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
        if (migrateLegacyDefaults(yaml, defaults)) {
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
        val filename = Regex("[a-z]{2,3}(_[a-z0-9]{2,8})*\\.yml")
        val languages = mutableMapOf<String, YamlConfiguration>()
        dir.listFiles()?.forEach { source ->
            if (!filename.matches(source.name) || !Files.isRegularFile(source.toPath(), LinkOption.NOFOLLOW_LINKS)) return@forEach
            if (source.length() > 1024 * 1024 || languages.size >= 128) {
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

    private fun parseLayout(value: Any?): Map<Int, Int>? {
        if (value !is List<*> || value.size > 27) return null
        val slots = mutableMapOf<Int, Int>()
        for (group in value) {
            if (group !is List<*> || group.size !in 2..54) return null
            for (index in group.indices) {
                val from = group[index] as? Int ?: return null
                val to = group[(index + 1) % group.size] as? Int ?: return null
                if (from !in 0..53 || slots.put(from, to) != null) return null
            }
        }
        return slots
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

    private fun migrateLegacyDefaults(yaml: YamlConfiguration, defaults: YamlConfiguration): Boolean {
        var changed = false

        changed = replaceLegacyDefault(
            yaml,
            defaults,
            path = "menus.mayor_profile.title",
            legacyValues = setOf(
                "<gradient:#f7971e:#ffd200>👑 %title_name%</gradient> <gray>• %name%</gray>"
            )
        ) || changed

        changed = replaceLegacyDefault(
            yaml,
            defaults,
            path = "menus.mayor_profile.head.name",
            legacyValues = setOf(
                "<gold>%title_name%</gold> <yellow>%name%</yellow>"
            )
        ) || changed

        if (changed) {
            try {
                yaml.save(file)
            } catch (ex: IOException) {
                plugin.logger.log(Level.SEVERE, "Failed to save migrated gui defaults to ${file.absolutePath}.", ex)
                return false
            }
        }
        return changed
    }

    private fun replaceLegacyDefault(
        yaml: YamlConfiguration,
        defaults: YamlConfiguration,
        path: String,
        legacyValues: Set<String>
    ): Boolean {
        val current = yaml.getString(path) ?: return false
        val replacement = defaults.getString(path) ?: return false
        if (current !in legacyValues) return false
        if (current == replacement) return false
        yaml.set(path, replacement)
        return true
    }

    private data class ConfigHolder(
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
}
