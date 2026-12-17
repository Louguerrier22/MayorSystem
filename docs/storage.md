# Storage

MayorSystem supports SQLite and MySQL.

## SQLite
- Config: `data.store.type: sqlite`
- File: `plugins/MayorSystem/elections.db`

## MySQL
- Config: `data.store.type: mysql`
- Connection settings live under `data.store.mysql`.
- Placeholder credentials such as `CHANGE_ME` are rejected.
- TLS defaults to `sslMode=VERIFY_IDENTITY` for non-loopback hosts and `sslMode=REQUIRED` for loopback hosts when `use_ssl: true` and `ssl_mode` is blank. Set `data.store.mysql.ssl_mode` (`DISABLED`, `PREFERRED`, `REQUIRED`, `VERIFY_CA`, or `VERIFY_IDENTITY`) to override explicitly.

## Startup Safety
Store startup is fail-closed. If the configured backend cannot load, MayorSystem disables itself instead of silently falling back to another backend and splitting election data.

Use admin commands and menus for normal election changes. Back up data before switching storage backends.

## Offline backups and backend transfers

Use the bundled `MayorSystem-<version>-all.jar` as a command-line tool with Java 21 or newer. A source checkout can build it with `./gradlew shadowJar` or `gradlew.bat shadowJar` on Windows. The JAR is in `build/libs`. The server admin can run a copy of the JAR without Gradle.

1. Stop every Minecraft server and any other process that writes to the source or destination. Keep them stopped through backup, verification and restore. The MySQL daemon must stay available for a MySQL transfer. `--offline` confirms you have stopped the writers. The tool cannot tell whether a server is still running.
2. Back up the current store to a new snapshot in an existing private directory on a filesystem that supports hard links. Keep the original source. For SQLite, leave any journal or WAL files beside the source database.
3. Run `verify` on the snapshot immediately before restore. Compare its row count and SHA-256 against the backup command's output.
4. Restore to a new SQLite file or an existing empty MySQL database. Compare the restore's row count and SHA-256. Check the restored data before changing `data.store` and starting the server.

### Back up and verify

For the default SQLite location:

```sh
java -jar MayorSystem-1.2.1-all.jar backup --offline sqlite plugins/MayorSystem/elections.db backups/elections-2026-12-15.sqlite
java -jar MayorSystem-1.2.1-all.jar verify backups/elections-2026-12-15.sqlite
```

Before a MySQL backup, have an administrator who can inspect all tables and triggers verify that the source is a dedicated MayorSystem database with no custom tables or triggers. A read-only account can see only the metadata MySQL exposes to it. The tool copies election rows and excludes server-side triggers and routines.

For MySQL, set `MAYORSYSTEM_MYSQL_USER` to an account with `SELECT` on the source database. Supply the password at the hidden prompt or inject `MAYORSYSTEM_MYSQL_PASSWORD` into the process environment for unattended use. Keep credentials out of command arguments and shell history.

```sh
java -jar MayorSystem-1.2.1-all.jar backup --offline mysql db.example.net 3306 mayor_elections backups/elections-2026-12-15.sqlite
java -jar MayorSystem-1.2.1-all.jar verify backups/elections-2026-12-15.sqlite
```

`mysql` verifies the server's TLS certificate and hostname. The issuing CA must be trusted by the JVM. For a database reached directly over loopback without TLS, use `mysql-local 127.0.0.1 <port> <database>` in place of the MySQL endpoint.

### Restore to a fresh backend

Choose a fresh destination without leftover SQLite journal, WAL or shared-memory files. Restore rejects non-lowercase UUIDs because the plugin writes lowercase identifiers. Backup and verification preserve the original spelling. If a key is rejected, keep the original database and snapshot intact and check for duplicate identities on a separate copy.

Use the same snapshot from either backup command. For SQLite, choose a new filename in the plugin's data directory:

```sh
java -jar MayorSystem-1.2.1-all.jar restore --offline backups/elections-2026-12-15.sqlite sqlite plugins/MayorSystem/elections-restored.db
```

After verification, set `data.store.type: sqlite` and `data.store.sqlite.file: elections-restored.db` when ready to switch.

For MySQL, provision a separate empty database with `utf8mb4`. Use a restore account with `CREATE`, `SELECT`, `INSERT`, and `UPDATE` on that database. Set the restore account through the same environment variables or password prompt.

