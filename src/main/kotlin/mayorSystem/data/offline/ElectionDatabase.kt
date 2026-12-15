package mayorSystem.data.offline

import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.util.Properties

internal sealed interface ElectionDatabase {
    fun connect(readOnly: Boolean): Connection

    data class Sqlite(val file: Path) : ElectionDatabase {
        override fun connect(readOnly: Boolean): Connection {
            val path = file.toAbsolutePath().normalize()
            offlineCheck(Files.isRegularFile(path), "SQLite input or staging file is missing.")
            val mode = if (readOnly) "ro" else "rw"
            return configure(DriverManager.getConnection("jdbc:sqlite:${path.toUri()}?mode=$mode")) { connection ->
                connection.createStatement().use { statement ->
                    statement.execute("PRAGMA trusted_schema = OFF")
                    statement.execute("PRAGMA busy_timeout = 5000")
                    if (readOnly) statement.execute("PRAGMA query_only = ON")
                }
            }
        }
    }

    class Mysql(
        private val host: String,
        private val port: Int,
        private val database: String,
        private val user: String,
        private val password: String,
        private val local: Boolean
    ) : ElectionDatabase {
        init {
            val hostname = Regex("[A-Za-z0-9][A-Za-z0-9.-]{0,252}")
            require(if (local) host == "127.0.0.1" else hostname.matches(host)) { "Invalid MySQL host." }
            require(port in 1..65535) { "Invalid MySQL port." }
            require(Regex("[A-Za-z0-9_]{1,64}").matches(database)) { "Invalid MySQL database name." }
            require(user.isNotBlank() && password.isNotBlank()) { "MySQL credentials are required." }
        }

        override fun connect(readOnly: Boolean): Connection {
            val properties = Properties().apply {
                setProperty("user", user)
                setProperty("password", password)
                setProperty("sslMode", if (local) "DISABLED" else "VERIFY_IDENTITY")
                setProperty("allowPublicKeyRetrieval", local.toString())
                setProperty("characterEncoding", "UTF-8")
                setProperty("tinyInt1isBit", "false")
                setProperty("useCursorFetch", "true")
                setProperty("connectTimeout", "5000")
                setProperty("socketTimeout", "60000")
            }
            return configure(DriverManager.getConnection("jdbc:mysql://$host:$port/$database", properties)) { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT GET_LOCK(SHA2(CONCAT('mayorsystem.offline:', DATABASE()), 256), 0)")
                        .use { result ->
                            offlineCheck(result.next() && result.getInt(1) == 1,
                                "Another offline operation holds the MySQL database lock.")
                        }
                    statement.execute("SET SESSION sql_mode = 'STRICT_ALL_TABLES,NO_ENGINE_SUBSTITUTION'")
                    statement.execute("SET SESSION innodb_lock_wait_timeout = 5, lock_wait_timeout = 5")
                }
                connection.transactionIsolation = Connection.TRANSACTION_REPEATABLE_READ
                connection.isReadOnly = readOnly
            }
        }
    }
}

private inline fun configure(connection: Connection, setup: (Connection) -> Unit): Connection {
    try {
        setup(connection)
        return connection
    } catch (failure: Exception) {
        try {
            connection.close()
        } catch (closing: Exception) {
            failure.addSuppressed(closing)
        }
        throw failure
    }
}
