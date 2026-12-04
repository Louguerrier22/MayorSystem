package mayorSystem.npc.provider

import mayorSystem.MayorPlugin
import mayorSystem.npc.MayorNpcDisplayNames
import mayorSystem.npc.MayorNpcIdentity
import mayorSystem.showcase.ShowcaseMode
import mayorSystem.showcase.ShowcaseTarget
import mayorSystem.util.loggedTask
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.EventException
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.configuration.ConfigurationSection
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.EventExecutor
import java.io.File
import java.lang.reflect.Method
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.function.Consumer
import kotlin.math.roundToLong

class FancyNpcsMayorNpcProvider : MayorNpcProvider, Listener {

    override val id: String = "fancynpcs"

    private lateinit var plugin: MayorPlugin
    private var npcName: String = "mayorsystem_mayor_npc"
    private var lastIdentityRefreshKey: String? = null
    private var lastSkinRefreshKey: String? = null
    private var lastAppliedLocationKey: String? = null

    // Some FancyNpcs versions don't fully refresh the client render after skin/profile updates.
    // We schedule a best-effort viewer refresh after changing the mayor identity so the NPC doesn't
    // appear as a villager until a chunk reload.
    private var hardRefreshTaskId: Int = -1
    private var hardRefreshKey: String? = null

    // FancyNpcs loads NPCs a bit after boot. Registering too early can fail.
    // The official docs recommend waiting ~10 seconds OR reacting to NpcsLoadedEvent.
    // We follow the docs by waiting for NpcsLoadedEvent, with a 10s fallback delay.
    private var npcsLoaded: Boolean = false
    private var loadedFallbackTaskId: Int = -1
    private var loadedListener: Listener? = null
    private val pending = ConcurrentLinkedQueue<() -> Unit>()
    private val mini = MiniMessage.miniMessage()

    override fun isAvailable(plugin: MayorPlugin): Boolean {
        val p = plugin.server.pluginManager.getPlugin("FancyNpcs") ?: plugin.server.pluginManager.getPlugin("FancyNPCs")
        if (p == null || !p.isEnabled) return false
        return runCatching { Class.forName("de.oliver.fancynpcs.api.FancyNpcsPlugin"); true }.getOrDefault(false)
    }

    override fun onEnable(plugin: MayorPlugin) {
        this.plugin = plugin
        npcName = plugin.config.getString("npc.mayor.fancynpcs.npc_name") ?: npcName
        lastIdentityRefreshKey = null
        lastSkinRefreshKey = null
        lastAppliedLocationKey = null
        pending.clear()
        plugin.config.set("npc.mayor.fancynpcs.npc_name", npcName)
        plugin.saveConfig()

        // Ensure the NPC becomes visible for players joining AFTER server start.
        // Some FancyNpcs versions do not auto-spawn packet NPCs for late joiners unless explicitly re-sent.
        plugin.server.pluginManager.registerEvents(this, plugin)

        registerLoadedEvent()

        if (!plugin.config.getBoolean("npc.mayor.enabled", false)) {
            runWhenLoaded { removeOwnedNpc() }
        }
    }

    override fun onDisable() {
        cancelLoadedFallback()
        cancelHardRefreshTask()
        runCatching { HandlerList.unregisterAll(this) }
        loadedListener?.let { runCatching { HandlerList.unregisterAll(it) } }
        loadedListener = null
        npcsLoaded = false
        lastIdentityRefreshKey = null
        lastSkinRefreshKey = null
        lastAppliedLocationKey = null
        pending.clear()
    }

