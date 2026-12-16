package mayorSystem.platform.paper

import java.util.UUID
import java.util.function.Consumer

internal fun interface BedrockForms {
    fun available(): Boolean = true
    fun send(viewer: UUID, title: String, body: String, buttons: List<String>, response: (Int) -> Unit): Boolean
}

internal object FloodgateForms : BedrockForms {
    private val versionPattern = Regex("""(\d+)\.(\d+)\.(\d+)(?:-SNAPSHOT)?(?: \(b(\d+)-[0-9a-fA-F]+\))?""")

    internal fun supports(version: String): Boolean {
        val match = versionPattern.matchEntire(version) ?: return false
        val (major, minor, patch) = match.groupValues.drop(1).take(3).map { it.toIntOrNull() ?: return false }
        if (major != 2) return major > 2
        if (minor != 2) return minor > 2
        if (patch != 5) return patch > 5
        return (match.groupValues[4].toIntOrNull() ?: return false) >= 130
    }

    override fun available(): Boolean {
        val provider = org.bukkit.Bukkit.getPluginManager().getPlugin("floodgate") ?: return false
        return provider.isEnabled && supports(provider.pluginMeta.version)
    }

    private val bridge by lazy { runCatching { Bridge() }.getOrNull() }

    override fun send(viewer: UUID, title: String, body: String, buttons: List<String>, response: (Int) -> Unit): Boolean =
        runCatching { bridge?.send(viewer, title, body, buttons, response) }.getOrNull() == true

    private class Bridge {
        private val api = Class.forName("org.geysermc.floodgate.api.FloodgateApi")
        private val getInstance = api.getMethod("getInstance")
        private val form = Class.forName("org.geysermc.cumulus.form.SimpleForm")
        private val builder = form.getMethod("builder")
        private val type = builder.returnType
        private val title = type.getMethod("title", String::class.java)
        private val content = type.getMethod("content", String::class.java)
        private val button = type.getMethod("button", String::class.java)
        private val onClick = type.getMethod("validResultHandler", Consumer::class.java)
        private val onClose = type.getMethod("closedOrInvalidResultHandler", Runnable::class.java)
        private val clicked = Class.forName("org.geysermc.cumulus.response.SimpleFormResponse").getMethod("clickedButtonId")
        private val send = api.getMethod("sendForm", UUID::class.java, Class.forName("org.geysermc.cumulus.form.util.FormBuilder"))

        fun send(viewer: UUID, heading: String, text: String, labels: List<String>, response: (Int) -> Unit): Boolean {
            val value = builder.invoke(null)
            title.invoke(value, heading)
            content.invoke(value, text)
            labels.forEach { button.invoke(value, it) }
            onClick.invoke(value, Consumer<Any> { response(clicked.invoke(it) as Int) })
            onClose.invoke(value, Runnable { response(-1) })
            return send.invoke(getInstance.invoke(null), viewer, value) == true
        }
    }
}
