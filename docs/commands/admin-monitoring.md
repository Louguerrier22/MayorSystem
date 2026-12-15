# Admin Monitoring Commands

```text
/mayor admin monitoring
/mayor admin audit
/mayor admin health
/mayor admin performance
/mayor admin doctor <player>
```

Run `/mayor admin performance` from console or with `mayor.admin.health.view` to inspect the current store. Counts cover pending, completed, retried and failed writes since the store opened. Last and peak times include time waiting in the queue and are shown in microseconds.

Use `/mayor admin doctor <player>` to check an online player’s eligibility to vote, apply and receive mayor display rewards. The command respects player visibility. It does not name the selected candidate or make payments, grant rewards or clear bans.

The command needs `mayor.admin.health.view`. Ballot details also require `mayor.admin.audit.view`, and application details require `mayor.admin.candidates.applyban`. Reward details require the configured reward view or edit permission, or `mayor.admin.settings.edit`.

Fallback command root: `/mayor`.
