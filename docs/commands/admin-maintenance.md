# Admin Maintenance Commands

```text
/mayor admin maintenance
/mayor admin debug
/mayor admin validate
/mayor admin reload
/mayor admin settings reload
```

Use `validate` to check configuration, translations and layouts without applying changes. Both reload commands run that check first. These commands accept console senders or either reload permission. See [validation and reload](../configuration.md#validate-and-reload).

For backups and database transfers, stop the server and use the [offline storage tool](../storage.md#offline-backups-and-backend-transfers).

Fallback command root: `/mayor`.
