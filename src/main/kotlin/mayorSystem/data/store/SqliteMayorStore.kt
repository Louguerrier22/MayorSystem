package mayorSystem.data.store

import mayorSystem.MayorPlugin
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

class SqliteMayorStore(plugin: MayorPlugin) : JdbcMayorStore(plugin, "SQLite") {
    override val asyncWrites = plugin.config.getBoolean("data.store.sqlite.async_writes", true)
    override val strictWrites = plugin.config.getBoolean("data.store.sqlite.strict", !asyncWrites)
    private val dbFile = File(plugin.dataFolder, plugin.config.getString("data.store.sqlite.file") ?: "elections.db")
    private lateinit var conn: Connection

    override val winnerUpsert =
        "INSERT INTO terms(term, winner_uuid, winner_name) VALUES(?,?,?) " +
            "ON CONFLICT(term) DO UPDATE SET winner_uuid=excluded.winner_uuid, winner_name=excluded.winner_name"

    override val voteUpsert =
        "INSERT INTO votes(term, voter_uuid, candidate_uuid) VALUES(?,?,?) " +
            "ON CONFLICT(term, voter_uuid) DO UPDATE SET candidate_uuid=excluded.candidate_uuid"

    override val fakeVoteUpsert =
        "INSERT INTO fake_votes(term, candidate_uuid, amount) VALUES(?,?,?) " +
            "ON CONFLICT(term, candidate_uuid) DO UPDATE SET amount=excluded.amount"

    override val applyBanUpsert =
        "INSERT INTO apply_bans(uuid,name,permanent,until,created_at) VALUES(?,?,?,?,?) " +
            "ON CONFLICT(uuid) DO UPDATE SET name=excluded.name, permanent=excluded.permanent, until=excluded.until, created_at=excluded.created_at"

    override val flagsUpsert =
        "INSERT INTO term_flags(term, election_open_announced, mayor_elected_announced) VALUES(?,?,?) " +
            "ON CONFLICT(term) DO UPDATE SET election_open_announced=excluded.election_open_announced, mayor_elected_announced=excluded.mayor_elected_announced"

    override val candidateUpsert =
        "INSERT INTO candidates(term, uuid, name, status, applied_at, bio, perks_locked, stepdown) " +
            "VALUES(?,?,?,?,?,?,?,?) " +
            "ON CONFLICT(term, uuid) DO UPDATE SET " +
            "name=excluded.name, status=excluded.status, applied_at=excluded.applied_at, bio=excluded.bio, " +
            "perks_locked=excluded.perks_locked, stepdown=excluded.stepdown"

    override fun openDatabase() {
        ensureParent()
        conn = openConnection()
        try {
            applyPragmas()
            initSchema()
            loadAll(conn)
        } catch (t: Throwable) {
            runCatching { conn.close() }
            throw t
        }
    }

    override fun closeDatabase() {
        if (this::conn.isInitialized) {
            runCatching { conn.close() }
        }
    }

    override fun withConnection(action: (Connection) -> Unit) {
        action(conn)
    }

    private fun ensureParent() {
        if (!dbFile.parentFile.exists()) dbFile.parentFile.mkdirs()
    }

    private fun openConnection(): Connection =
        DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}")

    private fun applyPragmas() {
        val journal = sqlitePragmaValue(
            plugin.config.getString("data.store.sqlite.journal_mode", "WAL"),
            SQLITE_JOURNAL_MODES,
            "WAL",
            "data.store.sqlite.journal_mode"
        )
        val sync = sqlitePragmaValue(
            plugin.config.getString("data.store.sqlite.synchronous", "NORMAL"),
            SQLITE_SYNCHRONOUS_MODES,
            "NORMAL",
            "data.store.sqlite.synchronous"
        )
        val timeout = plugin.config.getInt("data.store.sqlite.busy_timeout_ms", 2000).coerceIn(0, 60_000)
        conn.createStatement().use { st ->
            st.execute("PRAGMA journal_mode=$journal")
            st.execute("PRAGMA synchronous=$sync")
            st.execute("PRAGMA busy_timeout=$timeout")
            st.execute("PRAGMA foreign_keys=ON")
        }
    }

    private fun sqlitePragmaValue(raw: String?, allowed: Set<String>, fallback: String, path: String): String {
        val normalized = raw?.trim()?.uppercase().orEmpty()
        if (normalized in allowed) return normalized
        plugin.logger.warning("Invalid $path '$raw'; using $fallback.")
        return fallback
    }

    private fun initSchema() {
        conn.createStatement().use { st ->
            st.execute(
                "CREATE TABLE IF NOT EXISTS meta (" +
                    "key TEXT PRIMARY KEY, " +
                    "value TEXT" +
                    ")"
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS terms (" +
                    "term INTEGER PRIMARY KEY, " +
                    "winner_uuid TEXT, " +
                    "winner_name TEXT" +
                    ")"
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS term_flags (" +
                    "term INTEGER PRIMARY KEY, " +
                    "election_open_announced INTEGER DEFAULT 0, " +
                    "mayor_elected_announced INTEGER DEFAULT 0" +
                    ")"
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS candidates (" +
                    "term INTEGER, " +
                    "uuid TEXT, " +
                    "name TEXT, " +
                    "status TEXT, " +
                    "applied_at TEXT, " +
                    "bio TEXT, " +
                    "perks_locked INTEGER DEFAULT 0, " +
                    "stepdown INTEGER DEFAULT 0, " +
                    "PRIMARY KEY(term, uuid)" +
                    ")"
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS candidate_perks (" +
                    "term INTEGER, " +
                    "uuid TEXT, " +
                    "perk_id TEXT, " +
                    "PRIMARY KEY(term, uuid, perk_id)" +
                    ")"
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS votes (" +
                    "term INTEGER, " +
                    "voter_uuid TEXT, " +
                    "candidate_uuid TEXT, " +
                    "PRIMARY KEY(term, voter_uuid)" +
                    ")"
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS fake_votes (" +
                    "term INTEGER, " +
                    "candidate_uuid TEXT, " +
                    "amount INTEGER NOT NULL, " +
                    "PRIMARY KEY(term, candidate_uuid)" +
                    ")"
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS requests (" +
                    "term INTEGER, " +
                    "id INTEGER, " +
                    "candidate_uuid TEXT, " +
                    "title TEXT, " +
                    "description TEXT, " +
                    "status TEXT, " +
                    "created_at TEXT, " +
                    "on_start TEXT, " +
                    "on_end TEXT, " +
                    "PRIMARY KEY(term, id)" +
                    ")"
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS apply_bans (" +
                    "uuid TEXT PRIMARY KEY, " +
                    "name TEXT, " +
                    "permanent INTEGER, " +
                    "until TEXT, " +
                    "created_at TEXT" +
                    ")"
            )
            st.execute("CREATE INDEX IF NOT EXISTS idx_candidates_term ON candidates(term)")
            st.execute("CREATE INDEX IF NOT EXISTS idx_candidates_term_status ON candidates(term, status)")
            st.execute("CREATE INDEX IF NOT EXISTS idx_votes_term ON votes(term)")
            st.execute("CREATE INDEX IF NOT EXISTS idx_fake_votes_term ON fake_votes(term)")
            st.execute("CREATE INDEX IF NOT EXISTS idx_requests_term ON requests(term)")
        }
    }

    private companion object {
        private val SQLITE_JOURNAL_MODES = setOf("DELETE", "TRUNCATE", "PERSIST", "MEMORY", "WAL", "OFF")
        private val SQLITE_SYNCHRONOUS_MODES = setOf("OFF", "NORMAL", "FULL", "EXTRA")
    }
}
