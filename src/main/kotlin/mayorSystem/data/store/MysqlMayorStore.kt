package mayorSystem.data.store

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import mayorSystem.MayorPlugin
import java.sql.Connection

class MysqlMayorStore(plugin: MayorPlugin) : JdbcMayorStore(plugin, "MySQL") {
    override val asyncWrites = plugin.config.getBoolean("data.store.mysql.async_writes", true)
    override val strictWrites = plugin.config.getBoolean("data.store.mysql.strict", true)
    private val host = plugin.config.getString("data.store.mysql.host", "localhost") ?: "localhost"
    private val port = plugin.config.getInt("data.store.mysql.port", 3306)
    private val database = plugin.config.getString("data.store.mysql.database", "mayorsystem") ?: "mayorsystem"
    private val username = plugin.config.getString("data.store.mysql.user", "root") ?: "root"
    private val password = plugin.config.getString("data.store.mysql.password", "") ?: ""
    private val useSsl = plugin.config.getBoolean("data.store.mysql.use_ssl", false)
    private val serverTimezone = plugin.config.getString("data.store.mysql.server_timezone", "UTC") ?: "UTC"
    private val params = plugin.config.getString("data.store.mysql.params", "") ?: ""
    private val poolSize = plugin.config.getInt("data.store.mysql.pool_size", 4).coerceAtLeast(1)
    @Volatile private var dataSource: HikariDataSource? = null

    override val winnerUpsert =
        "INSERT INTO terms(term, winner_uuid, winner_name) VALUES(?,?,?) " +
            "ON DUPLICATE KEY UPDATE winner_uuid=VALUES(winner_uuid), winner_name=VALUES(winner_name)"

    override val voteUpsert =
        "INSERT INTO votes(term, voter_uuid, candidate_uuid) VALUES(?,?,?) " +
            "ON DUPLICATE KEY UPDATE candidate_uuid=VALUES(candidate_uuid)"

    override val fakeVoteUpsert =
        "INSERT INTO fake_votes(term, candidate_uuid, amount) VALUES(?,?,?) " +
            "ON DUPLICATE KEY UPDATE amount=VALUES(amount)"

    override val applyBanUpsert =
        "INSERT INTO apply_bans(uuid,name,permanent,until,created_at) VALUES(?,?,?,?,?) " +
            "ON DUPLICATE KEY UPDATE name=VALUES(name), permanent=VALUES(permanent), until=VALUES(until), created_at=VALUES(created_at)"

    override val flagsUpsert =
        "INSERT INTO term_flags(term, election_open_announced, mayor_elected_announced) VALUES(?,?,?) " +
            "ON DUPLICATE KEY UPDATE election_open_announced=VALUES(election_open_announced), mayor_elected_announced=VALUES(mayor_elected_announced)"

    override val candidateUpsert =
        "INSERT INTO candidates(term, uuid, name, status, applied_at, bio, perks_locked, stepdown) " +
            "VALUES(?,?,?,?,?,?,?,?) " +
            "ON DUPLICATE KEY UPDATE " +
            "name=VALUES(name), status=VALUES(status), applied_at=VALUES(applied_at), bio=VALUES(bio), " +
            "perks_locked=VALUES(perks_locked), stepdown=VALUES(stepdown)"

    override fun openDatabase() {
        validateCredentials()
        val ds = createDataSource()
        try {
            ds.connection.use { c ->
                initSchema(c)
                loadAll(c)
            }
            dataSource = ds
        } catch (t: Throwable) {
            runCatching { ds.close() }
            throw t
        }
    }

    override fun closeDatabase() {
        dataSource?.let { ds -> runCatching { ds.close() } }
        dataSource = null
    }

    override fun withConnection(action: (Connection) -> Unit) {
        dataSource().connection.use(action)
    }

    private fun validateCredentials() {
        val unsafeUser = username.isBlank() || username.equals("CHANGE_ME", ignoreCase = true)
        val unsafePassword = password.isBlank() || password.equals("CHANGE_ME", ignoreCase = true)
        if (unsafeUser || unsafePassword) {
            throw IllegalStateException(
                "MySQL store selected but data.store.mysql.user/password are not configured. " +
                    "Set non-placeholder credentials before starting MayorSystem with MySQL."
            )
        }
    }

