# Player Commands

```text
/mayor
/mayor status
/mayor apply
/mayor vote
/mayor vote <candidate>
/mayor compare <first> <second>
/mayor history [page]
/mayor halloffame [page]
/mayor reminders [on|off]
/mayor endorse <candidate>
/mayor endorsements <candidate>
/mayor candidate
/mayor stepdown
```

Fallback command root: `/mayor`.

## Elections

Open `/mayor` and select the Nether Star for **Status → Election history** or **Status → Hall of Fame**. Choose **Vote → Compare candidates** during voting. The bell at the bottom right toggles reminders. See [menu navigation](../menus.md#player-menus).

Use `/mayor compare Alice Bob` during voting to see two active candidates’ bios and perks side by side. During a runoff, choose two finalists. Open `/mayor vote` to cast a ballot.

`/mayor history` shows past terms, newest first, with the recorded winner, candidate count and ballot total. A vote in each round counts as two ballots. Changing a vote within a round counts once. Staff adjustments and endorsements are excluded. `/mayor halloffame` ranks past mayors by wins, then most recent win. Both commands exclude the current term and print six entries per page in chat. The inventory shows up to 21 terms or 10 ranked mayors per page. A recorded win still counts after a stepdown. Older stepdowns with no remaining winner record cannot be reconstructed.

Reminders start off. Use `/mayor reminders on` to get one private reminder in the last 24 hours of each round while online, eligible and still unvoted. Use `/mayor reminders` to check your preference or `/mayor reminders off` to stop.

When endorsements are enabled, use `/mayor endorse Alice` during first-round voting. You can change your endorsement by choosing another candidate. You cannot endorse yourself. `/mayor endorsements Alice` shows the count. You still need to vote separately.
