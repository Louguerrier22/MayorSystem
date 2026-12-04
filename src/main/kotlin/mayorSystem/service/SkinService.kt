package mayorSystem.service

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import mayorSystem.MayorPlugin
import mayorSystem.ui.Menu
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class SkinService(private val plugin: MayorPlugin) {

    data class SkinRecord(
        val value: String,
        val signature: String?,
        val skinUrl: String?,
        val fetchedAt: Long
    )

    private val gson = Gson()
    private val cacheFile = File(plugin.dataFolder, "skins-cache.json")
    private val cache = ConcurrentHashMap<UUID, SkinRecord>()
    private val inFlight = ConcurrentHashMap.newKeySet<UUID>()
    private val refreshByUuid = ConcurrentHashMap<UUID, MutableSet<RefreshKey>>()
    private val reopenQueued = ConcurrentHashMap.newKeySet<RefreshKey>()

    private val maxAgeMs = Duration.ofDays(7).toMillis()

    private val saveDelayTicks = plugin.config.getInt("skins.cache_save_delay_ticks", 60).coerceAtLeast(1)
    private val saveScheduled = AtomicBoolean(false)
    private val savePending = AtomicBoolean(false)
    private val snapshotLock = Any()
    @Volatile private var closing = false

    data class RefreshKey(val viewer: UUID, val menu: Menu)

    init {
        load()
    }

    fun get(uuid: UUID): SkinRecord? = cache[uuid]

    fun isLikelyBedrockUuid(uuid: UUID): Boolean =
        uuid.mostSignificantBits == 0L && uuid.leastSignificantBits != 0L

    fun isFresh(record: SkinRecord): Boolean =
        System.currentTimeMillis() - record.fetchedAt <= maxAgeMs

    @Suppress("UNUSED_PARAMETER")
    fun request(uuid: UUID, name: String?, viewer: UUID?, menu: Menu?) {
        if (closing) return
        if (cache[uuid]?.let { isFresh(it) } == true) return
        if (viewer != null && menu != null) {
            val key = RefreshKey(viewer, menu)
            refreshByUuid.computeIfAbsent(uuid) { ConcurrentHashMap.newKeySet() }.add(key)
        }
        if (!inFlight.add(uuid)) return

        plugin.scope.launch(Dispatchers.IO) {
            var fetched = false
            try {
                val skin = fetchSkin(uuid) ?: return@launch
                synchronized(snapshotLock) {
                    if (closing) return@launch
                    cache[uuid] = skin
                }
                fetched = true
                if (closing) return@launch
                save()
                scheduleReopen(uuid)
                if (plugin.hasMayorNpc()) {
                    runCatching {
                        plugin.server.scheduler.runTask(plugin, Runnable {
                            if (!plugin.isEnabled || !plugin.isReady()) return@Runnable
                            plugin.mayorNpc.forceUpdateMayor()
                        })
                    }
                }
            } finally {
                if (!fetched) {
                    refreshByUuid.remove(uuid)
                }
                inFlight.remove(uuid)
            }
        }
    }

    private fun scheduleReopen(uuid: UUID) {
        val keys = refreshByUuid.remove(uuid) ?: return
        for (key in keys) {
            if (!reopenQueued.add(key)) continue
            runCatching {
                plugin.server.scheduler.runTaskLater(plugin, Runnable {
                    reopenQueued.remove(key)
                    if (!plugin.isEnabled) return@Runnable
                    plugin.gui.reopenIfViewing(key.viewer, key.menu)
                }, 2L)
            }.onFailure {
                reopenQueued.remove(key)
            }
        }
    }

    fun applyToProfile(profile: Any, uuid: UUID): Boolean {
        val record = cache[uuid] ?: return false
        return applyTextureProperty(profile, record.value, record.signature)
    }

    private fun fetchSkin(uuid: UUID): SkinRecord? {
        val javaSkin = fetchJavaSkin(uuid)
        if (javaSkin != null) return javaSkin
        if (!isLikelyBedrockUuid(uuid)) return null
        return fetchBedrockSkin(uuid)
    }

    private fun fetchJavaSkin(uuid: UUID): SkinRecord? {
        val uuidNoDashes = uuid.toString().replace("-", "")
        val url = URI("https://sessionserver.mojang.com/session/minecraft/profile/$uuidNoDashes?unsigned=false").toURL()
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 4000
            readTimeout = 4000
            requestMethod = "GET"
        }
        return runCatching {
            if (conn.responseCode != 200) {
                consumeError(conn)
                return null
            }
            val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            val obj = JsonParser.parseString(body).asJsonObject
            val props = obj.getAsJsonArray("properties") ?: return null
            for (p in props) {
                val name = p.asJsonObject.get("name")?.asString ?: continue
                if (name != "textures") continue
                val value = p.asJsonObject.get("value")?.asString ?: continue
                val signature = p.asJsonObject.get("signature")?.asString
                return SkinRecord(
                    value = value,
                    signature = signature,
                    skinUrl = decodeSkinUrl(value),
                    fetchedAt = System.currentTimeMillis()
                )
            }
            null
        }.getOrNull().also {
            conn.disconnect()
        }
    }

    private fun fetchBedrockSkin(uuid: UUID): SkinRecord? {
        val xuid = java.lang.Long.toUnsignedString(uuid.leastSignificantBits)
        val url = URI("https://api.geysermc.org/v2/skin/$xuid").toURL()
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 4000
            readTimeout = 4000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "MayorSystem/1")
        }
        return runCatching {
            if (conn.responseCode != 200) {
                consumeError(conn)
                return null
            }
            val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            val obj = JsonParser.parseString(body).asJsonObject
            val value = obj.get("value")?.asString ?: return null
            val signature = obj.get("signature")?.asString
            SkinRecord(
                value = value,
                signature = signature,
                skinUrl = decodeSkinUrl(value),
                fetchedAt = System.currentTimeMillis()
            )
        }.getOrNull().also {
            conn.disconnect()
        }
    }

    private fun consumeError(conn: HttpURLConnection) {
        runCatching {
            conn.errorStream?.use { stream ->
                stream.copyTo(OutputStream.nullOutputStream())
            }
        }
    }

    private fun decodeSkinUrl(value: String): String? {
        return runCatching {
            val decoded = Base64.getDecoder().decode(value)
            val json = String(decoded, StandardCharsets.UTF_8)
            val textures = JsonParser.parseString(json).asJsonObject
                .getAsJsonObject("textures")
                ?: return@runCatching null
            val skin = textures.getAsJsonObject("SKIN") ?: return@runCatching null
            skin.get("url")?.asString?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun load() {
        if (!cacheFile.exists()) return
        val raw = runCatching { cacheFile.readText(StandardCharsets.UTF_8) }.getOrNull() ?: return
        val type = object : TypeToken<Map<String, SkinRecord>>() {}.type
        val parsed: Map<String, SkinRecord> = runCatching<Map<String, SkinRecord>> {
            @Suppress("UNCHECKED_CAST")
            gson.fromJson(raw, type) as Map<String, SkinRecord>
        }.getOrElse { emptyMap() }
        parsed.forEach { (k, v) ->
            runCatching { UUID.fromString(k) }.getOrNull()?.let { cache[it] = v }
        }
    }

    private fun save() {
        scheduleSave()
    }

    fun flush(): Job = plugin.scope.launch(Dispatchers.IO) {
        saveCurrentSnapshot()
    }

    fun closeAndFlush(): Job {
        synchronized(snapshotLock) {
            closing = true
        }
        return flush()
    }

    private fun scheduleSave() {
        if (!saveScheduled.compareAndSet(false, true)) {
            savePending.set(true)
            return
        }
        plugin.server.scheduler.runTaskLaterAsynchronously(plugin, Runnable {
            try {
                saveCurrentSnapshot()
            } finally {
                saveScheduled.set(false)
                if (savePending.getAndSet(false)) {
                    scheduleSave()
                }
            }
        }, saveDelayTicks.toLong())
    }

    private fun saveCurrentSnapshot() = synchronized(snapshotLock) {
        writeSnapshot(gson.toJson(cache.mapKeys { it.key.toString() }))
    }

    private fun writeSnapshot(snapshot: String) {
        val target = cacheFile.toPath()
        val directory = Files.createDirectories(target.parent)
        val tmp = Files.createTempFile(directory, cacheFile.name, ".tmp")
        try {
            Files.writeString(tmp, snapshot, StandardCharsets.UTF_8)
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    private fun applyTextureProperty(profile: Any, value: String, signature: String?): Boolean {
        val propClass = resolvePropertyClass() ?: return false
        val prop = createProperty(propClass, value, signature) ?: return false

        // Try setter/addProperty
        val setter = profile.javaClass.methods.firstOrNull {
            (it.name == "setProperty" || it.name == "addProperty") &&
                it.parameterCount == 1 &&
                it.parameterTypes[0].isAssignableFrom(propClass)
        }
        if (setter != null) {
            return runCatching {
                setter.invoke(profile, prop)
                true
            }.getOrDefault(false)
        }

        // Fallback: getProperties().add(property), then setProperties(copy) for unmodifiable collections.
        val getter = profile.javaClass.methods.firstOrNull { it.name == "getProperties" && it.parameterCount == 0 }
        val props = getter?.invoke(profile)
        if (props is Collection<*>) {
            @Suppress("UNCHECKED_CAST")
            val added = runCatching {
                (props as MutableCollection<Any>).add(prop)
                true
            }.getOrDefault(false)
            if (added) return true

            val copy = ArrayList<Any>(props.size + 1)
            props.filterNotNullTo(copy)
            copy += prop
            val setProperties = profile.javaClass.methods.filter {
                it.name == "setProperties" && it.parameterCount == 1
            }
            for (method in setProperties) {
                if (runCatching { method.invoke(profile, copy); true }.getOrDefault(false)) return true
                if (runCatching { method.invoke(profile, copy.toSet()); true }.getOrDefault(false)) return true
            }
        }

        return false
    }

    private fun resolvePropertyClass(): Class<*>? {
        val candidates = listOf(
            "org.bukkit.profile.PlayerProfileProperty",
            "org.bukkit.profile.PlayerProfile\$Property",
            "com.destroystokyo.paper.profile.ProfileProperty"
        )
        for (name in candidates) {
            runCatching { return Class.forName(name) }.getOrNull()
        }
        return null
    }

    private fun createProperty(propClass: Class<*>, value: String, signature: String?): Any? {
        val name = "textures"
        // Try (String name, String value, String signature)
        val ctor3 = propClass.constructors.firstOrNull { it.parameterCount == 3 }
        if (ctor3 != null) {
            val prop = runCatching { ctor3.newInstance(name, value, signature) }.getOrNull()
            if (prop != null) return prop
        }
        // Try (String name, String value)
        val ctor2 = propClass.constructors.firstOrNull { it.parameterCount == 2 }
        if (ctor2 != null) {
            return runCatching { ctor2.newInstance(name, value) }.getOrNull()
        }
        return null
    }
}

