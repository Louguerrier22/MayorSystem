package mayorSystem.data.store

import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.net.URLClassLoader
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import mayorSystem.MayorPlugin
import mayorSystem.domain.election.RunoffRound
import org.bukkit.configuration.file.YamlConfiguration

object StorageCompatibility {
    @JvmStatic
    fun main(args: Array<String>) {
        val previous = File(requireNotNull(System.getenv("MAYOR_PREVIOUS_JAR")))
        require(previous.isFile) { "Provide the previous MayorSystem plugin jar" }
        val port = System.getenv("MAYOR_FIXTURE_PORT")?.toInt()
        checkBackend(previous, SqliteMayorStore::class.java, null)
        if (port != null) checkBackend(previous, MysqlMayorStore::class.java, port)
    }

    private fun checkBackend(jar: File, current: Class<out StoreBackend>, port: Int?) {
        val implementations = listOf(
            current.name, JdbcMayorStore::class.java.name, StoreWrites::class.java.name, ElectionSchema::class.java.name
        )
        val old = object : URLClassLoader(arrayOf(jar.toURI().toURL()), current.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (implementations.none { name == it || name.startsWith(it + "$") }) return super.loadClass(name, resolve)
                return findLoadedClass(name) ?: findClass(name)
            }
        }
        old.use {
            val previous = it.loadClass(current.name).asSubclass(StoreBackend::class.java)
            check(previous !== current)
            for (queued in listOf(false, true)) {
                val folder = createTempDirectory("mayor-compatibility").toFile()
                try {
                    val plugin = fixture(folder, port, queued)
                    roundTrip(plugin, previous, current, if (queued) 3 else 2)
                    println("${current.simpleName} upgrade and rollback passed (queued=$queued)")
                } finally {
                    folder.deleteRecursively()
                }
            }
        }
    }

    private fun fixture(folder: File, port: Int?, queued: Boolean): MayorPlugin {
        val engine = if (port == null) "sqlite" else "mysql"
        val config = YamlConfiguration().apply {
            set("data.store.$engine.async_writes", queued)
            set("data.store.$engine.strict", !queued)
            if (port != null) {
                set("data.store.mysql.host", "127.0.0.1")
                set("data.store.mysql.port", port)
                set("data.store.mysql.database", "mayor_parity")
                set("data.store.mysql.user", "parity")
                set("data.store.mysql.password", requireNotNull(System.getenv("MAYOR_FIXTURE_PASSWORD")))
                set("data.store.mysql.params", "allowPublicKeyRetrieval=true")
            }
        }
        return mockk(relaxed = true) {
            every { this@mockk.config } returns config
            every { dataFolder } returns folder
        }
    }

    private fun roundTrip(plugin: MayorPlugin, previous: Class<out StoreBackend>, current: Class<out StoreBackend>, term: Int) {
        fun open(type: Class<out StoreBackend>, block: StoreBackend.() -> Unit) {
            val store = type.getConstructor(MayorPlugin::class.java).newInstance(plugin)
            try {
                (store as WarmupStore).load()
                store.block()
            } finally {
                store.shutdown()
            }
        }

        val candidate = UUID.randomUUID()
        val voter = UUID.randomUUID()
        val until = OffsetDateTime.now().plusDays(1)
        val runoff = RunoffRound(term + 100, Instant.EPOCH, Instant.EPOCH.plusSeconds(60), setOf(candidate, voter))
        open(previous) {
            setCandidate(term, candidate, "Alice")
            setCandidate(term, voter, "Bob")
            setWinner(term, voter, "Bob")
            vote(term, voter, voter)
            setFakeVoteAdjustment(term, candidate, 3)
            setElectionOpenAnnounced(term, true)
            setChosenPerks(term, candidate, setOf("haste"))
            setApplyBanPermanent(candidate, "Alice")
            addRequest(term, candidate, "Title", "Old")
        }
        open(current) {
            assertEquals("Bob", winnerName(term))
            assertEquals(setOf("haste"), chosenPerks(term, candidate))
            assertEquals("Old", listRequests(term).single().description)
            assertEquals(mapOf(candidate to 3, voter to 1), voteCounts(term))
            assertTrue(activeApplyBan(candidate)!!.permanent)
            setCandidateBio(term, candidate, "New bio")
            setWinner(term, candidate, "Alice")
            setMayorElectedAnnounced(term, true)
            vote(term, voter, candidate)
            setFakeVoteAdjustment(term, candidate, 5)
            registerCandidate(term, candidate, "Alice", setOf("speed"), RegistrationMode.FORCE)
            setApplyBanTemp(candidate, "Alice", until)
            setRequestCommands(term, 1, listOf("start"), listOf("end"))
            assertEquals(2, addRequest(term, candidate, "New", "Second"))
            setCandidate(runoff.term, candidate, "Alice")
            setCandidate(runoff.term, voter, "Bob")
            assertTrue(endorse(runoff.term, voter, candidate, 0))
            startRunoff(runoff)
            val ballot = checkNotNull(castBallot(runoff.term, voter, candidate, true, false, 0))
            assertTrue(commitElectionWinner(runoff.term, ballot.candidate, 0, false))
        }
        open(previous) {
            assertEquals(candidate, winner(runoff.term))
            assertTrue(isPerksLocked(term, candidate))
            assertEquals("New bio", candidateBio(term, candidate))
            assertEquals("Alice", winnerName(term))
            assertTrue(mayorElectedAnnounced(term) && electionOpenAnnounced(term))
            assertEquals(mapOf(candidate to 6), voteCounts(term))
            assertEquals(setOf("speed"), chosenPerks(term, candidate))
            assertEquals(until, activeApplyBan(candidate)?.until)
            assertEquals(listOf("end"), requestById(term, 1)?.onEnd)
            assertEquals("Second", requestById(term, 2)?.description)
            clearApplyBan(candidate)
            setFakeVoteAdjustment(term, candidate, 0)
        }
        open(current) {
            assertEquals(runoff.term - 1, pendingCleanupTerm())
            assertTrue(claimPerkEnd(runoff.term - 1))
            finishTermCleanup(runoff.term - 1)
            assertEquals(runoff, runoff(runoff.term))
            assertEquals(null, pendingRunoff(-1))
            assertEquals(1, endorsementCount(runoff.term, candidate))
            assertEquals(candidate, roundChoice(runoff.term, voter, true))
            assertEquals(null, activeApplyBan(candidate))
            assertEquals(mapOf(candidate to 1), voteCounts(term))
        }
    }
}
