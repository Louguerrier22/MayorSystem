package mayorSystem.data.offline

import mayorSystem.data.store.ElectionSchema
import java.io.DataOutputStream
import java.io.OutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.WRITE
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.sql.Connection
import java.sql.ResultSet
import java.util.HexFormat
import java.util.UUID

internal object OfflineElectionData {
    private const val APPLICATION_ID = 0x4D41594F
    private const val LEGACY_VERSION = 1
    private const val RULES_VERSION = 2
    private const val MANIFEST = "snapshot_digest"
    private const val MAX_TEXT_CHARS = 16 * 1024 * 1024
    private val hex = HexFormat.of()

    data class Report(val rows: Long, val sha256: String)

    fun backup(source: ElectionDatabase, output: Path): Report = publishFile(output) { staging ->
        val expected = source.connect(readOnly = true).use { input ->
            input.transaction {
                val schema = validateSchema(input, mysql = source is ElectionDatabase.Mysql)
                val extended = schema == rulesTables && rulesTables.drop(legacyTables.size).any { table ->
                    input.select("SELECT 1 FROM ${quote(table.name)} LIMIT 1") { it.next() }
                }
                val tables = if (extended) rulesTables else legacyTables
                ElectionDatabase.Sqlite(staging).connect(readOnly = false).use { target ->
                    target.transaction {
                        ElectionSchema.initializeSqlite(target, includeElectionRules = extended)
                        val report = scan(input, tables, mysql = source is ElectionDatabase.Mysql, target)
                        target.createStatement().use {
                            it.execute("PRAGMA application_id = $APPLICATION_ID")
                            it.execute("PRAGMA user_version = ${if (extended) RULES_VERSION else LEGACY_VERSION}")
                            it.execute("CREATE TABLE $MANIFEST (sha256 TEXT NOT NULL)")
                        }
                        target.prepareStatement("INSERT INTO $MANIFEST VALUES (?)").use {
                            it.setString(1, report.sha256)
                            it.executeUpdate()
                        }
                        report
                    }
                }
            }
        }
        offlineCheck(verify(staging) == expected, "Snapshot contents differ from the source.")
        expected
    }

    fun verify(snapshot: Path, forRollback: Boolean = false): Report =
        ElectionDatabase.Sqlite(snapshot).connect(readOnly = true).use { input ->
            input.transaction {
                val (report, tables) = validateSnapshot(input, restoring = forRollback)
                offlineCheck(!forRollback || (tables == legacyTables &&
                    input.scalar("SELECT COUNT(*) FROM meta WHERE `key`='mayorsystem.pending_cleanup'") == "0"),
                    "This snapshot contains election records that older versions cannot read. Keep the current version.")
                report
            }
        }

    fun restore(snapshot: Path, destination: ElectionDatabase): Report =
        ElectionDatabase.Sqlite(snapshot).connect(readOnly = true).use { input ->
            input.transaction {
                val (expected, tables) = validateSnapshot(input, restoring = true)
                when (destination) {
                    is ElectionDatabase.Sqlite -> publishFile(destination.file) { staging ->
                        restoreData(input, ElectionDatabase.Sqlite(staging), expected, tables)
                        ElectionDatabase.Sqlite(staging).connect(readOnly = true).use { restored ->
                            restored.transaction {
                                validateSchema(restored, mysql = false, expectedTables = tables)
                                offlineCheck(scan(restored, tables, mysql = false) == expected, "Restored SQLite data differs.")
                            }
                        }
                        expected
                    }

                    is ElectionDatabase.Mysql -> {
                        restoreData(input, destination, expected, tables)
                        expected
                    }
                }
            }
        }