```sh
java -jar MayorSystem-1.2.1-all.jar restore --offline backups/elections-2026-12-15.sqlite mysql db.example.net 3306 mayor_elections_new
```

After verification, set `data.store.type: mysql` and configure the new connection under `data.store.mysql`. Start the server and check known election state before reopening it to players.

### What the snapshot contains

Format 1 stores the original nine tables, `meta`, `terms`, `term_flags`, `candidates`, `candidate_perks`, `votes`, `fake_votes`, `requests`, and `apply_bans`. It preserves UUID spelling, Unicode text, empty strings, SQL nulls, and unknown keys in `meta`. Keep separate backups of server configuration, log files, and economy data.

Format 2 adds `runoff_rounds`, `runoff_finalists`, `runoff_votes`, `endorsements` and `vacated_winners`. The tool writes format 1 while these five tables are empty and format 2 once any has records. The current tool accepts both formats.

Ballots and endorsements link player UUIDs to candidates, even with anonymous voting enabled. Restrict database and backup access. Apply your server’s retention policy to live data, backups, logs and any exports. The player's reminder preference and last reminder receipt live in their Minecraft player data, outside the election snapshot.

The snapshot is a SQLite file with a format marker and an election-data checksum. Restore it with the tool before pointing a server at the data. Restrict access because snapshots contain player identifiers and election data. Keep copies in your existing encrypted backup system. The checksum detects data changes and provides a way to compare copies. It does not authenticate a snapshot from another party.

The tool refuses unknown table layouts, malformed UUIDs, and text values above 16 Mi characters. MySQL restores must also fit the plugin's MySQL column lengths and key collation. A value the destination would truncate or merge causes the restore to fail.

### Downgrading the plugin

Stop every writer and back up the latest database with the current tool. Run this check on that new snapshot before returning to the previous nine-table version.

```sh
java -jar MayorSystem-1.2.1-all.jar verify-rollback backups/elections-2026-12-15.sqlite
```

Only proceed after the check passes. Restore the verified snapshot into a fresh destination with the current tool and point the older plugin at that destination. Keep the upgraded database and matching configuration intact. Never start the previous version directly on the upgraded database. It ignores runoff records. A pending term cleanup or format 2 snapshot blocks this downgrade. Continue with the current version and preserve the data.

### Recovery

If a server stops during an election transition, the next schedule check resumes pending cleanup. The plugin records a claim before running perk end commands to avoid double execution. After an interruption, check external effects manually because a command may have stopped after the claim.

Existing snapshot files and SQLite destinations are refused. MySQL must begin with an empty database. If a MySQL restore fails while inserting or checking rows, its data transaction rolls back. MySQL can leave the empty tables it already created. Use a different empty database for a retry. If the connection drops around commit, keep writers stopped and back up the destination to a new snapshot to check its row count and SHA-256 against the original before deciding whether to retry.

Before the new backend accepts writes, you can switch back to the previous configuration and source. After the new backend accepts writes, stop the writers again. Back up the new backend and restore that latest snapshot to a fresh database on the old backend before switching back. The original snapshot predates those writes.

## Candidate applications

The candidate, selected perks and perk lock save together. Even with queued writes enabled, registration waits for the database to confirm the transaction. A failed save rolls back all three changes. If the server charged the player, MayorSystem attempts one refund.

If the database cannot confirm a commit or a refund fails, check the server log for the player UUID, internal term index and amount. Compare the stored candidate and the economy provider's transaction history before adjusting the balance. A pending review blocks another charge for that player and term while the plugin stays loaded. The review flag is held in memory, so resolve it before restarting. A database connection with an unknown transaction outcome stops accepting writes until the store is reloaded.

Vault and the election database have separate transactions. A server crash between a withdrawal and a save can still require manual reconciliation.

## Queued writes

When asynchronous writes are enabled and strict mode is off, MayorSystem retries SQLite busy or locked errors and MySQL deadlocks or lock timeouts up to twice. The queue keeps its original order. A rejected write or an uncertain commit is never replayed as a new application. If a background write still fails, the store stops accepting changes. Check the log, correct the storage issue and reload. Changes that were still queued may need to be entered again.

The admin health report shows pending, successful and failed writes, retries, and the last and longest write times in microseconds. Times include waiting in the queue. The counters start over when the store reloads.
