package mayorSystem.data.store

import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.sql.DriverManager
import java.time.Instant
import mayorSystem.domain.election.RunoffRound
import java.util.UUID
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import mayorSystem.MayorPlugin
import mayorSystem.config.TiePolicy
import mayorSystem.data.CandidateStatus
import mayorSystem.data.RequestStatus
import mayorSystem.service.VoteAccessService
import org.bukkit.configuration.file.YamlConfiguration

class SqliteMayorStoreTest {
    @Test
    fun `approval after upgrade cannot resurrect a previously denied selection`(@org.junit.jupiter.api.io.TempDir folder: File) {
        val plugin = mockPlugin(folder)
        val candidate = UUID.randomUUID()
        fun open(block: (SqliteMayorStore) -> Unit) {
            val store = SqliteMayorStore(plugin)
            try {
                store.load()
                block(store)
            } finally {
                store.shutdown()
            }
        }
        open { store ->
            store.setCandidate(1, candidate, "Alice")
            val id = store.addRequest(1, candidate, "Custom", "Description")
            assertEquals(1, id)
            store.setRequestStatus(1, id, RequestStatus.DENIED)
            store.setChosenPerks(1, candidate, setOf("preset"))
        }
        DriverManager.getConnection("jdbc:sqlite:${folder.resolve("elections.db")}").use { connection ->
            connection.prepareStatement("INSERT INTO candidate_perks(term, uuid, perk_id) VALUES(1, ?, 'Custom:1')").use {
                it.setString(1, candidate.toString())
                it.executeUpdate()
            }
        }
        open { store ->
            store.setRequestStatus(1, 1, RequestStatus.APPROVED)
            assertEquals(setOf("preset"), store.chosenPerks(1, candidate))
        }
        open { store ->
            assertEquals(setOf("preset"), store.chosenPerks(1, candidate))
            store.setChosenPerks(1, candidate, setOf("Custom:1", "preset"))
            store.setRequestStatus(1, 1, RequestStatus.APPROVED)
            assertEquals(setOf("preset", "custom:1"), store.chosenPerks(1, candidate))
        }
    }

    @Test
    fun `winner publication waits for successful queued persistence`() {
        for (queued in listOf(false, true)) {
            withStore({
                set("data.store.sqlite.async_writes", queued)
                set("data.store.sqlite.strict", !queued)
            }) { store ->
                val connection = SqliteMayorStore::class.java.getDeclaredField("conn").apply { isAccessible = true }.get(store) as java.sql.Connection
                connection.createStatement().use {
                    it.execute("CREATE TRIGGER reject_winner BEFORE INSERT ON terms BEGIN SELECT RAISE(ABORT, 'test'); END")
                }
                val id = UUID.randomUUID()
                assertFailsWith<java.sql.SQLException> { store.commitWinner(1, id, "Alice") }
                assertNull(store.winner(1))
                assertNull(store.pendingCleanupTerm())
                assertFalse(store.hasEverBeenMayor(id))
            }
        }
    }

