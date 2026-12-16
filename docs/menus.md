# Menus

Most server-owner setup can be done from in-game menus instead of editing files directly. Use `/mayor` for player flows and `/mayor admin` for election setup, perk management, display settings, health checks, reloads, and maintenance tools.

## Player Menus

Open `/mayor`. These are the default positions before any layout changes.

| Inventory | Buttons and slot numbers |
| --- | --- |
| `main.yml` | Status (Nether Star) 4 · Vote 20 · Apply 22 · Candidate 24 · Staff 40 · Voting reminders 44 |
| `status.yml` | Live ranking 4 · Current mayor 19 · Timeline 21 · Election history 23 · Hall of Fame 25 · Back 36 |
| `vote.yml` | Compare candidates 48 · Search 51 · Clear search 52 (while searching) |

Choose **Vote → Compare candidates** or open a candidate’s voting profile. During voting, players with `mayor.use` but no voting permission see **Browse candidates** in the Vote slot. That button and a locked ballot both lead to the picker. Choose two active candidates, or use `/mayor compare <first> <second>`.

Open **Status** for completed elections and the Hall of Fame. The Hall ranks mayors by wins, then by most recent win. The first page arranges ten heads in a pyramid. First place sits at the top, second and third on the next row, then ranks 4–6 and 7–10. Gold, iron and copper ingots mark the top three from below.

The reminder bell glows when enabled. You get one private reminder in the last 24 hours of a round if you are online, eligible and have not voted.

Use **Candidate** to manage your candidacy, browse perk sections, review selected perks and request custom perks.

The comparison menu shows bios and selected perks without vote totals. Use its page buttons for longer perk lists. Set the labels under `menus.candidate_comparison` and move slots in `layouts/candidate_comparison.yml`.

During first-round voting, servers with endorsements enabled show endorsement counts and buttons on voting profiles and candidate comparisons. Endorsing someone does not cast a ballot. You can change your endorsement. Click either head for the full profile, or choose **Go to ballot** to vote.

History and the Hall of Fame share `layouts/election_archive.yml`. The comparison picker uses `layouts/candidate_picker.yml`. The status clock counts down while the inventory is open. When the schedule is paused or disabled, the clock shows that state instead.

A runoff starts with a fresh ballot. Open Vote again if the round changed while you were choosing a candidate. Removing a finalist frees their current voters to choose again, even when normal vote changes are disabled.

## Admin Menus
- Admin home
- Maintenance and reset tools
- Monitoring, audit, and health
- Candidate moderation and apply-ban tools
- Perk catalog, refresh, and request tools
- Election, fake vote, and force-elect tools
- Settings menus
- Display reward target menus
- Messaging menus
- NPC and hologram display menus

Use **Elections → Preview election result** to see the outcome without ending voting. **Monitoring** offers player eligibility and storage reports. **Maintenance → Validate configuration** checks files without applying them. These actions use the same permissions as the corresponding commands and return results in chat.

## Change button positions

Open `plugins/MayorSystem/layouts/` and edit the file for the inventory you want to change. Count slots from zero, left to right, nine per row. The top row is 0–8. The bottom row of the five-row main menu is 36–44.

To swap Vote with Apply and Staff with the reminder bell, save this [example](examples/layouts/main.yml) in `layouts/main.yml`.

```yaml
groups: [[20, 22], [40, 44]]
```

Each group moves the items and their actions together. For example, `[20, 22, 24]` moves 20 to 22, 22 to 24 and 24 to 20. Use at least two integer slots per group and each slot only once per menu. Set `groups: []` to restore the built-in positions.

Run `/mayor admin validate`, then `/mayor admin reload` and reopen the inventory. Invalid groups or out-of-range slots reject the reload and leave the current menus active.

### Upgrading from gui.yml

If you used a development build with `layouts.main` in `gui.yml`, startup copies those groups into `layouts/main.yml` when the file is missing. The same rule applies to every inventory. Without a legacy entry, startup writes `groups: []`. If the filesystem cannot create hard links, check the warning in the server log and create missing files manually.

An existing file takes priority, even with empty groups. Deleting it and reloading brings back the legacy entry until startup recreates the file. Use `groups: []` to reset instead.