    @EventHandler
    fun onJoin(e: PlayerJoinEvent) {
        // Only relevant if the Mayor NPC is enabled.
        if (!plugin.config.getBoolean("npc.mayor.enabled", false)) return
        if (!shouldShowNpcForJoin()) return

        // Delay slightly so the client has completed initial chunk/world sync.
        plugin.server.scheduler.runTaskLater(plugin, Runnable {
            runWhenLoaded {
                if (!shouldShowNpcForJoin()) return@runWhenLoaded
                val npc = getNpc() ?: return@runWhenLoaded

                // Best-effort: spawn this NPC to the joining player (if such a method exists).
                val spawnedToPlayer = tryInvoke1(npc, listOf("spawnForPlayer", "showForPlayer", "spawn", "show"), e.player)
                if (!spawnedToPlayer) {
                    val updated = tryInvoke0(npc, listOf("updateForAll", "refreshForAll"))
                    if (!updated) {
                        // Fallback: show/spawn for all without first despawning existing viewers.
                        tryInvoke0(npc, listOf("showForAll", "spawnForAll"))
                    }
                }

                // Re-apply/update the current mayor identity now that we have an active viewer.
                // This fixes cases where skin/profile updates were sent during startup when no players were online.
                plugin.mayorNpc.forceUpdateMayor()

                // Joining players should only need the current NPC data pushed to them.
                // Hard remove/spawn is reserved for actual skin/profile changes in updateMayor().
                val updatedForPlayer = tryInvoke1(npc, listOf("update", "refreshForPlayer", "updateForPlayer"), e.player)
                if (!updatedForPlayer) {
                    tryInvoke0(npc, listOf("updateForAll", "refreshForAll"))
                }
            }
        }, 20L)
    }

    private fun shouldShowNpcForJoin(): Boolean {
        if (!plugin.hasShowcase()) return true
        if (plugin.showcase.mode() != ShowcaseMode.SWITCHING) return true
        return plugin.showcase.activeTarget() == ShowcaseTarget.NPC
    }

    override fun spawnOrMove(loc: Location, actorName: String?) {
        runWhenLoaded {
            val npc = getNpc()
            if (npc != null) {
                disablePersistence(npc)
                val locationKey = loc.stableLocationKey()
                val locationChanged = locationKey != lastAppliedLocationKey
                var data: Any? = null
                if (locationChanged) {
                    val moved = runCatching {
                        val npcData = npc.javaClass.methods.firstOrNull { it.name == "getData" && it.parameterCount == 0 }
                            ?.invoke(npc)
                            ?: return@runCatching false
                        data = npcData
                        npcData.javaClass.methods.firstOrNull { it.name == "setLocation" && it.parameterCount == 1 }
                            ?.invoke(npcData, loc)
                            ?: return@runCatching false
                        true
                    }.getOrDefault(false)
                    if (moved) {
                        lastAppliedLocationKey = locationKey
                    }
                }

                // Existing/restored FancyNpcs instances may not retain callbacks from this plugin.
                val resolvedData = data ?: runCatching {
                    npc.javaClass.methods.firstOrNull { it.name == "getData" && it.parameterCount == 0 }?.invoke(npc)
                }.getOrNull()
                if (resolvedData != null && !applyClickHandler(resolvedData)) {
                    plugin.logger.warning("FancyNpcs Mayor NPC click handler could not be attached; NPC interaction may not open menus.")
                }

                // Docs: modify data then updateForAll(); only hard-respawn if no soft update method exists.
                val updated = tryInvoke0(npc, listOf("updateForAll", "refreshForAll"))
                if (locationChanged && !updated) {
                    val respawned = tryInvoke0(npc, listOf("respawnForAll"))
                    if (!respawned) {
                        val removed = tryInvoke0(npc, listOf("removeForAll", "despawnForAll", "hideForAll"))
                        val spawned = tryInvoke0(npc, listOf("spawnForAll", "showForAll"))
                        if (removed || spawned) {
                            lastAppliedLocationKey = locationKey
                        }
                    }
                }
                // Ensure the NPC immediately reflects the current mayor after a spawn/move.
                plugin.mayorNpc.forceUpdateMayor()
                return@runWhenLoaded
            }

            val manager = npcManager() ?: return@runWhenLoaded
            if (lookupNpc(manager, "getNpc", npcName) != null) {
                plugin.logger.warning("[MayorNPC] FancyNpcs already has an NPC named '$npcName' that MayorSystem does not own.")
                return@runWhenLoaded
            }

            val created = createNpc(loc, actorName) ?: return@runWhenLoaded
            registerAndSpawn(created)
            lastAppliedLocationKey = loc.stableLocationKey()
            // Ensure the NPC immediately reflects the current mayor after a spawn.
            plugin.mayorNpc.forceUpdateMayor()
        }
    }

