package mayorSystem.data.offline

import mayorSystem.data.store.ElectionSchema
import org.junit.jupiter.api.io.TempDir
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OfflineElectionDataTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `legacy rollback waits for term cleanup to finish`() {
        val source = seedSqlite(extended = false)
        connectSqlite(source.file).use { db ->
            db.createStatement().use {
                it.executeUpdate("INSERT INTO meta VALUES ('mayorsystem.pending_cleanup', '0:claimed')")
            }
        }
        val snapshot = directory.resolve("partial.sqlite")
        val report = OfflineElectionData.backup(source, snapshot)
        assertEquals(report, OfflineElectionData.verify(snapshot))
        assertFailsWith<OfflineFailure> { OfflineElectionData.verify(snapshot, forRollback = true) }
    }

    @Test
    fun `legacy snapshots restore and can be expanded without changing old rows`() {
        val source = seedSqlite(extended = false)
        val snapshot = directory.resolve("legacy.sqlite")
        val destination = ElectionDatabase.Sqlite(directory.resolve("upgraded.db"))
        val original = OfflineElectionData.backup(source, snapshot)
        assertEquals(original, OfflineElectionData.restore(snapshot, destination))

        connectSqlite(destination.file).use { connection ->
            val legacy = rows(connection)
            ElectionSchema.initializeSqlite(connection)
            assertEquals(legacy, rows(connection))
            connection.createStatement().use { statement ->
                statement.executeUpdate("UPDATE candidates SET bio = 'older writer'")
                val a = UUID.randomUUID()
                val b = UUID.randomUUID()
                val voter = UUID.randomUUID()
                val start = "2026-06-01T00:00:00Z"
                val end = "2026-06-02T00:00:00Z"
                statement.executeUpdate("INSERT INTO runoff_rounds VALUES (1, '$start', '$end', 0)")
                statement.executeUpdate("INSERT INTO runoff_finalists VALUES (1, '$a'), (1, '$b')")
                statement.executeUpdate("INSERT INTO runoff_votes VALUES (1, '$voter', '$a')")
                statement.executeUpdate("INSERT INTO endorsements VALUES (1, '$voter', '$b')")
                statement.executeUpdate("UPDATE terms SET winner_name = 'old writer updated term' WHERE term = 1")
            }
        }

        val extendedSnapshot = directory.resolve("extended.sqlite")
        val restored = ElectionDatabase.Sqlite(directory.resolve("extended.db"))
        val extended = OfflineElectionData.backup(destination, extendedSnapshot)
        assertEquals(original.rows + 5, extended.rows)
        assertFailsWith<OfflineFailure> { OfflineElectionData.verify(extendedSnapshot, forRollback = true) }
        assertEquals(extended, OfflineElectionData.restore(extendedSnapshot, restored))
        assertEquals(extended, OfflineElectionData.backup(restored, directory.resolve("verified.sqlite")))
    }

    @Test
    fun `all election rows survive a snapshot and restore and the restored backend can write`() {
        val source = seedSqlite()
        val snapshot = directory.resolve("backup #1.sqlite")
        val restored = directory.resolve("restored.db")
        val original = Files.readAllBytes(source.file)

        val before = OfflineElectionData.backup(source, snapshot)
        assertEquals(11L, before.rows)
        assertEquals(before, OfflineElectionData.verify(snapshot))
        assertEquals(before, OfflineElectionData.verify(snapshot, forRollback = true))
        assertEquals(before, OfflineElectionData.restore(snapshot, ElectionDatabase.Sqlite(restored)))
        assertContentEquals(original, Files.readAllBytes(source.file))
        connectSqlite(source.file).use { old ->
            connectSqlite(restored).use { current ->
                assertEquals(rows(old), rows(current))
                current.createStatement().use { it.executeUpdate("UPDATE candidates SET bio = 'new write'") }
            }
        }

        val rollbackSnapshot = directory.resolve("after-new-write.sqlite")
        val rollback = directory.resolve("rollback.db")
        OfflineElectionData.backup(ElectionDatabase.Sqlite(restored), rollbackSnapshot)
        OfflineElectionData.restore(rollbackSnapshot, ElectionDatabase.Sqlite(rollback))
        connectSqlite(rollback).use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT bio FROM candidates").use {
                    assertTrue(it.next())
                    assertEquals("new write", it.getString(1))
                }
            }
        }
    }

    @Test
    fun `noncanonical candidate references cannot leave persistent votes after removal`() {
        val source = seedSqlite()
        connectSqlite(source.file).use { db ->
            db.createStatement().use {
                it.executeUpdate("UPDATE votes SET candidate_uuid = 'AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA'")
            }
        }
        val snapshot = directory.resolve("backup.sqlite")
        val target = directory.resolve("restored.db")
        OfflineElectionData.backup(source, snapshot)
        val error = assertFailsWith<OfflineFailure> {
            OfflineElectionData.restore(snapshot, ElectionDatabase.Sqlite(target))
        }
        assertTrue("votes.candidate_uuid" in error.message.orEmpty())
        assertFalse(Files.exists(target))
    }

    @Test
    fun `noncanonical voter keys can be archived but cannot split a ballot on restore`() {
        val source = seedSqlite()
        connectSqlite(source.file).use { db ->
            db.createStatement().use {
                it.executeUpdate("UPDATE votes SET voter_uuid = 'AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA'")
            }
        }
        val snapshot = directory.resolve("backup.sqlite")
        val target = directory.resolve("restored.db")
        val report = OfflineElectionData.backup(source, snapshot)
        assertEquals(report, OfflineElectionData.verify(snapshot))
        val error = assertFailsWith<OfflineFailure> {
            OfflineElectionData.restore(snapshot, ElectionDatabase.Sqlite(target))
        }
        assertTrue("votes.voter_uuid" in error.message.orEmpty())
        assertFalse(Files.exists(target))
    }

    @Test
    fun `destinations with orphaned SQLite files are left untouched`() {
        val source = seedSqlite()
        val snapshot = directory.resolve("backup.sqlite")
        OfflineElectionData.backup(source, snapshot)
        for (suffix in listOf("-wal", "-shm", "-journal")) {
            val target = directory.resolve("restored$suffix.db")
            val leftover = directory.resolve("$target$suffix")
            Files.writeString(leftover, "preserve")
            assertFailsWith<OfflineFailure> { OfflineElectionData.backup(source, target) }
            assertFailsWith<OfflineFailure> { OfflineElectionData.restore(snapshot, ElectionDatabase.Sqlite(target)) }
            assertFalse(Files.exists(target))
            assertEquals("preserve", Files.readString(leftover))
        }
    }

    @Test
    fun `a backup cannot overwrite a linked destination`() {
        val target = Files.writeString(directory.resolve("existing.db"), "untouched")
        val output = directory.resolve("backup.sqlite")
        try {
            Files.createSymbolicLink(output, target)
        } catch (failure: java.nio.file.FileSystemException) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, failure.reason)
        }
        val source = seedSqlite()
        assertFailsWith<IllegalStateException> { OfflineElectionData.backup(source, output) }
        assertTrue(Files.isSymbolicLink(output))
        assertEquals("untouched", Files.readString(target))
    }

    @Test
    fun `existing files and uninitialized sources are preserved`() {
        val source = seedSqlite()
        val snapshot = directory.resolve("backup.sqlite")
        OfflineElectionData.backup(source, snapshot)
        val original = Files.readAllBytes(snapshot)
        assertFailsWith<IllegalStateException> { OfflineElectionData.backup(source, snapshot) }
        assertFailsWith<IllegalStateException> { OfflineElectionData.restore(snapshot, source) }
        assertContentEquals(original, Files.readAllBytes(snapshot))

        val missing = directory.resolve("missing.db")
        val output = directory.resolve("should-not-exist.sqlite")
        assertFailsWith<IllegalStateException> {
            OfflineElectionData.backup(ElectionDatabase.Sqlite(missing), output)
        }
        assertFalse(missing.exists())
        assertFalse(output.exists())
    }

    @Test
    fun `changed data and unknown snapshot formats are rejected before opening the target`() {
        val source = seedSqlite()
        val snapshot = directory.resolve("backup.sqlite")
        val target = ElectionDatabase.Sqlite(directory.resolve("target.db"))
        OfflineElectionData.backup(source, snapshot)
        connectSqlite(snapshot).use {
            it.createStatement().use { statement -> statement.executeUpdate("UPDATE candidates SET bio = 'changed'") }
        }
        assertFailsWith<IllegalStateException> { OfflineElectionData.restore(snapshot, target) }
        assertFalse(target.file.exists())

        connectSqlite(snapshot).use {
            it.createStatement().use { statement -> statement.execute("PRAGMA user_version = 2") }
        }
        assertFailsWith<IllegalStateException> { OfflineElectionData.verify(snapshot) }
    }

    @Test
    fun `extra columns and malformed identity cannot silently disappear`() {
        val source = seedSqlite()
        val output = directory.resolve("rejected.sqlite")
        connectSqlite(source.file).use {
            it.createStatement().use { statement ->
                statement.executeUpdate("UPDATE votes SET voter_uuid = '1-1-1-1-1'")
            }
        }
        assertFailsWith<IllegalStateException> { OfflineElectionData.backup(source, output) }
        assertFalse(output.exists())

        connectSqlite(source.file).use {
            it.createStatement().use { statement -> statement.execute("ALTER TABLE votes ADD COLUMN unknown TEXT") }
        }
        val error = assertFailsWith<IllegalStateException> { OfflineElectionData.backup(source, output) }
        assertTrue(error.message.orEmpty().contains("columns"))
        assertFalse(output.exists())
    }

    @Test
    fun `mysql round trip retains rows and rejects populated targets and interrupted inserts`() {
        val port = System.getenv("MAYORSYSTEM_TEST_MYSQL_PORT")?.toIntOrNull()
        org.junit.jupiter.api.Assumptions.assumeTrue(port != null, "Requires an isolated loopback MySQL fixture")
        val password = checkNotNull(System.getenv("MAYORSYSTEM_TEST_MYSQL_PASSWORD"))
        val mysql = ElectionDatabase.Mysql("127.0.0.1", checkNotNull(port), "mayor_restore", "parity", password, true)
        val failure = ElectionDatabase.Mysql("127.0.0.1", port, "mayor_failed", "parity", password, true)
        val source = seedSqlite()
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        val voter = UUID.randomUUID()
        val ruleTables = listOf("runoff_rounds", "runoff_finalists", "runoff_votes", "endorsements", "vacated_winners")
        connectSqlite(source.file).use { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate("INSERT INTO candidates (term, uuid, name, status) VALUES (2, '$first', 'A', 'ACTIVE'), (2, '$second', 'B', 'ACTIVE')")
                statement.executeUpdate("INSERT INTO runoff_rounds VALUES (2, '2026-06-01T00:00:00Z', '2026-06-02T00:00:00Z', 0)")
                statement.executeUpdate("INSERT INTO runoff_finalists VALUES (2, '$first'), (2, '$second')")
                statement.executeUpdate("INSERT INTO runoff_votes VALUES (2, '$voter', '$first')")
                statement.executeUpdate("INSERT INTO endorsements VALUES (2, '$voter', '$second')")
                statement.executeUpdate("INSERT INTO vacated_winners VALUES (0, '$first')")
            }
        }
        val snapshot = directory.resolve("backup.sqlite")
        val fromMysql = directory.resolve("from-mysql.sqlite")
        val restored = directory.resolve("loop.db")

        val before = OfflineElectionData.backup(source, snapshot)
        assertEquals(before, OfflineElectionData.restore(snapshot, mysql))
        assertFailsWith<IllegalStateException> { OfflineElectionData.restore(snapshot, mysql) }
        assertEquals(before, OfflineElectionData.backup(mysql, fromMysql))
        assertEquals(before, OfflineElectionData.restore(fromMysql, ElectionDatabase.Sqlite(restored)))
        connectSqlite(source.file).use { old ->
            connectSqlite(restored).use { current -> assertEquals(rows(old), rows(current)) }
        }

        connectSqlite(source.file).use { connection ->
            connection.prepareStatement("UPDATE requests SET title = ?").use {
                it.setString(1, "x".repeat(129))
                it.executeUpdate()
            }
        }
        val oversized = directory.resolve("oversized.sqlite")
        OfflineElectionData.backup(source, oversized)
        assertFailsWith<SQLException> { OfflineElectionData.restore(oversized, failure) }
        failure.connect(readOnly = true).use { connection ->
            for (table in tables + ruleTables) {
                connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT COUNT(*) FROM `$table`").use {
                        assertTrue(it.next())
                        assertEquals(0, it.getInt(1), table)
                    }
                }
            }
        }

        mysql.connect(readOnly = false).use { connection ->
            connection.createStatement().use { it.executeUpdate("INSERT INTO terms (term, winner_name) VALUES (9, 'new write')") }
        }
        val afterMysqlWrite = directory.resolve("after-mysql-write.sqlite")
        val sqliteRollback = directory.resolve("mysql-rollback.db")
        assertEquals(before.rows + 1, OfflineElectionData.backup(mysql, afterMysqlWrite).rows)
        OfflineElectionData.restore(afterMysqlWrite, ElectionDatabase.Sqlite(sqliteRollback))
        connectSqlite(sqliteRollback).use { connection ->
            assertTrue(rows(connection).getValue("terms").contains(listOf("9", null, "new write")))
        }

        failure.connect(readOnly = false).use { connection ->
            connection.createStatement().use {
                it.execute("ALTER TABLE votes ADD COLUMN unseen VARCHAR(16) INVISIBLE")
            }
        }
        assertFailsWith<IllegalStateException> {
            OfflineElectionData.backup(failure, directory.resolve("rejected-mysql.sqlite"))
        }
    }

    @Test
    fun `competing backups publish at most one verified file`() {
        val source = seedSqlite()
        val output = directory.resolve("contended.sqlite")
        val ready = CountDownLatch(1)
        Executors.newFixedThreadPool(2).use { executor ->
            val attempts = List(2) {
                executor.submit<Result<OfflineElectionData.Report>> {
                    assertTrue(ready.await(10, TimeUnit.SECONDS))
                    runCatching { OfflineElectionData.backup(source, output) }
                }
            }
            ready.countDown()
            val results = attempts.map { it.get(15, TimeUnit.SECONDS) }
            assertEquals(1, results.count { it.isSuccess })
            val failure = results.single { it.isFailure }.exceptionOrNull()
            assertTrue(failure is OfflineFailure || failure is FileAlreadyExistsException)
            assertEquals(results.single { it.isSuccess }.getOrThrow(), OfflineElectionData.verify(output))
        }
    }

    private fun seedSqlite(extended: Boolean = true): ElectionDatabase.Sqlite {
        val path = directory.resolve("source #.db")
        val candidate = UUID.randomUUID().toString()
        val voter = UUID.randomUUID().toString()
        connectSqlite(path).use { connection ->
            ElectionSchema.initializeSqlite(connection, includeElectionRules = extended)
            connection.createStatement().use {
                it.executeUpdate("INSERT INTO meta VALUES ('future_key', 'value'), ('optional', NULL)")
                it.executeUpdate("INSERT INTO terms VALUES (1, '$candidate', 'Winner'), (2, NULL, NULL)")
                it.executeUpdate("INSERT INTO term_flags VALUES (1, 1, NULL)")
                it.executeUpdate("INSERT INTO candidate_perks VALUES (1, '$candidate', 'maire-𝄞')")
                it.executeUpdate("INSERT INTO votes VALUES (1, '$voter', '$candidate')")
                it.executeUpdate("INSERT INTO fake_votes VALUES (1, '$candidate', 42)")
                it.executeUpdate("INSERT INTO apply_bans VALUES ('$voter', 'Banned', 0, NULL, '2025-01-01T00:00:00Z')")
            }
            connection.prepareStatement("INSERT INTO candidates VALUES (1, ?, ?, 'APPROVED', ?, ?, 1, 0)").use {
                it.setString(1, candidate)
                it.setString(2, "D'Angelo")
                it.setString(3, "2025-01-01T00:00:00Z")
                it.setString(4, "Maire 🗳️\n''; \u0000")
                it.executeUpdate()
            }
            connection.prepareStatement("INSERT INTO requests VALUES (1, 22, ?, ?, '', 'PENDING', ?, NULL, ?)").use {
                it.setString(1, candidate)
                it.setString(2, "次の選挙 🗳️")
                it.setString(3, "2025-01-01T00:00:00Z")
                it.setString(4, "say saved\nsay 'also saved'")
                it.executeUpdate()
            }
        }
        return ElectionDatabase.Sqlite(path)
    }

    private fun connectSqlite(path: Path): Connection = DriverManager.getConnection("jdbc:sqlite:$path")

    private fun rows(connection: Connection): Map<String, Set<List<String?>>> = tables.associateWith { table ->
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT * FROM `$table`").use { result ->
                buildSet {
                    while (result.next()) add((1..result.metaData.columnCount).map(result::getString))
                }
            }
        }
    }

    private companion object {
        val tables = listOf(
            "meta", "terms", "term_flags", "candidates", "candidate_perks", "votes", "fake_votes", "requests", "apply_bans"
        )
    }
}
