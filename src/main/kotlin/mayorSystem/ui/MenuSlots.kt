package mayorSystem.ui

internal fun borderedContentSlots(rows: Int): List<Int> {
    val slots = ArrayList<Int>((rows - 2).coerceAtLeast(0) * 7)
    for (row in 1 until rows - 1) {
        for (column in 1..7) {
            slots += row * 9 + column
        }
    }
    return slots
}

internal fun centeredToolSlots(count: Int): List<Int> = when (count) {
    1 -> listOf(13)
    2 -> listOf(12, 14)
    else -> listOf(11, 13, 15).take(count)
}

internal const val PROFILE_PERKS_PER_PAGE = 5

internal fun profilePerkSlots(count: Int): List<Int> = when (count) {
    0 -> emptyList()
    1 -> listOf(22)
    2 -> listOf(21, 23)
    3 -> listOf(21, 22, 23)
    4 -> listOf(20, 21, 23, 24)
    else -> listOf(20, 21, 22, 23, 24)
}

internal fun menuPageCount(itemCount: Int, pageSize: Int): Int =
    ((itemCount - 1) / pageSize + 1).coerceAtLeast(1)
