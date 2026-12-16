package mayorSystem.data.store

import java.util.UUID

data class PastElection(
    val term: Int,
    val winner: Winner?,
    val candidates: Int,
    val ballots: Long
) {
    data class Winner(val id: UUID, val name: String?)
}
