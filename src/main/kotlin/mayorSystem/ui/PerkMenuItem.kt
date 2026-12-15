package mayorSystem.ui

import org.bukkit.Material
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.PotionMeta
import org.bukkit.potion.PotionType

internal data class PerkMenuItem(
    val id: String,
    val material: Material,
    val name: String,
    val lore: List<String>
)

internal fun ItemStack.withPerkPotion(material: Material, perkId: String, showResistancePotion: Boolean): ItemStack {
    if (material != Material.POTION && material != Material.SPLASH_POTION && material != Material.LINGERING_POTION) return this
    val potionType = potionTypeFor(perkId, showResistancePotion) ?: return this
    val meta = itemMeta as? PotionMeta ?: return this
    meta.setBasePotionType(potionType)
    itemMeta = meta
    return this
}

private fun potionTypeFor(perkId: String, showResistancePotion: Boolean): PotionType? {
    val key = perkId.lowercase()
    return when {
        key.startsWith("speed") -> PotionType.SWIFTNESS
        key.startsWith("jump") -> PotionType.LEAPING
        key.startsWith("night_vision") -> PotionType.NIGHT_VISION
        key.startsWith("fire_resistance") -> PotionType.FIRE_RESISTANCE
        key.startsWith("water_breathing") -> PotionType.WATER_BREATHING
        key.startsWith("slow_falling") -> PotionType.SLOW_FALLING
        key.startsWith("luck") -> PotionType.LUCK
        key.startsWith("strength") -> PotionType.STRENGTH
        key.startsWith("regeneration") -> PotionType.REGENERATION
        showResistancePotion && key.startsWith("resistance") -> PotionType.TURTLE_MASTER
        else -> null
    }
}
