package mayorSystem.rewards

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DisplayRewardSourceGuardTest {

    @Test
    fun `no public reward selection menu was added`() {
        val publicMenus = Path.of("src/main/kotlin/mayorSystem/ui/menus")
        val text = Files.walk(publicMenus).use { stream ->
            stream
                .filter { it.isRegularFile() && it.toString().endsWith(".kt") }
                .map { Files.readString(it) }
                .toList()
                .joinToString("\n")
        }

        assertFalse(text.contains("DisplayReward"))
        assertFalse(text.contains("display_reward"))
    }

    @Test
    fun `deluxetags integration has no compile time plugin import`() {
        val integration = Files.readString(Path.of("src/main/kotlin/mayorSystem/rewards/DeluxeTagsIntegration.kt"))

        assertFalse(integration.contains("import me.clip.deluxetags"))
    }

    @Test
    fun `reward flow does not block luckperms futures or dispatch luckperms commands`() {
        val service = Files.readString(Path.of("src/main/kotlin/mayorSystem/service/MayorUsernamePrefixService.kt"))
        val futureFlow = service.replace("LuckPermsProvider.get()", "")

        assertFalse(futureFlow.contains(".join()"))
        assertFalse(futureFlow.contains(".get()"))
        assertFalse(service.contains("dispatchCommand(plugin.server.consoleSender, \"lp"))
        assertFalse(service.contains("dispatchCommand(plugin.server.consoleSender, \"luckperms"))
    }

    @Test
    fun `reward flow uses typed luckperms nodes`() {
        val service = Files.readString(Path.of("src/main/kotlin/mayorSystem/service/MayorUsernamePrefixService.kt"))

        assertTrue(service.contains("InheritanceNode.builder"))
        assertTrue(service.contains("PermissionNode.builder"))
        assertFalse(service.contains("DeluxeTags.GUI"))
        assertFalse(service.contains("DeluxeTags.List"))
        assertFalse(service.contains("DeluxeTags.Select"))
    }

    @Test
    fun `deluxetags commands are not used without a verified path`() {
        val integration = Files.readString(Path.of("src/main/kotlin/mayorSystem/rewards/DeluxeTagsIntegration.kt"))

        assertFalse(integration.contains("dispatchTagsCommand"))
        assertFalse(integration.contains("server.dispatchCommand"))
    }

    @Test
    fun `reward suggestions use the permission guard`() {
        val commands = Files.readString(Path.of("src/main/kotlin/mayorSystem/system/SystemCommands.kt"))
        assertTrue(commands.contains("canSuggestReward"))
    }

    @Test
    fun `reward tag icon surface is not exposed`() {
        val source = listOf(
            Path.of("src/main/kotlin/mayorSystem/system/SystemCommands.kt"),
            Path.of("src/main/kotlin/mayorSystem/system/ui/AdminSettingsMayorGroupMenu.kt"),
            Path.of("src/main/kotlin/mayorSystem/rewards/DisplayRewardSettings.kt"),
            Path.of("src/main/kotlin/mayorSystem/monitoring/HealthService.kt"),
            Path.of("src/main/resources/gui.yml"),
            Path.of("src/main/resources/messages.yml"),
            Path.of("src/main/resources/config.yml")
        ).joinToString("\n") { Files.readString(it) }

        assertFalse(source.contains("TagIconSettings"))
        assertFalse(source.contains("tag_icon"))
        assertFalse(source.contains("display_reward.tag.icon"))
        assertFalse(source.contains("display_reward_icon"))
    }

    @Test
    fun `user name suggestions do not render luckperms display names`() {
        val commands = Files.readString(Path.of("src/main/kotlin/mayorSystem/system/SystemCommands.kt"))
        val knownUserTargets = commands.substringAfter("private fun knownUserTargets()").substringBefore("private fun allowShowcaseTarget")

        assertTrue(knownUserTargets.contains("playerIdentities.cachedDisplayName"))
        assertFalse(knownUserTargets.contains("displayName("))
        assertFalse(knownUserTargets.contains("playerDisplayNames.resolve"))
        assertFalse(knownUserTargets.contains("getOfflinePlayer"))
    }

    @Test
    fun `deluxetags order is not exposed in normal reward UI commands or health`() {
        val commands = Files.readString(Path.of("src/main/kotlin/mayorSystem/system/SystemCommands.kt"))
        val health = Files.readString(Path.of("src/main/kotlin/mayorSystem/monitoring/HealthService.kt"))
        val gui = Files.readString(Path.of("src/main/resources/gui.yml"))
        val messages = Files.readString(Path.of("src/main/resources/messages.yml"))

        assertFalse(commands.contains("display_reward.tag.order"))
        assertFalse(health.contains("deluxetags.order"))
        assertFalse(health.contains("orderConflict("))
        assertFalse(gui.contains("tag_order"))
        assertFalse(messages.contains("display_reward_tag_order"))
        assertFalse(messages.contains("display_reward_order_invalid"))
    }

    @Test
    fun `normal reward UI does not use identifier placeholders or internal tag value placeholders`() {
        val health = Files.readString(Path.of("src/main/kotlin/mayorSystem/monitoring/HealthService.kt"))
        val gui = Files.readString(Path.of("src/main/resources/gui.yml"))
        val messages = Files.readString(Path.of("src/main/resources/messages.yml"))

        assertFalse(gui.contains("%deluxetags_identifier%"))
        assertFalse(gui.contains("{deluxetags_identifier}"))
        assertFalse(gui.contains("%tag_id%"))
        assertFalse(messages.contains("%tag_id%"))
        assertFalse(health.contains("\"tag=\$tagId\""))
        assertFalse(health.contains("\"expected=\$tagId\""))
        assertFalse(health.contains("\"permission=\$permission\""))
    }
}