    private fun restoreData(input: Connection, destination: ElectionDatabase, expected: Report, tables: List<Table>) {
        val extended = tables == rulesTables
        val mysql = destination is ElectionDatabase.Mysql
        destination.connect(readOnly = false).use { target ->
            if (mysql) {
                offlineCheck(tableKinds(target, mysql = true).isEmpty(), "The MySQL destination must be an empty database.")
                ElectionSchema.initializeMysql(target, includeElectionRules = extended)
            }
            target.transaction {
                if (!mysql) ElectionSchema.initializeSqlite(target, includeElectionRules = extended)
                validateSchema(target, mysql, expectedTables = tables)
                if (mysql) {
                    for (table in tables) {
                        target.select("SELECT 1 FROM ${quote(table.name)} LIMIT 1 FOR UPDATE") {
                            offlineCheck(!it.next(), "The MySQL destination already contains election rows.")
                        }
                    }
                }
                val copied = scan(input, tables, mysql = false, target)
                offlineCheck(copied == expected, "Snapshot contents changed during restore.")
                offlineCheck(scan(target, tables, mysql) == expected, "Restored data differs. The restore was rolled back.")
            }
        }
    }

    private fun validateSnapshot(input: Connection, restoring: Boolean = false): Pair<Report, List<Table>> {
        val marker = input.scalar("PRAGMA application_id")
        val tables = when (input.scalar("PRAGMA user_version")) {
            LEGACY_VERSION.toString() -> legacyTables
            RULES_VERSION.toString() -> rulesTables
            else -> throw OfflineFailure("This file is not a supported MayorSystem election snapshot.")
        }
        offlineCheck(marker == APPLICATION_ID.toString(), "This file is not a supported MayorSystem election snapshot.")
        validateSchema(input, mysql = false, snapshot = true, expectedTables = tables)
        val saved = input.scalar("SELECT sha256 FROM $MANIFEST")
        val verified = scan(input, tables, mysql = false, requireCanonicalIds = restoring)
        offlineCheck(verified.sha256 == saved, "Snapshot checksum does not match its election data.")
        return verified to tables
    }

    private fun validateSchema(
        connection: Connection, mysql: Boolean, snapshot: Boolean = false, expectedTables: List<Table>? = null
    ): List<Table> {
        val kinds = tableKinds(connection, mysql)
        val tables = expectedTables ?: if (kinds.keys == legacyTables.map { it.name }.toSet()) legacyTables else rulesTables
        val expected = tables.mapTo(mutableSetOf()) { it.name }
        if (snapshot) expected += MANIFEST
        offlineCheck(kinds.keys == expected && kinds.values.all { it == if (mysql) "InnoDB" else "table" },
            "The database does not contain exactly the supported election tables.")
        if (!mysql) {
            offlineCheck(connection.scalar("PRAGMA encoding") == "UTF-8", "The SQLite encoding must be UTF-8.")
            offlineCheck(connection.scalar("PRAGMA integrity_check") == "ok", "SQLite integrity check failed.")
            connection.select("SELECT 1 FROM sqlite_schema WHERE type = 'trigger' LIMIT 1") {
                offlineCheck(!it.next(), "The SQLite database has unexpected triggers.")
            }
        } else {
            connection.select("SELECT 1 FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA = DATABASE() LIMIT 1") {
                offlineCheck(!it.next(), "The MySQL database has unexpected triggers.")
            }
        }
        for (table in tables) {
            val name = quote(table.name)
            val columns = if (mysql) {
                connection.prepareStatement(
                    "SELECT COLUMN_NAME FROM information_schema.COLUMNS " +
                        "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? ORDER BY ORDINAL_POSITION"
                ).use { statement ->
                    statement.setString(1, table.name)
                    statement.executeQuery().use { result ->
                        buildList { while (result.next()) add(result.getString(1)) }
                    }
                }
            } else {
                connection.select("PRAGMA table_xinfo($name)") { result ->
                    buildList { while (result.next()) add(result.getString("name")) }
                }
            }
            offlineCheck(columns == table.columns.map { it.name }, "Unexpected columns in ${table.name}.")
        }
        if (snapshot) {
            connection.select("PRAGMA table_xinfo($MANIFEST)") { result ->
                offlineCheck(result.next() && result.getString("name") == "sha256" && !result.next(),
                    "Unexpected columns in the snapshot manifest.")
            }
        }
        return tables
    }

