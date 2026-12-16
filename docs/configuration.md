# Configuration

MayorSystem writes `config.yml`, `messages.yml`, and `gui.yml` on first startup. It also creates [one layout file per inventory](menus.md) in `layouts/`. Startup adds missing keys to these files. Reload uses bundled defaults for missing keys in memory.

Most common settings can be changed from `/mayor admin`, including election settings, perk toggles, display settings, reloads, health checks, and maintenance tools. Edit config files when you need exact values, text/layout customization, storage settings, or advanced integration options.

See [Menus](menus.md#change-button-positions) for button positions, translations and the language fallback order.

## Validate And Reload

Run `/mayor admin validate` as a player or from the server console before applying file edits. It uses the same permission as reload, `mayor.admin.maintenance.reload` or `mayor.admin.settings.reload`. The check reads the files without changing them or the running plugin.

`/mayor admin reload` and `/mayor admin settings reload` run the same check before applying changes. A rejected check keeps the current configuration, messages and GUI layouts active. Fix the file and key shown in the diagnostic, then run reload again. The server log includes further diagnostics with file and key names.

The check covers YAML syntax, known setting values, GUI slot groups and supported `lang/*.yml` translations. Translation files can override individual keys. Validation checks the files locally. Storage connectivity and optional integration availability are checked during plugin operation.

## Core Settings
- `enabled`: master plugin switch.
- `public_enabled`: disables public player access while keeping admin access.
- `title.name`: display title used across messages and menus.
- `title.command_alias_enabled`: enables the sanitized title command alias while keeping `/mayor`.
- `term.length`, `term.vote_window`, `term.first_term_start`, `term.perks_per_term`: base election schedule.
- `term.bonus_term.*`: bonus term schedule and extra perk count.
- `apply.playtime_minutes`, `apply.cost`: candidate requirements.
- `election.hide_live_results` hides vote totals and rankings in public menus, placeholders and holograms. The election API returns zero for votes and adjustments until a winner takes office. Authorized staff can still inspect totals with admin tools.
- `election.anonymous_voting` keeps participation private in player announcements and admin doctor reports. The voter still sees their own choice. Database operators and anyone with backup access can link voters to candidates because the store keeps UUIDs for duplicate prevention and vote changes.
- Both options default to false. Either one suppresses individual vote announcements. Enabling them cannot retract messages already sent.
- `election.allow_vote_change`, `election.tie_policy`, `election.mayor_stepdown`, `election.stepdown.allow_reapply`: election rules.

## Optional election rules

All three rules are off by default. Edit [config.yml](examples/config.yml), then validate and reload.

- `election.runoff.enabled` opens one extra round when eligible candidates tie for first, including a tie at zero votes. `election.runoff.duration` defaults to `PT24H`. Applications close, first-round totals freeze and only active finalists can receive new ballots. A second tie uses `election.tie_policy`. If no finalist remains eligible, the office stays vacant. Disabling runoffs leaves an existing round in place until it resolves.
- `election.endorsements.enabled` allows one changeable endorsement per player during first-round voting. Endorsements have no effect on the result.
- `election.term_limits.enabled` caps consecutive wins at `election.term_limits.consecutive` (default 2). A recorded term counts even if the mayor steps down. A break in the winning streak restores eligibility.

Either privacy option hides ranked PlaceholderAPI values. Anonymous voting also hides Plan ballot totals. Past election history still shows aggregate counts. See [storage and rollback](storage.md#downgrading-the-plugin) before changing plugin versions.

## Rewards And Perks
- `perks.enabled`: master perk catalog switch.
- `perks.sections.*`: configured perk sections and perks.
- `custom_requests.*`: custom perk request limits and requirements.
- `display_reward.*`: LuckPerms rank and DeluxeTags tag reward settings.
- `display_reward.targets.tracks`, `display_reward.targets.groups`, `display_reward.targets.users`: reward mode overrides.

## Displays
- `showcase.*`: chooses switching or individual display behavior.
- `npc.mayor.*`: Mayor NPC settings.
- `hologram.leaderboard.*`: leaderboard hologram settings.

## Safety
- `enable_options`: systems blocked when `enabled=false`.
- `pause.enabled` and `pause.options`: scheduling and subsystem pause controls.
- `perks.command_execution.enable_console_commands`: controls command execution for non-effect perks.
- `perks.command_execution.allow_roots`: allowlist for command roots that are blocked by default.

Use one command per entry. MayorSystem skips entries containing control characters or line breaks. Only approved custom requests belonging to the elected mayor can run commands. Failed dispatches log the exception type without command arguments.

## Examples
- [Example config.yml](examples/config.yml)
- [Example messages.yml](examples/messages.yml)
- [Example gui.yml](examples/gui.yml)