    override fun remove() {
        runWhenLoaded {
            removeOwnedNpc()
            lastSkinRefreshKey = null
            lastAppliedLocationKey = null
            lastIdentityRefreshKey = null
        }
    }

    override fun updateMayor(identity: MayorNpcIdentity?) {
        // FancyNpcs may not be loaded yet when we receive updates (especially right after startup).
        // Queue the update so we don't get stuck showing "No mayor" until a manual refresh.
        runWhenLoaded {
            val npc = getNpc()
            if (npc == null) {
                // If the NPC isn't created yet but is enabled, attempt to spawn at the stored location.
                if (plugin.config.getBoolean("npc.mayor.enabled", false)) {
                    val loc = readLocationFromConfig()
                    if (loc != null) spawnOrMove(loc, actorName = null)
                }
                return@runWhenLoaded
            }
            runCatching {
                val data = npc.javaClass.methods.firstOrNull { it.name == "getData" && it.parameterCount == 0 }?.invoke(npc) ?: return@runCatching

                val fallbackSkin = plugin.config.getString("npc.mayor.default_skin")?.takeIf { it.isNotBlank() } ?: "Steve"
                val refreshKey: String
                val skinRefreshKey: String

                if (identity == null) {
                    // Default appearance when there is no elected mayor.
                    data.javaClass.methods.firstOrNull { it.name == "setSkin" && it.parameterCount == 1 }?.invoke(data, fallbackSkin)
                        ?: data.javaClass.methods.firstOrNull { it.name == "setSkin" && it.parameterCount == 2 }?.let { m ->
                            m.invoke(data, fallbackSkin, null)
                        }

                    val noMayor = npcNoMayorMini()
                    data.javaClass.methods.firstOrNull { it.name == "setDisplayName" && it.parameterCount == 1 }
                        ?.invoke(data, noMayor)
                    refreshKey = listOf("__no_mayor__", fallbackSkin, noMayor).joinToString("|")
                    skinRefreshKey = listOf("__no_mayor__", fallbackSkin).joinToString("|")
                } else {
                    val skinKey = resolveSkinKey(identity, fallbackSkin)
                    val directApplied = applySkinTextureData(data, identity, skinKey)
                    if (!directApplied) {
                        data.javaClass.methods.firstOrNull { it.name == "setSkin" && it.parameterCount == 1 }?.invoke(data, skinKey)
                            ?: data.javaClass.methods.firstOrNull { it.name == "setSkin" && it.parameterCount == 2 }?.let { m ->
                                // variant version: call with AUTO by passing null (best-effort)
                                m.invoke(data, skinKey, null)
                            }
                    }

                    val display = MayorNpcDisplayNames.mini(identity, mini)
                    data.javaClass.methods.firstOrNull { it.name == "setDisplayName" && it.parameterCount == 1 }?.invoke(data, display)
                    refreshKey = listOf(
                        identity.uuid.toString(),
                        skinKey,
                        identity.skinTextureValue?.hashCode()?.toString().orEmpty(),
                        identity.skinTextureSignature?.hashCode()?.toString().orEmpty(),
                        identity.skinTextureUrl.orEmpty(),
                        display
                    ).joinToString("|")
                    skinRefreshKey = listOf(
                        identity.uuid.toString(),
                        skinKey,
                        identity.skinTextureValue?.hashCode()?.toString().orEmpty(),
                        identity.skinTextureSignature?.hashCode()?.toString().orEmpty(),
                        identity.skinTextureUrl.orEmpty()
                    ).joinToString("|")
                }

                npc.javaClass.methods.firstOrNull { it.name == "updateForAll" && it.parameterCount == 0 }?.invoke(npc)
                val shouldRefreshViewers = refreshKey != lastIdentityRefreshKey
                val shouldRespawnViewers = skinRefreshKey != lastSkinRefreshKey
                lastIdentityRefreshKey = refreshKey
                lastSkinRefreshKey = skinRefreshKey
                if (shouldRefreshViewers || shouldRespawnViewers) {
                    scheduleViewerRefresh(npc, refreshKey, requiresRespawn = shouldRespawnViewers)
                }
            }
        }
    }