    private fun tableKinds(connection: Connection, mysql: Boolean): Map<String, String> = if (mysql) {
        connection.select(
            "SELECT TABLE_NAME, ENGINE FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE()"
        ) { result ->
            buildMap { while (result.next()) put(result.getString(1), result.getString(2).orEmpty()) }
        }
    } else {
        connection.select("PRAGMA table_list") { result ->
            buildMap {
                while (result.next()) {
                    val name = result.getString("name")
                    if (result.getString("schema") == "main" && name !in sqliteInternalTables) {
                        put(name, result.getString("type"))
                    }
                }
            }
        }
    }

    private fun scan(
        input: Connection,
        tables: List<Table>,
        mysql: Boolean,
        target: Connection? = null,
        requireCanonicalIds: Boolean = false
    ): Report {
        val digest = MessageDigest.getInstance("SHA-256")
        val encoded = DataOutputStream(DigestOutputStream(OutputStream.nullOutputStream(), digest))
        var rows = 0L
        for (table in tables) {
            val columns = table.columns.joinToString(", ") { quote(it.name) }
            val order = table.keys.joinToString(", ") { column ->
                val key = quote(column.name)
                when {
                    column.kind == Kind.INTEGER -> key
                    mysql -> "CAST(CONVERT($key USING utf8mb4) AS BINARY)"
                    else -> "$key COLLATE BINARY"
                }
            }
            val placeholders = List(table.columns.size) { "?" }.joinToString(", ")
            val name = quote(table.name)
            encoded.writeUTF(table.name)
            target?.prepareStatement("INSERT INTO $name ($columns) VALUES ($placeholders)").use { insert ->
                input.prepareStatement("SELECT $columns FROM $name ORDER BY $order").use { query ->
                    if (mysql) query.fetchSize = 256
                    query.executeQuery().use { result ->
                        while (result.next()) {
                            rows++
                            encoded.writeBoolean(true)
                            table.columns.forEachIndexed { index, column ->
                                val position = index + 1
                                val value = result.getObject(position)
                                encodeCell(encoded, table, column, value)
                                if (requireCanonicalIds && column.kind == Kind.UUID && value != null) {
                                    offlineCheck(value is String && value == value.lowercase(),
                                        "Restore requires lowercase UUIDs in ${table.name}.${column.name}.")
                                }
                                insert?.setObject(position, value)
                            }
                            if (insert != null) {
                                offlineCheck(insert.executeUpdate() == 1 && insert.warnings == null,
                                    "The destination declined or converted an election row.")
                            }
                        }
                    }
                }
            }
            encoded.writeBoolean(false)
        }
        return Report(rows, hex.formatHex(digest.digest()))
    }

    private fun encodeCell(encoded: DataOutputStream, table: Table, column: Column, value: Any?) {
        encoded.writeBoolean(value != null)
        if (value == null) {
            offlineCheck(column.nullable && column !in table.keys, "Unexpected null in ${table.name}.${column.name}.")
            return
        }
        when (column.kind) {
            Kind.INTEGER -> {
                offlineCheck(value is Byte || value is Short || value is Int || value is Long,
                    "Invalid integer in ${table.name}.${column.name}.")
                val integer = (value as Number).toLong()
                offlineCheck(integer in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong(),
                    "Integer outside the supported range in ${table.name}.${column.name}.")
                encoded.writeInt(integer.toInt())
            }

            Kind.TEXT, Kind.UUID -> {
                offlineCheck(value is String && value.length <= MAX_TEXT_CHARS,
                    "Invalid or oversized text in ${table.name}.${column.name}.")
                val text = value as String
                if (column.kind == Kind.UUID) {
                    val uuid = runCatching { UUID.fromString(text) }.getOrNull()
                    offlineCheck(uuid != null && uuid.toString().equals(text, ignoreCase = true),
                        "Invalid UUID in ${table.name}.${column.name}.")
                }
                val bytes = text.toByteArray(Charsets.UTF_8)
                encoded.writeInt(bytes.size)
                encoded.write(bytes)
            }
        }
    }

    private fun requireUnusedDestination(path: Path) {
        for (suffix in listOf("", "-journal", "-wal", "-shm")) {
            offlineCheck(Files.notExists(path.resolveSibling("${path.fileName}$suffix"), NOFOLLOW_LINKS),
                "The destination file or a SQLite journal already exists.")
        }
    }