Version 1.1.10 has fixed positions and ignores custom groups. Only copy changed groups back into `gui.yml` if reverting to a development build that reads layouts there. Check [database downgrade compatibility](storage.md#downgrading-the-plugin) separately.

Check the positions above before reusing old groups. A legacy `layouts.election_archive` group list that uses slots 45–53 is ignored as a whole. The archive has five rows. Rewrite those groups with slots 0–44 in `layouts/election_archive.yml`.

Layouts apply to every page and language. They keep the inventory size, permission checks and available actions. A hidden button stays hidden. Anvil input slots stay fixed. No other menu plugin is required.

To confirm an anvil prompt, left-click or right-click the paper in the result slot. Close the prompt to cancel. The menu processes one click at a time and ignores extra clicks until the next server tick.

### Layout file index

Use these exact filenames. MayorSystem reads regular UTF-8 files up to 64 KiB each. Symbolic links are rejected. A misspelled filename has no effect.

| Valid slots | Files in `layouts/` |
| --- | --- |
| 0–26 | `admin_apply_ban_duration.yml`, `admin_apply_ban_type.yml`, `admin_bonus_term.yml`, `admin_broadcast_settings.yml` |
| 0–26 | `admin_debug.yml`, `admin_display_reward_target_remove_confirm.yml`, `admin_election_settings.yml`, `admin_force_elect_confirm.yml` |
| 0–26 | `admin_messaging.yml`, `admin_monitoring.yml`, `admin_perks.yml`, `admin_reset_election_confirm.yml` |
| 0–26 | `admin_settings_apply.yml`, `admin_settings_chat_prompts.yml`, `admin_settings_custom_requests.yml`, `apply_confirm.yml` |
| 0–26 | `confirm_remove_candidate.yml`, `governance_settings.yml`, `mayor_step_down_confirm.yml`, `step_down_confirm.yml` |
| 0–26 | `vote_confirm.yml` |
| 0–35 | `admin_display.yml`, `admin_settings_enable_options.yml`, `admin_settings_general.yml`, `admin_settings_pause_options.yml` |
| 0–35 | `admin_settings_term.yml`, `candidate.yml`, `candidate_perks_view.yml`, `mayor_profile.yml` |
| 0–44 | `admin.yml`, `admin_election.yml`, `admin_fake_vote_adjust.yml`, `admin_settings.yml` |
| 0–44 | `candidate_comparison.yml`, `election_archive.yml`, `main.yml`, `status.yml` |
| 0–53 | `admin_apply_ban_search.yml`, `admin_audit.yml`, `admin_candidates.yml`, `admin_display_reward.yml` |
| 0–53 | `admin_display_reward_targets.yml`, `admin_fake_votes.yml`, `admin_force_elect.yml`, `admin_force_elect_perks.yml` |
| 0–53 | `admin_force_elect_sections.yml`, `admin_health.yml`, `admin_perk_catalog.yml`, `admin_perk_refresh.yml` |
| 0–53 | `admin_perk_requests.yml`, `admin_perk_section.yml`, `apply_perks.yml`, `apply_sections.yml` |
| 0–53 | `candidate_custom.yml`, `candidate_perk_catalog.yml`, `candidate_perk_section.yml`, `candidate_picker.yml` |
| 0–53 | `election_ranking.yml`, `vote.yml`, `vote_perk_sort.yml` |

## Translate menus

Edit `menus` in `plugins/MayorSystem/gui.yml` to change the wording for everyone. For a second language, create a `lang` folder beside that file and save only the keys you want to override. Use lowercase filenames with underscores. For example, [fr.yml](examples/fr.yml) changes the main menu and admin panel for French clients.

```yaml
menus:
  main:
    title: "<gold>Accueil</gold>"
    vote:
      name: "<aqua>Voter</aqua>"
    apply:
      name: "<yellow>Se présenter</yellow>"
```

Each time a player opens a menu, MayorSystem reads their game language. For Canadian French, it looks up each key in `lang/fr_ca.yml`, then `lang/fr.yml`, then the server's `gui.yml`, then the bundled defaults. Missing translations keep all other customizations intact. A list replaces the whole list. Keep placeholders such as `%name%` and `%term%` in translated text. Language files only supply text. Keep button positions in `layouts/`.

Save the files as UTF-8, run `/mayor admin reload` and reopen the menu. MayorSystem reads up to 128 language files of at most 1 MiB each. Malformed YAML in a supported language file blocks startup or reload. Fix the reported file and run `/mayor admin validate` before retrying. MayorSystem never fills in or rewrites language files. Chat messages still use `messages.yml`, and perk names from the catalog still use `config.yml`.