    private fun scheduleViewerRefresh(npc: Any, refreshKey: String, requiresRespawn: Boolean) {
        val key = "$refreshKey|respawn=$requiresRespawn"
        if (hardRefreshTaskId != -1 && hardRefreshKey == key) return

        if (hardRefreshTaskId != -1) {
            runCatching { plugin.server.scheduler.cancelTask(hardRefreshTaskId) }
            hardRefreshTaskId = -1
        }
        hardRefreshKey = key

        // Delay a bit so any async skin/profile fetch in FancyNpcs has time to complete.
        hardRefreshTaskId = plugin.server.scheduler.scheduleSyncDelayedTask(plugin, plugin.loggedTask("fancynpcs viewer refresh") {
            hardRefreshTaskId = -1

            // 1) Soft refresh variants from the documented data-update path.
            tryInvoke0(npc, listOf("updateForAll", "refreshForAll"))
            if (!requiresRespawn) return@loggedTask

            // 2) Skin/profile changes need a real client re-send on FancyNpcs 2.8.x.
            // Use a respawn method if available; otherwise fall back to the documented remove/spawn pair.
            val respawned = tryInvoke0(npc, listOf("respawnForAll"))
            if (respawned) return@loggedTask

            val removed = tryInvoke0(npc, listOf("removeForAll", "despawnForAll", "hideForAll"))
            val spawned = tryInvoke0(npc, listOf("spawnForAll", "showForAll"))
            if (removed || spawned) {
                tryInvoke0(npc, listOf("updateForAll"))
            }
        }, 20L)
    }

