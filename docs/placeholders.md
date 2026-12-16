# PlaceholderAPI

If PlaceholderAPI is installed, MayorSystem registers these placeholders:

```text
%mayorsystem_title_name%
%mayorsystem_title_name_lower%
%mayorsystem_title_display%
%mayorsystem_title_tag%
%mayorsystem_current_term%
%mayorsystem_election_term%
%mayorsystem_election_open%
%mayorsystem_election_opens_at%
%mayorsystem_election_closes_at%
%mayorsystem_leaderboard_term%
%mayorsystem_leaderboard_<pos>_name%
%mayorsystem_leaderboard_<pos>_display_name%
%mayorsystem_leaderboard_<pos>_votes%
%mayorsystem_leaderboard_<pos>_uuid%
```

Term numbers start at `1`. `current_term` is empty before the first term begins. `election_term` and `leaderboard_term` show the same upcoming term number.

`election_open` returns `true` or `false` from the election window and admin overrides. The `_at` placeholders return the nominal schedule in ISO 8601 UTC. Pause and manual overrides can change when voting opens or closes. Use `election_open` for the live status.

`<pos>` starts at `1`. The four ranked fields return an empty string for unavailable slots and whenever `election.hide_live_results` or `election.anonymous_voting` is enabled. Placeholders return an empty string while MayorSystem loads.
