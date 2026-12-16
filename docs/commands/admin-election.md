# Admin Election Commands

```text
/mayor admin simulate
/mayor admin election
/mayor admin election start
/mayor admin election end
/mayor admin election clear
/mayor admin election elect
/mayor admin election elect set <player>
/mayor admin election elect clear
/mayor admin election elect now <player>
```

Run `/mayor admin simulate` from console or with `mayor.admin.election.elect` to see who would win the upcoming term now. It uses the configured tie policy and identifies a forced winner. It leaves the election, schedule and rewards unchanged. With runoffs enabled it reports a first-round tie or a runoff in progress.

`/mayor admin election end` waits for an open runoff to close. The immediate `elect now` override can still elect an eligible active finalist. Vote adjustments apply only to the first round.

Fallback command root: `/mayor`.
