package mayorSystem.data.store

import java.util.Locale

internal object ElectionLoadBenchmark {
    private const val warmups = 50
    private const val samples = 101

    @Volatile
    private var lastResult: Any? = null

    @JvmStatic
    fun main(args: Array<String>) {
        println("MayorSystem warm election reads on JVM ${Runtime.version()}")
        println("$warmups warmups and $samples samples per operation, p50/p95 in milliseconds")
        for (candidateCount in listOf(100, 1_000, 10_000)) {
            withSyntheticElection(candidateCount) { store, election ->
                election.verify(store)
                measure(candidateCount, "voteCounts") { store.voteCounts(election.term) }
                measure(candidateCount, "topCandidates(10) cache miss", before = {
                    store.topCandidates(election.term + 1, election.rankingLimit, includeRemoved = false)
                }) {
                    store.topCandidates(election.term, election.rankingLimit, includeRemoved = false)
                }
                measure(candidateCount, "topCandidates(10) cached") {
                    store.topCandidates(election.term, election.rankingLimit, includeRemoved = false)
                }
                measure(candidateCount, "candidates(includeRemoved=false)") {
                    store.candidates(election.term, includeRemoved = false)
                }
            }
        }
    }

    private fun measure(candidateCount: Int, name: String, before: () -> Unit = {}, operation: () -> Any) {
        repeat(warmups) {
            before()
            lastResult = operation()
        }
        val times = LongArray(samples) {
            before()
            val start = System.nanoTime()
            val result = operation()
            val elapsed = System.nanoTime() - start
            lastResult = result
            elapsed
        }.apply { sort() }
        val medianMs = times[samples / 2] / 1_000_000.0
        val p95Ms = times[(samples * 95 + 99) / 100 - 1] / 1_000_000.0
        println(String.format(Locale.ROOT, "%5d  %-41s  p50=%8.4f  p95=%8.4f", candidateCount, name, medianMs, p95Ms))
    }
}