    @Test
    fun `runoff ballots survive restart separately and stop at a second tie`() {
        val folder = createTempDirectory("mayor-runoff-").toFile()
        val plugin = mockPlugin(folder)
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val c = UUID.randomUUID()
        val voter = UUID.randomUUID()
        val another = UUID.randomUUID()
        val term = 2
        val round = RunoffRound(term, Instant.EPOCH, Instant.EPOCH.plusSeconds(60), setOf(a, b))
        try {
            val original = SqliteMayorStore(plugin)
            try {
                original.load()
                original.setCandidate(term, a, "A")
                original.setCandidate(term, b, "B")
                original.setCandidate(term, c, "C")
                original.vote(term, voter, a)
                original.vote(term, another, b)
                assertTrue(original.endorse(term, voter, b, 0))
                assertTrue(original.endorse(term, voter, c, 0))
                assertFalse(original.endorse(term, c, c, 0))
                assertEquals(0, original.endorsementCount(term, b))
                assertEquals(setOf(a, b), original.decideElection(term, TiePolicy.ALPHABETICAL, 0, 0, true, null).finalists)
                assertEquals(3, original.topCandidates(term, 3, false).size)
                val vacancy = round.copy(term = 1)
                original.setCandidate(1, a, "A")
                original.setCandidate(1, b, "B")
                original.startRunoff(vacancy)
                assertFailsWith<IllegalStateException> { original.settleVacantRunoff(1) }
                original.setCandidateStatus(1, a, CandidateStatus.REMOVED)
                original.setCandidateStatus(1, b, CandidateStatus.REMOVED)
                original.settleVacantRunoff(1)
                original.startRunoff(round)
                assertEquals(mapOf(a to 0, b to 0), original.topCandidates(term, 3, false).associate { it.first.uuid to it.second })
                assertFalse(original.endorse(term, another, b, 0))
                assertNull(original.castBallot(term, voter, b, runoff = false, allowChange = true, limit = 0))
                assertNull(original.castBallot(term, voter, c, runoff = true, allowChange = true, limit = 0))
                assertNull(original.castBallot(term, voter, b, runoff = true, allowChange = false, limit = 0)?.previous)
                assertEquals(b, original.roundChoice(term, voter, true))
                assertEquals(b to 1, original.topCandidates(term, 1, false).single().let { it.first.uuid to it.second })
                assertNull(original.castBallot(term, voter, a, runoff = true, allowChange = false, limit = 0))
                assertEquals(a, original.castBallot(term, another, a, runoff = true, allowChange = false, limit = 0)?.candidate?.uuid)
            } finally {
                original.shutdown()
            }
            val reopened = SqliteMayorStore(plugin)
            try {
                reopened.load()
                assertEquals(round.copy(term = 1), reopened.latestVacantRunoff())
                assertEquals(0, reopened.pendingCleanupTerm())
                assertTrue(reopened.claimPerkEnd(0))
                assertFalse(reopened.claimPerkEnd(0))
                reopened.finishTermCleanup(0)
                assertNull(reopened.pendingCleanupTerm())
                assertEquals(round, reopened.pendingRunoff(-1))
                assertEquals(a, reopened.votedFor(term, voter))
                assertEquals(b, reopened.roundChoice(term, voter, true))
                assertEquals(1, reopened.endorsementCount(term, c))
                assertFailsWith<IllegalStateException> { reopened.startRunoff(round) }
                val secondTie = reopened.decideElection(term, TiePolicy.ALPHABETICAL, 0, 0, true, null)
                assertTrue(secondTie.finalists.isEmpty())
                assertEquals(a, secondTie.winner?.uuid)
                reopened.setCandidateStepdown(term, a)
                assertNull(reopened.roundChoice(term, another, true))
                assertEquals(b, reopened.castBallot(term, another, b, true, false, 0)?.candidate?.uuid)
                assertFalse(reopened.commitElectionWinner(term, checkNotNull(secondTie.winner), 0, forced = true))
                assertFailsWith<IllegalStateException> { reopened.registerCandidate(term, a, "A", emptySet(), RegistrationMode.FORCE) }
                assertEquals(a, reopened.votedFor(term, voter))
                assertNull(reopened.castBallot(term, voter, a, runoff = true, allowChange = true, limit = 0))
                assertFalse(reopened.commitElectionWinner(term, checkNotNull(secondTie.winner), 0, forced = false))
                val eligible = checkNotNull(reopened.decideElection(term, TiePolicy.ALPHABETICAL, 0, 0, true, null).winner)
                assertEquals(b, eligible.uuid)
                assertTrue(reopened.commitElectionWinner(term, eligible, 0, forced = false))
                assertEquals(4L, reopened.pastElections(term + 1, emptySet()).first().ballots)
                reopened.clearWinner(term)
                assertNull(reopened.pendingRunoff(-1))
                assertNull(reopened.castBallot(term, voter, b, runoff = true, allowChange = true, limit = 0))
                reopened.resetTermData()
                assertNull(reopened.runoff(term))
                assertNull(reopened.latestVacantRunoff())
                assertEquals(0, reopened.endorsementCount(term, c))
            } finally {
                reopened.shutdown()
            }
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun `the store excludes a term-limited candidate from application ballot endorsement and resolution`() = withStore { store ->
        val incumbent = UUID.randomUUID()
        val challenger = UUID.randomUUID()
        val voter = UUID.randomUUID()
        val term = 3
        store.setWinner(1, incumbent, "Incumbent")
        store.setWinner(2, incumbent, "Incumbent")
        assertFailsWith<IllegalStateException> {
            store.registerCandidate(term, incumbent, "Incumbent", emptySet(), RegistrationMode.NEW, termLimit = 2)
        }
        store.setCandidate(term, incumbent, "Incumbent")
        store.setCandidate(term, challenger, "Challenger")
        store.setFakeVoteAdjustment(term, incumbent, 100)
        assertNull(store.castBallot(term, voter, incumbent, runoff = false, allowChange = true, limit = 2))
        assertFalse(store.endorse(term, voter, incumbent, 2))
        assertEquals(challenger, store.decideElection(term, TiePolicy.INCUMBENT, 0, 2, true, null).winner?.uuid)
        assertEquals(incumbent, store.decideElection(term, TiePolicy.INCUMBENT, 0, 0, false, null).winner?.uuid)
        store.clearWinner(2)
        assertNull(store.winner(2))
        assertTrue(store.reachedTermLimit(term, incumbent, 2))
    }

    @Test
    fun `a confirmed commit is never reported as a failed application after cleanup fails`() = withStore { store ->
        val field = SqliteMayorStore::class.java.getDeclaredField("conn").apply { isAccessible = true }
        val connection = field.get(store) as java.sql.Connection
        field.set(store, object : java.sql.Connection by connection {
            override fun setAutoCommit(autoCommit: Boolean) {
                if (autoCommit) throw java.sql.SQLException("cleanup failed")
                connection.autoCommit = false
            }
        })
        val id = UUID.randomUUID()
        store.registerCandidate(1, id, "New", setOf("speed"), RegistrationMode.NEW)
        assertTrue(store.isCandidate(1, id))
        assertFalse(store.healthy)
    }

    @Test
    fun `a closed store rejects writes without updating the cache`() = withStore { store ->
        store.shutdown()
        assertFailsWith<IllegalStateException> { store.setWinner(8, UUID.randomUUID(), "New") }
        assertNull(store.winner(8))
        assertFailsWith<IllegalStateException> { store.load() }
    }

    @Test
    fun `shutdown bounds the caller wait while a stalled registration drains once`() {
        val folder = createTempDirectory("mayor-drain-").toFile()
        val store = mayorSystem.data.MayorStore(mockPlugin(folder))
        val worker = Executors.newSingleThreadExecutor()
        val release = CountDownLatch(1)
        try {
            assertTrue(kotlinx.coroutines.runBlocking { store.loadAsync() })
            val backend = store.javaClass.getDeclaredField("rawBackend").apply { isAccessible = true }.get(store)
            val committing = CountDownLatch(1)
            interceptCommit(backend as SqliteMayorStore) {
                committing.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }
            val write = worker.submit {
                store.registerCandidate(1, UUID.randomUUID(), "Old", setOf("jump"), RegistrationMode.NEW)
            }
            assertTrue(committing.await(5, TimeUnit.SECONDS))
            assertFailsWith<java.util.concurrent.TimeoutException> { store.shutdownWithin(50) }
            assertFalse(store.isReady())
            assertFailsWith<IllegalStateException> { store.setWinner(1, UUID.randomUUID(), "Late") }
            release.countDown()
            write.get(5, TimeUnit.SECONDS)
            store.shutdown()
        } finally {
            release.countDown()
            worker.shutdown()
            store.shutdown()
            folder.deleteRecursively()
        }
    }

    @Test
    fun `a temporary database lock retries the queued write before later writes`() {
        val folder = createTempDirectory("mayor-lock-").toFile()
        val plugin = mockPlugin(folder) {
            set("data.store.sqlite.async_writes", true)
            set("data.store.sqlite.strict", false)
        }
        val store = SqliteMayorStore(plugin)
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        try {
            store.load()
            val field = SqliteMayorStore::class.java.getDeclaredField("conn").apply { isAccessible = true }
            val connection = field.get(store) as java.sql.Connection
            val attempts = java.util.concurrent.atomic.AtomicInteger()
            val submitted = CountDownLatch(1)
            field.set(store, object : java.sql.Connection by connection {
                override fun prepareStatement(sql: String): java.sql.PreparedStatement {
                    if (attempts.incrementAndGet() == 1) {
                        check(submitted.await(5, TimeUnit.SECONDS))
                        throw java.sql.SQLException("busy", null, 5)
                    }
                    return connection.prepareStatement(sql)
                }
            })
            store.setWinner(1, first, "First")
            store.setWinner(1, second, "Second")
            submitted.countDown()
            store.shutdown()
            val reopened = SqliteMayorStore(plugin)
            try {
                reopened.load()
                assertEquals(second, reopened.winner(1))
                assertEquals(3, attempts.get())
                val stats = store.writeStats()
                assertEquals(0, stats.pending)
                assertEquals(2L, stats.completed)
                assertEquals(1L, stats.retries)
                assertEquals(0L, stats.failures)
                assertTrue(stats.maxMicros >= stats.lastMicros)
            } finally {
                reopened.shutdown()
            }
        } finally {
            store.shutdown()
            folder.deleteRecursively()
        }
    }

    @Test
    fun `request commands do not share mutable lists with callers or cache readers`() = withStore { store ->
        val id = store.addRequest(1, UUID.randomUUID(), "Title", "Request")
        val commands = mutableListOf("first", "second")
        store.setRequestCommands(1, id, commands, commands)
        commands.clear()
        val view = requireNotNull(store.requestById(1, id))
        assertEquals(listOf("first", "second"), view.onStart)
        (view.onStart as MutableList).clear()
        (view.onEnd as MutableList).clear()
        val fresh = requireNotNull(store.requestById(1, id))
        assertEquals(listOf("first", "second"), fresh.onStart)
        assertEquals(fresh.onStart, fresh.onEnd)
    }

    @Test
    fun `rankings refresh on vote, adjustment, status, registration, term change and reset`() = withStore { store ->
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val voter = UUID.randomUUID()
        fun top() = store.topCandidates(3, 2, false).map { it.first.lastKnownName to it.second }
        store.setCandidate(3, a, "Alice")
        store.setCandidate(3, b, "Bob")
        assertEquals("Alice" to 0, top().first())
        store.vote(3, voter, b)
        assertEquals("Bob" to 1, top().first())
        store.vote(3, voter, a)
        assertEquals("Alice" to 1, top().first())
        store.setFakeVoteAdjustment(3, b, 2)
        assertEquals("Bob" to 2, top().first())
        store.setCandidateStatus(3, b, CandidateStatus.REMOVED)
        assertEquals(listOf("Alice" to 1), top())
        assertEquals(2, store.topCandidates(3, 2, true).size)
        assertTrue(store.topCandidates(4, 2, false).isEmpty())
        assertEquals(1, top().size)
        store.registerCandidate(3, b, "Carol", emptySet(), RegistrationMode.FORCE)
        assertEquals("Carol" to 2, top().first())
        store.resetTermData()
        assertTrue(top().isEmpty())
    }

    @Test
    fun `loading persisted candidates replaces an empty ranking read before warmup`() {
        val folder = createTempDirectory("mayor-ranking-").toFile()
        val plugin = mockPlugin(folder)
        val id = UUID.randomUUID()
        val initial = SqliteMayorStore(plugin)
        val restored = SqliteMayorStore(plugin)
        try {
            initial.load()
            initial.setCandidate(4, id, "Alice")
            initial.shutdown()
            assertTrue(restored.topCandidates(4, 3, false).isEmpty())
            restored.load()
            assertEquals(id, restored.topCandidates(4, 3, false).single().first.uuid)
        } finally {
            initial.shutdown()
            restored.shutdown()
            folder.deleteRecursively()
        }
    }

    private fun interceptCommit(store: SqliteMayorStore, before: () -> Unit) {
        val field = SqliteMayorStore::class.java.getDeclaredField("conn").apply { isAccessible = true }
        val connection = field.get(store) as java.sql.Connection
        field.set(store, object : java.sql.Connection by connection {
            override fun commit() {
                before()
                connection.commit()
            }
        })
    }

    @Test
    fun `readers see the previous state while candidate registration waits for commit`() = withStore { store ->
        val id = UUID.randomUUID()
        val committing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(2)
        interceptCommit(store) {
            committing.countDown()
            check(release.await(8, TimeUnit.SECONDS))
        }
        try {
            val write = workers.submit { store.registerCandidate(1, id, "New", setOf("speed"), RegistrationMode.NEW) }
            assertTrue(committing.await(5, TimeUnit.SECONDS))
            val visible = workers.submit<Boolean> {
                assertNull(store.activeApplyBan(id))
                store.isCandidate(1, id)
            }
            assertFalse(visible.get(2, TimeUnit.SECONDS))
            release.countDown()
            write.get(5, TimeUnit.SECONDS)
            assertTrue(store.isCandidate(1, id))
        } finally {
            release.countDown()
            workers.shutdown()
            workers.awaitTermination(10, TimeUnit.SECONDS)
        }
    }

    @Test
    fun `unknown commit stops further writes before publishing state`() = withStore { store ->
        val id = UUID.randomUUID()
        interceptCommit(store) { throw java.sql.SQLException("lost confirmation") }
        assertFailsWith<IllegalStateException> {
            store.registerCandidate(1, id, "New", setOf("speed"), RegistrationMode.NEW)
        }
        assertFalse(store.healthy)
        assertFailsWith<IllegalStateException> { store.setWinner(1, id, "New") }
        assertNull(store.winner(1))
    }


    @Test
    fun `failed registration leaves no partial candidate or replacement on disk or in memory`() {
        val folder = createTempDirectory("mayor-application-").toFile()
        val plugin = mockPlugin(folder)
        val id = UUID.randomUUID()
        fun checkOriginal(store: SqliteMayorStore) {
            assertNull(store.candidateEntry(1, id))
            assertEquals("Old", store.candidateEntry(2, id)?.lastKnownName)
            assertEquals(setOf("speed"), store.chosenPerks(2, id))
            assertFalse(store.isPerksLocked(2, id))
            assertTrue(store.candidateSteppedDown(2, id))
        }

        try {
            val store = SqliteMayorStore(plugin)
            store.load()
            try {
                store.setCandidate(2, id, "Old")
                store.setChosenPerks(2, id, setOf("speed"))
                store.setCandidateStepdown(2, id)
                DriverManager.getConnection("jdbc:sqlite:${folder.resolve("elections.db")}").use { connection ->
                    connection.createStatement().use {
                        it.executeUpdate(
                            "CREATE TRIGGER fail_perk BEFORE INSERT ON candidate_perks " +
                                "WHEN NEW.perk_id = 'fail' BEGIN SELECT RAISE(ABORT, 'perk failure'); END"
                        )
                    }
                }
                for (term in 1..2) {
                    assertFailsWith<java.sql.SQLException> {
                        val mode = if (term == 1) RegistrationMode.NEW else RegistrationMode.REAPPLY
                        store.registerCandidate(term, id, "New", linkedSetOf("jump", "fail"), mode)
                    }
                }
                checkOriginal(store)
            } finally {
                store.shutdown()
            }
            val reopened = SqliteMayorStore(plugin)
            try {
                reopened.load()
                checkOriginal(reopened)
            } finally {
                reopened.shutdown()
            }
        } finally {
            folder.deleteRecursively()
        }
    }


    @Test
    fun `registration waits for queued writes and refuses stale or duplicate applications`() {
        val folder = createTempDirectory("mayor-queued-").toFile()
        val plugin = mockPlugin(folder) {
            set("data.store.sqlite.async_writes", true)
            set("data.store.sqlite.strict", false)
        }
        val id = UUID.randomUUID()
        try {
            val store = SqliteMayorStore(plugin)
            store.load()
            try {
                store.registerCandidate(3, id, "Old", setOf("speed"), RegistrationMode.NEW)
                for (mode in listOf(RegistrationMode.NEW, RegistrationMode.REAPPLY)) {
                    assertFailsWith<IllegalStateException> { store.registerCandidate(3, id, "Bad", emptySet(), mode) }
                }
                store.setCandidateBio(3, id, "Campaign")
                store.setCandidateStepdown(3, id)
                val start = store.candidateAppliedAt(3, id)
                val selection = linkedSetOf("jump", "power")
                store.registerCandidate(3, id, "New", selection, RegistrationMode.REAPPLY)
                selection.clear()
                assertEquals(start, store.candidateAppliedAt(3, id))
                assertEquals(CandidateStatus.ACTIVE, store.candidateEntry(3, id)?.status)
                assertTrue(store.isPerksLocked(3, id))
                assertFalse(store.candidateSteppedDown(3, id))
                assertEquals(setOf("jump", "power"), store.chosenPerks(3, id))
            } finally {
                store.shutdown()
            }
            val reopened = SqliteMayorStore(plugin)
            try {
                reopened.load()
                assertEquals("New", reopened.candidateEntry(3, id)?.lastKnownName)
                assertEquals("Campaign", reopened.candidateBio(3, id))
                assertEquals(setOf("jump", "power"), reopened.chosenPerks(3, id))
                assertTrue(reopened.isPerksLocked(3, id))
                assertFalse(reopened.candidateSteppedDown(3, id))
            } finally {
                reopened.shutdown()
            }
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun `direct lookups keep removed candidates visible but only active candidates eligible`() = withStore { store ->
        val plugin = mockk<MayorPlugin>()
        every { plugin.store } returns mockk()
        every { plugin.store.runoff(7) } returns null
        every { plugin.settings.consecutiveTermLimit } returns 0
        every { plugin.store.candidateEntry(7, any()) } answers { store.candidateEntry(7, secondArg()) }
        val access = VoteAccessService(plugin)
        val candidate = UUID.randomUUID()
        store.setCandidate(6, candidate, "Earlier")
        assertNull(access.activeCandidate(7, candidate))
        store.setCandidate(7, candidate, "Current")
        for (status in CandidateStatus.entries) {
            store.setCandidateStatus(7, candidate, status)
            val entry = store.candidates(7, true).single()
            assertEquals(status, entry.status)
            assertEquals(entry, store.candidateEntry(7, candidate))
            assertEquals(entry.takeIf { status == CandidateStatus.ACTIVE }, access.activeCandidate(7, candidate))
        }
    }


    @Test
    fun `setCandidateBio does not create candidate state when candidate is absent`() {
        withStore { store ->
            val candidate = UUID.fromString("00000000-0000-0000-0000-000000000777")

            store.setCandidateBio(termIndex = 0, candidate = candidate, bio = "shadow bio")

            assertNull(store.candidateEntry(0, candidate))
            assertEquals("", store.candidateBio(0, candidate))
        }
    }

    @Test
    fun `setCandidateBio ignores removed candidates`() {
        withStore { store ->
            val candidate = UUID.fromString("00000000-0000-0000-0000-000000000888")

            store.setCandidate(termIndex = 0, uuid = candidate, name = "Alice")
            store.setCandidateBio(termIndex = 0, candidate = candidate, bio = "before")
            store.setCandidateStatus(termIndex = 0, uuid = candidate, status = CandidateStatus.REMOVED)

            store.setCandidateBio(termIndex = 0, candidate = candidate, bio = "after")

            assertEquals("before", store.candidateBio(0, candidate))
            assertEquals(CandidateStatus.REMOVED, store.candidateEntry(0, candidate)?.status)
        }
    }

    @Test
    fun `invalid sqlite pragma values fall back safely`() {
        withStore(
            configure = {
                set("data.store.sqlite.journal_mode", "WAL; DROP TABLE candidates")
                set("data.store.sqlite.synchronous", "NORMAL; DROP TABLE votes")
                set("data.store.sqlite.busy_timeout_ms", -500)
            }
        ) { store ->
            val candidate = UUID.fromString("00000000-0000-0000-0000-000000000999")

            store.setCandidate(termIndex = 0, uuid = candidate, name = "Alice")

            assertEquals("Alice", store.candidateEntry(0, candidate)?.lastKnownName)
        }
    }

    @Test
    fun `doctor can inspect an expired ban without removing it`() = withStore { store ->
        val playerId = UUID.randomUUID()
        val expiresAt = java.time.OffsetDateTime.now().minusMinutes(1)
        store.setApplyBanTemp(playerId, "Alice", expiresAt)

        assertEquals(expiresAt, store.peekActiveApplyBan(playerId, expiresAt.minusNanos(1))?.until)
        assertNull(store.peekActiveApplyBan(playerId, expiresAt))
        assertEquals(playerId, store.listApplyBans().single().uuid)
        assertNull(store.activeApplyBan(playerId))
        assertTrue(store.listApplyBans().isEmpty())
    }

    @Test
    fun `malformed temporary apply bans are skipped during load`() {
        val dataFolder = createTempDirectory("mayorsystem-sqlite-test-").toFile()
        val db = File(dataFolder, "elections.db")
        DriverManager.getConnection("jdbc:sqlite:${db.absolutePath}").use { c ->
            c.createStatement().use { st ->
                st.execute(
                    "CREATE TABLE apply_bans (" +
                        "uuid TEXT PRIMARY KEY, " +
                        "name TEXT, " +
                        "permanent INTEGER, " +
                        "until TEXT, " +
                        "created_at TEXT" +
                        ")"
                )
                st.execute(
                    "INSERT INTO apply_bans(uuid,name,permanent,until,created_at) VALUES(" +
                        "'00000000-0000-0000-0000-000000000123','Alice',0,NULL,'2026-01-01T00:00:00Z'" +
                        ")"
                )
            }
        }

        val store = SqliteMayorStore(mockPlugin(dataFolder))
        try {
            store.load()

            assertEquals(emptyList(), store.listApplyBans())
        } finally {
            store.shutdown()
            dataFolder.deleteRecursively()
        }
    }

    @Test
    fun `seeded random tie winner is stable regardless of candidate insertion order`() {
        val alice = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val bob = UUID.fromString("00000000-0000-0000-0000-000000000002")
        val cara = UUID.fromString("00000000-0000-0000-0000-000000000003")

        fun pick(order: List<UUID>): UUID? {
            var winner: UUID? = null
            withStore { store ->
                order.forEach { uuid ->
                    store.setCandidate(termIndex = 0, uuid = uuid, name = uuid.toString())
                }
                winner = store.pickWinner(
                    termIndex = 0,
                    tiePolicy = TiePolicy.SEEDED_RANDOM,
                    seededRngSeed = 12345L
                )?.uuid
            }
            return winner
        }

        assertEquals(
            pick(listOf(alice, bob, cara)),
            pick(listOf(cara, bob, alice))
        )
    }

    @Test
    fun `addRequestIfUnderLimit allows only one concurrent insert at limit`() {
        withStore { store ->
            val candidate = UUID.fromString("00000000-0000-0000-0000-000000000321")
            val workers = 8
            val start = CountDownLatch(1)
            val executor = Executors.newFixedThreadPool(workers)
            val results = Collections.synchronizedList(mutableListOf<Int?>())

            repeat(workers) { index ->
                executor.submit {
                    start.await(5, TimeUnit.SECONDS)
                    results += store.addRequestIfUnderLimit(
                        termIndex = 0,
                        candidate = candidate,
                        title = "Title $index",
                        description = "Description $index",
                        limit = 1
                    )
                }
            }

            start.countDown()
            executor.shutdown()
            executor.awaitTermination(10, TimeUnit.SECONDS)

            assertEquals(1, results.count { it != null })
            assertEquals(1, store.requestCountForCandidate(0, candidate))
        }
    }

    @Test
    fun `resetTermData clears persisted election state without deleting apply bans`() {
        val dataFolder = createTempDirectory("mayorsystem-sqlite-test-").toFile()
        val winner = UUID.fromString("00000000-0000-0000-0000-000000000111")
        val candidate = UUID.fromString("00000000-0000-0000-0000-000000000222")
        val voter = UUID.fromString("00000000-0000-0000-0000-000000000333")
        val banned = UUID.fromString("00000000-0000-0000-0000-000000000444")

        try {
            SqliteMayorStore(mockPlugin(dataFolder)).also { store ->
                try {
                    store.load()
                    store.setWinner(0, winner, "Winner")
                    store.setElectionOpenAnnounced(0, true)
                    store.setMayorElectedAnnounced(0, true)
                    store.setCandidate(0, candidate, "Candidate")
                    store.setCandidateBio(0, candidate, "Bio")
                    store.vote(0, voter, candidate)
                    store.setFakeVoteAdjustment(0, candidate, 4)
                    store.setChosenPerks(0, candidate, setOf("speed", "haste"))
                    store.addRequest(0, candidate, "Title", "Description")
                    store.setApplyBanPermanent(banned, "Banned")

                    store.resetTermData()

                    assertNull(store.winner(0))
                    assertFalse(store.electionOpenAnnounced(0))
                    assertFalse(store.mayorElectedAnnounced(0))
                    assertEquals(emptyList(), store.candidates(0, includeRemoved = true))
                    assertEquals(emptyMap(), store.realVoteCounts(0))
                    assertEquals(emptyMap(), store.fakeVoteAdjustments(0))
                    assertEquals(emptySet(), store.chosenPerks(0, candidate))
                    assertEquals(emptyList(), store.listRequests(0))
                    assertEquals("Banned", store.activeApplyBan(banned)?.lastKnownName)
                } finally {
                    store.shutdown()
                }
            }

            SqliteMayorStore(mockPlugin(dataFolder)).also { reopened ->
                try {
                    reopened.load()
                    assertNull(reopened.winner(0))
                    assertFalse(reopened.electionOpenAnnounced(0))
                    assertEquals(emptyList(), reopened.candidates(0, includeRemoved = true))
                    assertEquals(emptyMap(), reopened.voteCounts(0))
                    assertEquals(emptyList(), reopened.listRequests(0))
                    assertEquals("Banned", reopened.activeApplyBan(banned)?.lastKnownName)
                } finally {
                    reopened.shutdown()
                }
            }
        } finally {
            dataFolder.deleteRecursively()
        }
    }

    @Test
    fun `schema initialization is idempotent and preserves existing records across reopen`() {
        val dataFolder = createTempDirectory("mayorsystem-sqlite-test-").toFile()
        val winner = UUID.fromString("00000000-0000-0000-0000-000000000555")
        val candidate = UUID.fromString("00000000-0000-0000-0000-000000000666")

        try {
            SqliteMayorStore(mockPlugin(dataFolder)).also { store ->
                try {
                    store.load()
                    store.load()
                    store.setWinner(2, winner, "Winner")
                    store.setCandidate(2, candidate, "Candidate")
                } finally {
                    store.shutdown()
                }
            }

            SqliteMayorStore(mockPlugin(dataFolder)).also { reopened ->
                try {
                    reopened.load()
                    assertEquals(winner, reopened.winner(2))
                    assertEquals("Winner", reopened.winnerName(2))
                    assertEquals("Candidate", reopened.candidateEntry(2, candidate)?.lastKnownName)
                    assertTrue(reopened.hasEverBeenMayor(winner))
                } finally {
                    reopened.shutdown()
                }
            }
        } finally {
            dataFolder.deleteRecursively()
        }
    }

    @Test
    fun `strict and queued writes preserve replacements across shutdown and reopen`() {
        for (queued in listOf(false, true)) {
            val folder = createTempDirectory("mayor-store-roundtrip-").toFile()
            val plugin = mockPlugin(folder) {
                set("data.store.sqlite.async_writes", queued)
                set("data.store.sqlite.strict", !queued)
            }
            try {
                verifyElectionRoundTrip { SqliteMayorStore(plugin) }
            } finally {
                folder.deleteRecursively()
            }
        }
    }

    private fun verifyElectionRoundTrip(open: () -> SqliteMayorStore) {
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        val voter = UUID.randomUUID()
        val until = java.time.OffsetDateTime.now().plusDays(1)
        val store = open()
        try {
            store.load()
            store.setCandidate(3, first, "First")
            store.setCandidate(3, second, "Second")
            store.setCandidateBio(3, second, "Updated")
            store.setChosenPerks(3, second, setOf("speed", "haste"))
            store.setChosenPerks(3, second, setOf("speed"))
            store.vote(3, voter, first)
            store.vote(3, voter, second)
            store.setFakeVoteAdjustment(3, second, 2)
            store.setFakeVoteAdjustment(3, second, 4)
            store.setWinner(3, first, "First")
            store.setWinner(3, second, "Second")
            store.setElectionOpenAnnounced(3, true)
            store.setMayorElectedAnnounced(3, true)
            store.setApplyBanPermanent(first, "First")
            store.setApplyBanTemp(first, "Renamed", until)
            val id = store.addRequest(3, second, "A", "Description")
            store.setRequestCommands(3, id, listOf("start"), listOf("end"))
        } finally {
            store.shutdown()
        }
        val reopened = open()
        try {
            reopened.load()
            assertEquals(second, reopened.winner(3))
            assertEquals("Second", reopened.winnerName(3))
            assertTrue(reopened.electionOpenAnnounced(3))
            assertTrue(reopened.mayorElectedAnnounced(3))
            assertEquals("Updated", reopened.candidateBio(3, second))
            assertEquals(setOf("speed"), reopened.chosenPerks(3, second))
            assertEquals(second, reopened.votedFor(3, voter))
            assertEquals(mapOf(second to 1), reopened.realVoteCounts(3))
            assertEquals(mapOf(second to 5), reopened.voteCounts(3))
            assertEquals(until, reopened.activeApplyBan(first)?.until)
            assertEquals("Renamed", reopened.activeApplyBan(first)?.lastKnownName)
            val request = reopened.listRequests(3).single()
            assertEquals(listOf("start"), request.onStart)
            assertEquals(listOf("end"), request.onEnd)
            assertEquals(request.id + 1, reopened.addRequest(3, first, "B", "Another"))
        } finally {
            reopened.shutdown()
        }
    }

    private fun withStore(
        configure: YamlConfiguration.() -> Unit = {},
        block: (SqliteMayorStore) -> Unit
    ) {
        val dataFolder = createTempDirectory("mayorsystem-sqlite-test-").toFile()
        val store = SqliteMayorStore(mockPlugin(dataFolder, configure))
        try {
            store.load()
            block(store)
        } finally {
            store.shutdown()
            dataFolder.deleteRecursively()
        }
    }

    private fun mockPlugin(
        dataFolder: File,
        configure: YamlConfiguration.() -> Unit = {}
    ): MayorPlugin {
        val config = YamlConfiguration().apply {
            set("data.store.type", "sqlite")
            set("data.store.sqlite.file", "elections.db")
            set("data.store.sqlite.async_writes", false)
            set("data.store.sqlite.strict", true)
            set("data.store.sqlite.journal_mode", "WAL")
            set("data.store.sqlite.synchronous", "NORMAL")
            set("data.store.sqlite.busy_timeout_ms", 2000)
            configure()
        }
        return mockk(relaxed = true) {
            every { this@mockk.config } returns config
            every { this@mockk.dataFolder } returns dataFolder
        }
    }
}
