package mayorSystem.data.offline

import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Path
import java.sql.SQLException
import kotlin.system.exitProcess

object ElectionStorageTool {
    private val usage = """
        MayorSystem offline election storage (Java 21+)

        backup --offline sqlite <source.db> <snapshot.sqlite>
        backup --offline mysql <host> <port> <database> <snapshot.sqlite>
        restore --offline <snapshot.sqlite> sqlite <new-target.db>
        restore --offline <snapshot.sqlite> mysql <host> <port> <empty-database>
        verify <snapshot.sqlite>
        verify-rollback <snapshot.sqlite>

        Before downgrading, verify-rollback must pass. Restore to a fresh destination.

        --offline confirms that all servers using the source or destination are stopped.
        MySQL uses MAYORSYSTEM_MYSQL_USER and prompts for a password. For unattended
        use, supply MAYORSYSTEM_MYSQL_PASSWORD in the process environment.
        Substitute mysql-local for mysql to connect without TLS to 127.0.0.1 only.
    """.trimIndent()

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.contentEquals(arrayOf("--help"))) {
            println(usage)
            return
        }
        try {
            val report = run(args.toList())
            println("Verified ${report.rows} election rows. SHA-256: ${report.sha256}")
        } catch (failure: OfflineFailure) {
            fail(checkNotNull(failure.message))
        } catch (failure: SQLException) {
            val state = failure.sqlState?.takeIf { Regex("[A-Z0-9]{5}").matches(it) } ?: "unknown"
            fail("Database operation failed (SQLState $state, code ${failure.errorCode}). Check connectivity, permissions and storage limits.")
        } catch (_: FileAlreadyExistsException) {
            fail("The destination file already exists.")
        } catch (_: IOException) {
            fail("File operation failed. Check the path, free space, permissions and hard-link support.")
        } catch (_: UnsupportedOperationException) {
            fail("The destination filesystem must support hard links.")
        } catch (_: IllegalArgumentException) {
            fail("Invalid path or database settings.")
        }
    }

    private fun run(args: List<String>): OfflineElectionData.Report {
        return when (args.firstOrNull()) {
            "backup" -> {
                requireOffline(args)
                offlineCheck(args.size >= 5, usage)
                OfflineElectionData.backup(endpoint(args.subList(2, args.lastIndex)), Path.of(args.last()))
            }

            "restore" -> {
                requireOffline(args)
                offlineCheck(args.size >= 5, usage)
                OfflineElectionData.restore(Path.of(args[2]), endpoint(args.drop(3)))
            }

            "verify", "verify-rollback" -> {
                offlineCheck(args.size == 2, usage)
                OfflineElectionData.verify(Path.of(args[1]), forRollback = args.first() == "verify-rollback")
            }

            else -> throw OfflineFailure(usage)
        }
    }

    private fun requireOffline(args: List<String>) {
        offlineCheck(args.getOrNull(1) == "--offline", "Stop all source and destination servers first, then pass --offline.")
    }

    private fun endpoint(args: List<String>): ElectionDatabase = when (args.firstOrNull()) {
        "sqlite" -> {
            offlineCheck(args.size == 2, usage)
            ElectionDatabase.Sqlite(Path.of(args[1]))
        }

        "mysql", "mysql-local" -> {
            offlineCheck(args.size == 4, usage)
            val port = args[2].toIntOrNull() ?: throw OfflineFailure("Invalid MySQL port.")
            val user = System.getenv("MAYORSYSTEM_MYSQL_USER")?.takeIf(String::isNotBlank)
                ?: throw OfflineFailure("Set MAYORSYSTEM_MYSQL_USER before connecting.")
            ElectionDatabase.Mysql(args[1], port, args[3], user, password(), local = args[0] == "mysql-local")
        }

        else -> throw OfflineFailure(usage)
    }

    private fun password(): String {
        System.getenv("MAYORSYSTEM_MYSQL_PASSWORD")?.let { return it }
        val console = System.console() ?: throw OfflineFailure("Set MAYORSYSTEM_MYSQL_PASSWORD in the process environment or use a terminal.")
        val password = console.readPassword("MySQL password: ") ?: throw OfflineFailure("A MySQL password is required.")
        return try {
            String(password)
        } finally {
            password.fill('\u0000')
        }
    }

    private fun fail(message: String): Nothing {
        System.err.println(message)
        exitProcess(1)
    }
}