    private fun publishFile(output: Path, writeAndVerify: (Path) -> Report): Report {
        val absolute = output.toAbsolutePath().normalize()
        val parent = absolute.parent ?: throw OfflineFailure("Choose a destination file in an existing directory.")
        val path = parent.toRealPath().resolve(absolute.fileName)
        requireUnusedDestination(path)
        val staging = Files.createTempFile(path.parent, ".mayorsystem-", ".sqlite")
        try {
            val report = writeAndVerify(staging)
            FileChannel.open(staging, WRITE).use { it.force(true) }
            requireUnusedDestination(path)
            Files.createLink(path, staging)
            return report
        } finally {
            Files.deleteIfExists(staging)
        }
    }

    private fun Connection.scalar(sql: String): String = select(sql) {
        offlineCheck(it.next(), "Missing database validation value.")
        val value = it.getString(1)
        offlineCheck(value != null && !it.next(), "Unexpected database validation values.")
        value
    }

    private inline fun <T> Connection.select(sql: String, read: (ResultSet) -> T): T =
        createStatement().use { statement -> statement.executeQuery(sql).use(read) }

    private inline fun <T> Connection.transaction(action: () -> T): T {
        autoCommit = false
        try {
            val result = action()
            commit()
            return result
        } catch (failure: Exception) {
            try {
                rollback()
            } catch (rollbackFailure: Exception) {
                failure.addSuppressed(rollbackFailure)
            }
            throw failure
        }
    }

    private enum class Kind { INTEGER, TEXT, UUID }

    private data class Column(val name: String, val kind: Kind, val nullable: Boolean = true)

    private class Table(val name: String, keySize: Int, vararg columns: Column) {
        val columns = columns.toList()
        val keys = this.columns.take(keySize)
    }

    private fun int(name: String, nullable: Boolean = true) = Column(name, Kind.INTEGER, nullable)
    private fun text(name: String) = Column(name, Kind.TEXT)
    private fun uuid(name: String) = Column(name, Kind.UUID)
    private fun quote(identifier: String) = "`$identifier`"

    private val sqliteInternalTables = setOf("sqlite_schema", "sqlite_stat1", "sqlite_stat4")
    private val legacyTables = listOf(
        Table("meta", 1, text("key"), text("value")),
        Table("terms", 1, int("term"), uuid("winner_uuid"), text("winner_name")),
        Table("term_flags", 1, int("term"), int("election_open_announced"), int("mayor_elected_announced")),
        Table(
            "candidates", 2, int("term"), uuid("uuid"), text("name"), text("status"), text("applied_at"),
            text("bio"), int("perks_locked"), int("stepdown")
        ),
        Table("candidate_perks", 3, int("term"), uuid("uuid"), text("perk_id")),
        Table("votes", 2, int("term"), uuid("voter_uuid"), uuid("candidate_uuid")),
        Table("fake_votes", 2, int("term"), uuid("candidate_uuid"), int("amount", nullable = false)),
        Table(
            "requests", 2, int("term"), int("id"), uuid("candidate_uuid"), text("title"), text("description"),
            text("status"), text("created_at"), text("on_start"), text("on_end")
        ),
        Table("apply_bans", 1, uuid("uuid"), text("name"), int("permanent"), text("until"), text("created_at"))
    )
    private val rulesTables = legacyTables + listOf(
        Table("runoff_rounds", 1, int("term"), Column("opens_at", Kind.TEXT, false), Column("closes_at", Kind.TEXT, false), int("settled", nullable = false)),
        Table("runoff_finalists", 2, int("term"), uuid("candidate_uuid")),
        Table("runoff_votes", 2, int("term"), uuid("voter_uuid"), Column("candidate_uuid", Kind.UUID, false)),
        Table("endorsements", 2, int("term"), uuid("endorser_uuid"), Column("candidate_uuid", Kind.UUID, false)),
        Table("vacated_winners", 1, int("term"), Column("winner_uuid", Kind.UUID, false))
    )
}

internal class OfflineFailure(message: String) : IllegalStateException(message)

internal fun offlineCheck(condition: Boolean, message: String) {
    if (!condition) throw OfflineFailure(message)
}
