package mayorSystem.data.store

import com.zaxxer.hikari.HikariDataSource
import io.mockk.every
import io.mockk.verifyOrder
import java.sql.Connection
import java.sql.SQLException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.assertTrue
import io.mockk.mockk
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertFailsWith
import mayorSystem.MayorPlugin
import org.bukkit.configuration.file.YamlConfiguration

class MysqlMayorStoreTest {

    @Test
    fun `mysql load rejects placeholder credentials before connecting`() {
        val dataFolder = createTempDirectory("mayorsystem-mysql-test-").toFile()
        val store = MysqlMayorStore(mockPlugin(dataFolder))

        try {
            assertFailsWith<IllegalStateException> {
                store.load()
            }
        } finally {
            store.shutdown()
            dataFolder.deleteRecursively()
        }
    }

    @Test
    fun `a pool return failure after commit keeps the candidate and does not request a refund`() {
        val store = MysqlMayorStore(mockPlugin(File(".")))
        val connection = mockk<Connection>(relaxed = true)
        every { connection.close() } throws SQLException("pool return failed")
        val pool = mockk<HikariDataSource>(relaxed = true)
        every { pool.connection } returns connection
        MysqlMayorStore::class.java.getDeclaredField("dataSource").apply {
            isAccessible = true
            set(store, pool)
        }
        JdbcMayorStore::class.java.getDeclaredField("initialized").apply {
            isAccessible = true
            (get(store) as AtomicBoolean).set(true)
        }
        try {
            val id = UUID.randomUUID()
            store.registerCandidate(7, id, "Alice", setOf("jump"), RegistrationMode.NEW)
            verifyOrder {
                connection.commit()
                connection.close()
            }
            assertTrue(store.isCandidate(7, id))
        } finally {
            store.shutdown()
        }
    }

    private fun mockPlugin(dataFolder: File): MayorPlugin {
        val config = YamlConfiguration().apply {
            set("data.store.mysql.host", "127.0.0.1")
            set("data.store.mysql.port", 3306)
            set("data.store.mysql.database", "mayorsystem")
            set("data.store.mysql.user", "CHANGE_ME")
            set("data.store.mysql.password", "CHANGE_ME")
            set("data.store.mysql.use_ssl", false)
            set("data.store.mysql.params", "")
        }
        return mockk(relaxed = true) {
            every { this@mockk.config } returns config
            every { this@mockk.dataFolder } returns dataFolder
        }
    }
}
