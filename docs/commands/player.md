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

Open `/mayor` to browse history, see the Hall of Fame, compare candidates or toggle reminders with the bell. The history and Hall of Fame commands still print a page in chat.

Use `/mayor compare Alice Bob` during voting to see two active candidates’ bios and perks side by side. During a runoff, choose two finalists. Open `/mayor vote` to cast a ballot.

`/mayor history` shows past terms, newest first, with the recorded winner, candidate count and ballot total. A vote in each round counts as two ballots. Changing a vote within a round counts once. Staff adjustments and endorsements are excluded. `/mayor halloffame` ranks past mayors by wins, then most recent win. Both views exclude the current term and show six rows per page. A recorded win still counts after a stepdown. Older stepdowns with no remaining winner record cannot be reconstructed.

Reminders start off. Use `/mayor reminders on` to get one private reminder in the last 24 hours of each round while online, eligible and still unvoted. Use `/mayor reminders` to check your preference or `/mayor reminders off` to stop.

When endorsements are enabled, use `/mayor endorse Alice` during first-round voting. You can change your endorsement by choosing another candidate. You cannot endorse yourself. `/mayor endorsements Alice` shows the count. You still need to vote separately.