    private fun createDataSource(): HikariDataSource =
        HikariDataSource(HikariConfig().apply {
            jdbcUrl = buildJdbcUrl()
            username = this@MysqlMayorStore.username
            password = this@MysqlMayorStore.password
            maximumPoolSize = poolSize
            connectionTimeout = 5000
            validationTimeout = 3000
            isAutoCommit = true
        })

    private fun dataSource(): HikariDataSource =
        dataSource ?: throw IllegalStateException("MySQL store not loaded.")

    private fun buildJdbcUrl(): String {
        val base = "jdbc:mysql://$host:$port/$database"
        val extras = mutableListOf(
            "useSSL=$useSsl",
            "serverTimezone=$serverTimezone",
            "useUnicode=true",
            "characterEncoding=UTF-8"
        )
        val trimmed = params.trim()
        if (trimmed.isNotEmpty()) {
            extras.add(trimmed.trimStart('?', '&'))
        }
        return base + "?" + extras.joinToString("&")
    }

    private fun initSchema(c: Connection) {
        c.createStatement().use { st ->
            st.execute(
                "CREATE TABLE IF NOT EXISTS meta (" +
                    "`key` VARCHAR(64) PRIMARY KEY, " +
                    "value TEXT" +
                ") ENGINE=InnoDB"
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS terms (" +
                    "term INT PRIMARY KEY, " +
                    "winner_uuid VARCHAR(36), " +
                    "winner_name VARCHAR(64)" +
                    ") ENGINE=InnoDB"
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS term_flags (" +
                    "term INT PRIMARY KEY, " +
                    "election_open_announced TINYINT(1) DEFAULT 0, " +
                    "mayor_elected_announced TINYINT(1) DEFAULT 0" +
                    ") ENGINE=InnoDB"
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS candidates (" +
                    "term INT, " +
                    "uuid VARCHAR(36), " +
                    "name VARCHAR(64), " +
                    "status VARCHAR(16), " +
                    "applied_at VARCHAR(64), " +
                    "bio TEXT, " +
                    "perks_locked TINYINT(1) DEFAULT 0, " +
                    "stepdown TINYINT(1) DEFAULT 0, " +
                    "PRIMARY KEY(term, uuid), " +
                    "INDEX idx_candidates_term (term), " +
                    "INDEX idx_candidates_term_status (term, status)" +
                    ") ENGINE=InnoDB"
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS candidate_perks (" +
                    "term INT, " +
                    "uuid VARCHAR(36), " +
                    "perk_id VARCHAR(64), " +
                    "PRIMARY KEY(term, uuid, perk_id), " +
                    "INDEX idx_candidate_perks_term (term)" +
                    ") ENGINE=InnoDB"
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS votes (" +
                    "term INT, " +
                    "voter_uuid VARCHAR(36), " +
                    "candidate_uuid VARCHAR(36), " +
                    "PRIMARY KEY(term, voter_uuid), " +
                    "INDEX idx_votes_term (term)" +
                    ") ENGINE=InnoDB"
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS fake_votes (" +
                    "term INT, " +
                    "candidate_uuid VARCHAR(36), " +
                    "amount INT NOT NULL, " +
                    "PRIMARY KEY(term, candidate_uuid), " +
                    "INDEX idx_fake_votes_term (term)" +
                    ") ENGINE=InnoDB"
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS requests (" +
                    "term INT, " +
                    "id INT, " +
                    "candidate_uuid VARCHAR(36), " +
                    "title VARCHAR(128), " +
                    "description TEXT, " +
                    "status VARCHAR(16), " +
                    "created_at VARCHAR(64), " +
                    "on_start TEXT, " +
                    "on_end TEXT, " +
                    "PRIMARY KEY(term, id), " +
                    "INDEX idx_requests_term (term)" +
                    ") ENGINE=InnoDB"
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS apply_bans (" +
                    "uuid VARCHAR(36) PRIMARY KEY, " +
                    "name VARCHAR(64), " +
                    "permanent TINYINT(1), " +
                    "until VARCHAR(64), " +
                    "created_at VARCHAR(64)" +
                ") ENGINE=InnoDB"
            )
        }
    }
}
