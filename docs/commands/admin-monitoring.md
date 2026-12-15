# Admin Monitoring Commands

```text
/mayor admin monitoring
/mayor admin audit
/mayor admin health
/mayor admin performance
```

Run `/mayor admin performance` from console or with `mayor.admin.health.view` to inspect the current store. Counts cover pending, completed, retried and failed writes since the store opened. Last and peak times include time waiting in the queue and are shown in microseconds.

Fallback command root: `/mayor`.
