package mayorSystem.platform.paper

import mayorSystem.MayorPlugin
import mayorSystem.config.ConfigPreflight
import java.io.File

class ConfigBootstrap(private val plugin: MayorPlugin) {
    fun syncConfigDefaults(): Boolean {
        val prepared = ConfigPreflight(plugin.dataFolder, plugin::getResource).prepare()
        if (prepared !is ConfigPreflight.Ready || "config.yml" !in prepared.defaultsChanged) return false
        prepared.config.save(File(plugin.dataFolder, "config.yml"))
        plugin.reloadConfig()
        return true
    }
}
