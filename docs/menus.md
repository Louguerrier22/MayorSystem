# Menus

Most server-owner setup can be done from in-game menus instead of editing files directly. Use `/mayor` for player flows and `/mayor admin` for election setup, perk management, display settings, health checks, reloads, and maintenance tools.

## Player Menus
- Main menu
- Status menu
- Election ranking menu
- Vote menu and vote confirm menu
- Compare candidates from Vote or a candidate’s voting profile. Players without voting permission and players with a locked ballot open the comparison picker directly from the same slot. Choose two active candidates to see their bios and perks. The command `/mayor compare <first> <second>` opens the same comparison.
- Open Status for Election history and the Hall of Fame. Election history lists completed terms. Hall of Fame ranks mayors by wins, with the most recent win breaking ties.
- The bell toggles private voting reminders. A glowing bell means reminders are on. You get one reminder in the last 24 hours of a round if you are online, eligible and have not voted.
- Candidate menu
- Candidate perk catalog, section, and selected-perks menus
- Candidate custom perk request menu
- Apply menus
- Step-down confirm menus
- Mayor profile menu

The comparison menu shows bios and selected perks without vote totals. Use its page buttons for longer perk lists. Set the labels under `menus.candidate_comparison` and move slots under `layouts.candidate_comparison` in [gui.yml](examples/gui.yml).

During first-round voting, servers with endorsements enabled show endorsement counts and buttons on voting profiles and candidate comparisons. Endorsing someone does not cast a ballot. You can change your endorsement. Click either head for the full profile, or choose **Go to ballot** to vote.

History and the Hall of Fame share `layouts.election_archive`. The comparison picker uses `layouts.candidate_picker`. The status clock counts down while the inventory is open. When the schedule is paused or disabled, the clock shows that state instead.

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

Edit the existing `layouts` section at the bottom of [gui.yml](examples/gui.yml). Each inventory has its own entry. Count slots from zero, left to right, nine per row. The main menu has slots 0–44. Status is at 4, Vote at 20, Run for office at 22, My campaign at 24, Staff at 40 and Voting reminders at 44. In Status, the live ranking is at 4, Current mayor at 19, Timeline at 21, Election history at 23, Hall of Fame at 25 and Back at 36. Compare candidates is at 48 in Vote. Check existing layout swaps against these positions when upgrading.

To swap Vote with Apply and swap Staff with the reminder bell, change the `main` entry to match this example.

```yaml
layouts:
  main: [[20, 22], [40, 44]]
```

The entire slot moves, including its click action. An empty slot or border pane moves back to the old position. A group such as `[20, 22, 24]` moves 20 to 22, 22 to 24 and 24 to 20. Use each slot only once per menu. Invalid groups or out-of-range slots leave that menu in its original layout and log a warning. Set `main: []` to reset it.

Layouts apply to every page and language. They keep the inventory size, permission checks and available actions. A hidden button stays hidden. Anvil input slots stay fixed. No other menu plugin is required.

To confirm an anvil prompt, left-click or right-click the paper in the result slot. Close the prompt to cancel. The menu processes one click at a time and ignores extra clicks until the next server tick.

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

Each time a player opens a menu, MayorSystem reads their game language. For Canadian French, it looks up each key in `lang/fr_ca.yml`, then `lang/fr.yml`, then the server's `gui.yml`, then the bundled defaults. Missing translations keep all other customizations intact. A list replaces the whole list. Keep placeholders such as `%name%` and `%term%` in translated text. Language files only supply text. Keep layouts in `gui.yml`.

Save the files as UTF-8, run `/mayor admin reload` and reopen the menu. MayorSystem reads up to 128 language files of at most 1 MiB each. It skips malformed language files and logs a warning. It never fills in or rewrites those files. Chat messages still use `messages.yml`, and perk names from the catalog still use `config.yml`.
