package mayorSystem.data.store

import java.sql.Connection

internal object ElectionSchema {
    fun initializeSqlite(conn: Connection) {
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

    fun initializeMysql(c: Connection) {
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
