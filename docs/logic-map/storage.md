# Storage

```mermaid
flowchart TD
    App["application.usecase"]
    Repo["ElectionRepository\nsuspend-aware contract"]
    Adapter["MayorStoreElectionRepository"]
    Store["MayorStore\ncompatibility facade"]
    Backend["StoreBackend"]
    Jdbc["JdbcMayorStore\nElection state, transactions and write queue"]
    SQLite["SqliteMayorStore\nelections.db"]
    MySQL["MysqlMayorStore\nconfigured database"]
    FailClosed["Startup fail-closed\nno silent backend fallback"]

    App --> Repo
    Repo --> Adapter
    Adapter --> Store
    Store --> Backend
    Backend --> Jdbc
    Jdbc --> SQLite
    Jdbc --> MySQL
    Backend -->|load failure| FailClosed
```

Both stores use the same election rules, row readers and parameter bindings. Both adapters and the offline transfer tool use `ElectionSchema` to create tables. Each adapter owns its connection lifecycle and database-specific upserts. SQLite uses a single connection. MySQL borrows a connection from its pool for each write.

```mermaid
flowchart LR
    Config["data.store.* config"]
    Startup["MayorRuntime bootstrapAsync"]
    Load["MayorStore.loadAsync"]
    Ok["Ready state"]
    Bad["Disable plugin"]

    Config --> Startup --> Load
    Load -->|success| Ok
    Load -->|failure| Bad
```

The store keeps first-round and runoff ballots separate. Winner and vacancy commits record any previous term cleanup in `meta`. The schedule service resumes that work after a restart. The [offline tool](../storage.md#downgrading-the-plugin) checks whether a snapshot can be read by the previous version.
