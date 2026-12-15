# Storage

MayorSystem supports SQLite and MySQL.

## SQLite
- Config: `data.store.type: sqlite`
- File: `plugins/MayorSystem/elections.db`

## MySQL
- Config: `data.store.type: mysql`
- Connection settings live under `data.store.mysql`.
- Placeholder credentials such as `CHANGE_ME` are rejected.

## Startup Safety
Store startup is fail-closed. If the configured backend cannot load, MayorSystem disables itself instead of silently falling back to another backend and splitting election data.

Use admin commands and menus for normal election changes. Back up data before switching storage backends.

## Candidate applications

The candidate, selected perks and perk lock save together. Even with queued writes enabled, registration waits for the database to confirm the transaction. A failed save rolls back all three changes. If the server charged the player, MayorSystem attempts one refund.

If the database cannot confirm a commit or a refund fails, check the server log for the player UUID, internal term index and amount. Compare the stored candidate and the economy provider's transaction history before adjusting the balance. A pending review blocks another charge for that player and term while the plugin stays loaded. The review flag is held in memory, so resolve it before restarting. A database connection with an unknown transaction outcome stops accepting writes until the store is reloaded.

Vault and the election database have separate transactions. A server crash between a withdrawal and a save can still require manual reconciliation.

## Queued writes

When asynchronous writes are enabled and strict mode is off, MayorSystem retries SQLite busy or locked errors and MySQL deadlocks or lock timeouts up to twice. The queue keeps its original order. A rejected write or an uncertain commit is never replayed as a new application. If a background write still fails, the store stops accepting changes. Check the log, correct the storage issue and reload. Changes that were still queued may need to be entered again.

The admin health report shows pending, successful and failed writes, retries, and the last and longest write times in microseconds. Times include waiting in the queue. The counters start over when the store reloads.