    private fun tryInvoke0(target: Any, names: List<String>): Boolean {
        for (name in names) {
            val m = target.javaClass.methods.firstOrNull { it.name == name && it.parameterCount == 0 } ?: continue
            val ok = runCatching { m.invoke(target); true }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    private fun cancelHardRefreshTask() {
        if (hardRefreshTaskId != -1) {
            runCatching { plugin.server.scheduler.cancelTask(hardRefreshTaskId) }
            hardRefreshTaskId = -1
            hardRefreshKey = null
        }
    }


    override fun isMayorNpc(entity: Entity): Boolean {
        // FancyNpcs are packet-based; Bukkit will not give us a real entity to match.
        return false
    }

    override fun restoreFromConfig() {
        val enabled = plugin.config.getBoolean("npc.mayor.enabled", false)
        if (!enabled) return
        val loc = readLocationFromConfig() ?: return
        spawnOrMove(loc, actorName = null)
    }

    private fun runWhenLoaded(task: () -> Unit) {
        if (!Bukkit.isPrimaryThread()) {
            plugin.server.scheduler.runTask(plugin, plugin.loggedTask("fancynpcs queue loaded callback") {
                runWhenLoaded(task)
            })
            return
        }
        // Follow FancyNpcs guidance:
        // - wait for NpcsLoadedEvent OR
        // - wait ~10 seconds before registering NPCs
        if (npcsLoaded) {
            plugin.server.scheduler.runTask(plugin, plugin.loggedTask("fancynpcs loaded callback") { task() })
            return
        }

        pending.add(task)

        scheduleLoadedFallback()
    }

    private fun scheduleLoadedFallback() {
        if (loadedFallbackTaskId != -1) return
        loadedFallbackTaskId = plugin.server.scheduler.scheduleSyncDelayedTask(plugin, plugin.loggedTask("fancynpcs loaded fallback") {
            loadedFallbackTaskId = -1
            markLoaded()
        }, 200L)
    }

    private fun cancelLoadedFallback() {
        if (loadedFallbackTaskId != -1) {
            runCatching { plugin.server.scheduler.cancelTask(loadedFallbackTaskId) }
            loadedFallbackTaskId = -1
        }
    }

    private fun markLoaded() {
        if (!Bukkit.isPrimaryThread()) {
            plugin.server.scheduler.runTask(plugin, plugin.loggedTask("fancynpcs mark loaded") {
                markLoaded()
            })
            return
        }
        if (npcsLoaded) return
        npcsLoaded = true
        cancelLoadedFallback()
        val tasks = mutableListOf<() -> Unit>()
        while (true) {
            tasks += pending.poll() ?: break
        }
        tasks.forEach { it() }
    }

    private fun registerLoadedEvent() {
        if (loadedListener != null) return
        val eventClass = runCatching {
            @Suppress("UNCHECKED_CAST")
            Class.forName("de.oliver.fancynpcs.api.events.NpcsLoadedEvent") as Class<out Event>
        }.getOrNull() ?: return

        val listener = object : Listener {}
        val executor = EventExecutor { _, _ ->
            plugin.server.scheduler.runTask(plugin, plugin.loggedTask("fancynpcs loaded event") { markLoaded() })
        }

        try {
            plugin.server.pluginManager.registerEvent(eventClass, listener, EventPriority.NORMAL, executor, plugin, true)
            loadedListener = listener
        } catch (_: EventException) {
            // Ignore; fallback delay will still apply.
        } catch (_: Throwable) {
            // Ignore; fallback delay will still apply.
        }
    }

    private fun tryInvoke1(target: Any, names: List<String>, arg: Any): Boolean {
        val argClass = arg.javaClass
        for (name in names) {
            val methods = target.javaClass.methods.filter { it.name == name && it.parameterCount == 1 }
            if (methods.isEmpty()) continue
            for (m in methods) {
                val param = m.parameterTypes[0]
                if (!paramAccepts(param, argClass)) continue
                val ok = runCatching { m.invoke(target, coerceArg(param, arg)); true }.getOrDefault(false)
                if (ok) return true
            }
        }
        return false
    }

    private fun readLocationFromConfig(): Location? {
        val worldName = plugin.config.getString("npc.mayor.world") ?: return null
        val world = Bukkit.getWorld(worldName) ?: return null
        val x = plugin.config.getDouble("npc.mayor.x")
        val y = plugin.config.getDouble("npc.mayor.y")
        val z = plugin.config.getDouble("npc.mayor.z")
        val yaw = plugin.config.getDouble("npc.mayor.yaw").toFloat()
        val pitch = plugin.config.getDouble("npc.mayor.pitch").toFloat()
        return Location(world, x, y, z, yaw, pitch)
    }

    private fun fancyPlugin(): Any? {
        val cls = Class.forName("de.oliver.fancynpcs.api.FancyNpcsPlugin")
        return cls.methods.firstOrNull { it.name == "get" && it.parameterCount == 0 }?.invoke(null)
    }

    private fun npcManager(): Any? {
        val p = fancyPlugin() ?: return null
        return p.javaClass.methods.firstOrNull { it.name == "getNpcManager" && it.parameterCount == 0 }?.invoke(p)
    }

    private fun getNpc(): Any? = npcManager()?.let(::findOwnedNpc)

    private fun findOwnedNpc(manager: Any): Any? {
        val storedId = plugin.config.getString("npc.mayor.fancynpcs.npc_id")
            ?.takeIf { it.isNotBlank() } ?: return null
        val npc = lookupNpc(manager, "getNpcById", storedId)
            ?: lookupNpc(manager, "getNpc", npcName)
            ?: return null
        val (id, name) = readNpcIdentity(npc) ?: return null
        return npc.takeIf { id == storedId && name == npcName }
    }

    private fun lookupNpc(manager: Any, methodName: String, key: String): Any? {
        val method = manager.javaClass.methods.firstOrNull {
            it.name == methodName && it.parameterCount == 1 && it.parameterTypes[0] == String::class.java
        } ?: return null
        val result = runCatching { method.invoke(manager, key) }.getOrNull() ?: return null
        return unwrapOptional(result)
    }

    private fun paramAccepts(param: Class<*>, arg: Class<*>): Boolean {
        if (param.isAssignableFrom(arg)) return true

        // Handle primitive parameters (int/long/etc.) when we have boxed args.
        if (!param.isPrimitive) return false
        val boxed = when (param) {
            Int::class.javaPrimitiveType -> Int::class.javaObjectType
            Long::class.javaPrimitiveType -> Long::class.javaObjectType
            Double::class.javaPrimitiveType -> Double::class.javaObjectType
            Float::class.javaPrimitiveType -> Float::class.javaObjectType
            Boolean::class.javaPrimitiveType -> Boolean::class.javaObjectType
            Byte::class.javaPrimitiveType -> Byte::class.javaObjectType
            Short::class.javaPrimitiveType -> Short::class.javaObjectType
            Char::class.javaPrimitiveType -> Char::class.javaObjectType
            else -> null
        } ?: return false

        return boxed.isAssignableFrom(arg)
    }

    private fun coerceArg(param: Class<*>, arg: Any): Any {
        // If the method expects a primitive, make sure we pass the correct boxed type.
        if (!param.isPrimitive) return arg
        return when (param) {
            java.lang.Integer.TYPE -> (arg as Number).toInt()
            java.lang.Long.TYPE -> (arg as Number).toLong()
            java.lang.Double.TYPE -> (arg as Number).toDouble()
            java.lang.Float.TYPE -> (arg as Number).toFloat()
            java.lang.Boolean.TYPE -> arg as Boolean
            java.lang.Byte.TYPE -> (arg as Number).toByte()
            java.lang.Short.TYPE -> (arg as Number).toShort()
            java.lang.Character.TYPE -> when (arg) {
                is Char -> arg
                is Number -> arg.toInt().toChar()
                is String -> arg.firstOrNull() ?: '\u0000'
                else -> arg
            }
            else -> arg
        }
    }

    private fun Location.stableLocationKey(): String =
        listOf(
            world?.name.orEmpty(),
            x.scaled(),
            y.scaled(),
            z.scaled(),
            yaw.toDouble().scaled(),
            pitch.toDouble().scaled()
        ).joinToString("|")

    private fun Double.scaled(): Long = (this * 1000.0).roundToLong()

    private fun unwrapOptional(value: Any?): Any? {
        if (value == null) return null
        // Avoid linking Optional directly; use reflection so this stays shading-safe.
        if (value.javaClass.name != "java.util.Optional") return value
        return runCatching {
            val isPresent = value.javaClass.methods.firstOrNull { it.name == "isPresent" && it.parameterCount == 0 }?.invoke(value) as? Boolean
            if (isPresent != true) return@runCatching null
            value.javaClass.methods.firstOrNull { it.name == "get" && it.parameterCount == 0 }?.invoke(value)
        }.getOrNull()
    }

    private fun createNpc(loc: Location, actorName: String?): Any? {
        val creator = actorName?.let { Bukkit.getPlayerExact(it)?.uniqueId }
            ?: run {
                val stored = plugin.config.getString("npc.mayor.creator_uuid")
                    ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                if (stored != null) stored else UUID.nameUUIDFromBytes("mayorsystem-npc".toByteArray())
            }

        if (!plugin.config.contains("npc.mayor.creator_uuid")) {
            plugin.config.set("npc.mayor.creator_uuid", creator.toString())
            plugin.saveConfig()
        }

        val dataCls = Class.forName("de.oliver.fancynpcs.api.NpcData")
        val ctor = dataCls.constructors.firstOrNull { it.parameterCount == 3 } ?: return null
        val data = ctor.newInstance(npcName, creator, loc)

        // Basic defaults: no tablist, turn to player, click opens mayor card.
        runCatching {
            dataCls.methods.firstOrNull { it.name == "setShowInTab" && it.parameterCount == 1 }?.invoke(data, false)
            dataCls.methods.firstOrNull { it.name == "setTurnToPlayer" && it.parameterCount == 1 }?.invoke(data, true)
            dataCls.methods.firstOrNull { it.name == "setTurnToPlayerDistance" && it.parameterCount == 1 }?.invoke(data, 8)
            dataCls.methods.firstOrNull { it.name == "setCollidable" && it.parameterCount == 1 }?.invoke(data, false)
            dataCls.methods.firstOrNull { it.name == "setInteractionCooldown" && it.parameterCount == 1 }?.invoke(data, 0.5f)

            // Best-effort: ensure this NPC is a PLAYER-type NPC (API varies by FancyNpcs version).
            runCatching {
                val typeMethod = dataCls.methods.firstOrNull {
                    it.parameterCount == 1 && it.name in setOf("setNpcType", "setType", "setNpcType", "setEntityKind")
                }
                if (typeMethod != null) {
                    val param = typeMethod.parameterTypes[0]
                    if (param.isEnum) {
                        val playerConst = param.enumConstants.firstOrNull { (it as Enum<*>).name.equals("PLAYER", ignoreCase = true) }
                        if (playerConst != null) typeMethod.invoke(data, playerConst)
                    }
                }
            }

            // Default display / skin (will be updated by updateMayor tick)
            dataCls.methods.firstOrNull { it.name == "setDisplayName" && it.parameterCount == 1 }
                ?.invoke(data, npcTitleMini())
            val fallbackSkin = plugin.config.getString("npc.mayor.default_skin")?.takeIf { it.isNotBlank() } ?: "Steve"
            dataCls.methods.firstOrNull { it.name == "setSkin" && it.parameterCount == 1 }?.invoke(data, fallbackSkin)

            if (!applyClickHandler(data)) {
                plugin.logger.warning("FancyNpcs Mayor NPC click handler could not be attached; NPC interaction may not open menus.")
            }
        }

        // Build NPC from adapter
        val fancy = fancyPlugin() ?: return null
        val adapter = fancy.javaClass.methods.firstOrNull { it.name == "getNpcAdapter" && it.parameterCount == 0 }?.invoke(fancy) ?: return null

        // FancyNpcs returns a lambda-backed Function in some versions.
        // Invoking the "apply" method via reflection on the lambda class can throw IllegalAccessException
        // because the lambda class itself is not public. Prefer calling through the public Function interface.
        val npc = runCatching {
            @Suppress("UNCHECKED_CAST")
            (adapter as? java.util.function.Function<Any?, Any?>)?.apply(data)
        }.getOrNull() ?: runCatching {
            val apply = java.util.function.Function::class.java.getMethod("apply", Any::class.java)
            apply.invoke(adapter, data)
        }.getOrNull() ?: return null

        // Do not persist in FancyNpcs files; we re-create from our config.
        runCatching {
            npc.javaClass.methods.firstOrNull { it.name == "setSaveToFile" && it.parameterCount == 1 }?.invoke(npc, false)
        }

        return npc
    }

    private fun registerAndSpawn(npc: Any) {
        runCatching {
            val manager = npcManager() ?: return@runCatching
            // Pick the overload that matches the NPC instance type.
            disablePersistence(npc)
            val register = findSingleArgMethod(manager.javaClass, "registerNpc", npc) ?: return@runCatching
            register.invoke(manager, npc)

            // Store ids (best-effort) to support FancyNpcs versions that only provide UUID/Int/etc lookup.
            rememberNpcLookupKeys(npc)

            npc.javaClass.methods.firstOrNull { it.name == "create" && it.parameterCount == 0 }?.invoke(npc)
            npc.javaClass.methods.firstOrNull { it.name == "spawnForAll" && it.parameterCount == 0 }?.invoke(npc)
        }
    }

    private fun applyClickHandler(data: Any): Boolean {
        val onClick = Consumer<Player> { p -> plugin.mayorNpc.openMayorCard(p) }
        val method = data.javaClass.methods.firstOrNull { method ->
            method.name == "setOnClick" &&
                method.parameterCount == 1 &&
                method.parameterTypes[0].isAssignableFrom(Consumer::class.java)
        } ?: data.javaClass.methods.firstOrNull { method ->
            method.name == "setOnClick" && method.parameterCount == 1
        } ?: return false
        return runCatching {
            method.invoke(data, onClick)
            true
        }.getOrDefault(false)
    }

    private fun removeOwnedNpc() {
        val manager = npcManager() ?: return
        val npc = findOwnedNpc(manager) ?: return
        val remove = findSingleArgMethod(manager.javaClass, "removeNpc", npc) ?: return
        runCatching {
            if (remove.invoke(manager, npc) == false) return
            tryInvoke0(npc, listOf("removeForAll", "despawnForAll", "hideForAll"))
            clearStoredNpcIdentity()
        }.onFailure { plugin.logger.warning("[MayorNPC] FancyNpcs could not remove the owned mayor NPC: ${it.message}") }
    }

    private fun clearStoredNpcIdentity() {
        plugin.config.set("npc.mayor.fancynpcs.npc_id", null)
        plugin.config.set("npc.mayor.fancynpcs.npc_name", npcName)
        plugin.saveConfig()
    }
    private fun disablePersistence(npc: Any) {
        runCatching {
            npc.javaClass.methods.firstOrNull { it.name == "setSaveToFile" && it.parameterCount == 1 }
                ?.invoke(npc, false)
        }
    }

    private fun rememberNpcLookupKeys(npc: Any) {
        val (id, _) = readNpcIdentity(npc) ?: return
        plugin.config.set("npc.mayor.fancynpcs.npc_id", id)
        plugin.saveConfig()
    }

    private fun readNpcIdentity(npc: Any): Pair<String, String>? = runCatching {
        val data = npc.javaClass.getMethod("getData").invoke(npc) ?: return null
        val id = data.javaClass.getMethod("getId").invoke(data)?.toString()?.takeIf { it.isNotBlank() } ?: return null
        val name = data.javaClass.getMethod("getName").invoke(data) as? String ?: return null
        id to name
    }.getOrNull()

    private fun findSingleArgMethod(owner: Class<*>, name: String, arg: Any): Method? {
        val argClass = arg.javaClass
        return owner.methods
            .asSequence()
            .filter { it.name == name && it.parameterCount == 1 }
            .firstOrNull { paramAccepts(it.parameterTypes[0], argClass) }
    }

    private fun applySkinTextureData(data: Any, identity: MayorNpcIdentity, skinKey: String): Boolean {
        val textureValue = identity.skinTextureValue?.trim()?.takeIf { it.isNotBlank() } ?: return false
        val skinDataClass = runCatching { Class.forName("de.oliver.fancynpcs.api.skins.SkinData") }.getOrNull() ?: return false
        val variantClass = runCatching { Class.forName("de.oliver.fancynpcs.api.skins.SkinData\$SkinVariant") }.getOrNull()
            ?: return false
        val autoVariant = variantClass.enumConstants
            ?.firstOrNull { (it as? Enum<*>)?.name == "AUTO" }
            ?: return false
        val ctor = skinDataClass.constructors.firstOrNull { it.parameterCount == 4 } ?: return false
        val skinData = runCatching {
            ctor.newInstance(skinKey, autoVariant, textureValue, identity.skinTextureSignature)
        }.getOrNull() ?: return false

        val setSkinData = data.javaClass.methods.firstOrNull {
            it.name == "setSkinData" &&
                it.parameterCount == 1 &&
                it.parameterTypes[0].isAssignableFrom(skinDataClass)
        } ?: return false

        return runCatching {
            setSkinData.invoke(data, skinData)
            true
        }.getOrDefault(false)
    }

    private fun resolveSkinKey(identity: MayorNpcIdentity, fallbackSkin: String): String {
        val skinUrl = identity.skinTextureUrl?.trim()?.takeIf { it.isNotBlank() }
        if (skinUrl != null) return skinUrl

        val onlineName = Bukkit.getPlayer(identity.uuid)?.name?.trim()?.takeIf { it.isNotBlank() }
        val preferredName = onlineName
            ?: identity.lastKnownName?.trim()?.takeIf { it.isNotBlank() }
            ?: plugin.playerIdentities.displayName(identity.uuid).takeIf { it != "Unknown player" }

        if (identity.isBedrockPlayer) {
            val normalized = preferredName?.let(::normalizeBedrockSkinIdentityName)
            return normalized ?: fallbackSkin
        }

        return preferredName ?: fallbackSkin
    }

    private fun normalizeBedrockSkinIdentityName(raw: String): String {
        val normalized = raw.trim().replace(' ', '_')
        if (normalized.isBlank()) return normalized
        if (normalized.startsWith(".") || normalized.startsWith("_")) return normalized
        return ".$normalized"
    }

    private fun npcTitleMini(): String {
        val raw = plugin.messages.get("npc.title")?.trim()
        return if (raw.isNullOrBlank()) "<gold>${plugin.settings.titleName}</gold>" else raw
    }

    private fun npcNoMayorMini(): String {
        val raw = plugin.messages.get("npc.no_mayor")?.trim()
        return if (raw.isNullOrBlank()) "<gray>No ${plugin.settings.titleNameLower()}</gray>" else raw
    }
}

