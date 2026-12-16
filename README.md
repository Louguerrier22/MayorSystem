# MayorSystem

MayorSystem is a configurable Paper 1.21.4+ mayor election plugin for servers that want scheduled terms, candidates, voting, elected mayors, server-wide perks, displays, admin tools, addon support, and configurable plugin/command titles.

![MayorSystem Banner](docs/images/banner.png)

![Status Badge](https://img.shields.io/badge/status-active-brightgreen)
![Paper Badge](https://img.shields.io/badge/paper-1.21.4%2B-blue)
![Java Badge](https://img.shields.io/badge/java-21-orange)
[![Ask DeepWiki](https://deepwiki.com/badge.svg)](https://deepwiki.com/Louguerrier22/MayorSystem)

## Features
- Scheduled election terms with configurable vote windows.
- Candidate applications with playtime and economy requirements.
- Voting, vote changes, fake vote adjustments, and force-election tools.
- [Election history, Hall of Fame, candidate comparisons and opt-in reminders](docs/commands/player.md).
- [Optional runoffs, endorsements, consecutive term limits and voting privacy](docs/configuration.md#optional-election-rules).
- Mayor perk catalog with sections, pick limits, custom perk requests, and bonus terms.
- Optional Mayor NPC and leaderboard hologram displays.
- Optional LuckPerms rank reward and DeluxeTags tag reward for the current mayor.
- Drop-in optional integrations with Vault, PlaceholderAPI, Citizens, FancyNpcs, DecentHolograms, FancyHolograms, SystemSellAddon, and SystemSkyblockStyleAddon.
- Opt-in DiscordSRV election announcements and Plan election statistics.
- [Rearrange inventory buttons](docs/menus.md#change-button-positions) in `layouts/` and [translate menus](docs/menus.md#translate-menus) by client language.
- Admin menus, health checks, audit log, reload tools, and config default sync.
- Public addon API for snapshots, events, and addon-provided perk sections.

## Screenshots

These images show an earlier layout. See the [current menu guide](docs/menus.md#player-menus) for button locations.

![Main Menu](docs/images/main-menu.png)

![Vote Menu](docs/images/vote-menu.png)

![Mayor Card](docs/images/mayor-card.png)

![Mayor NPC](docs/images/mayor-npc.png)

![Leaderboard Hologram](docs/images/leaderboard-hologram.png)

![Candidate Menu](docs/images/candidate-menu.png)

![Perk Catalog](docs/images/perk-catalog.png)

![Admin Menu](docs/images/admin-menu.png)

![Election Settings](docs/images/election-settings.png)

![Audit Log](docs/images/audit-log.png)

## Requirements
- Paper 1.21.4+
- Java 21

The plugin is built against the Paper 1.21.4 API baseline and is intended to run on Paper 1.21.4+ servers, including the newer 26.x Paper line when the server itself meets Paper's Java requirements.

Optional plugins and MayorSystem addons are auto-detected when installed. Most integrations are drop-in: install the other plugin, restart the server, then finish any small settings from the in-game admin menus. See [Integrations](docs/integrations.md).

## Quick Start
1. Drop `MayorSystem-<version>.jar` into `plugins/`.
2. Start the server once so `config.yml`, `messages.yml`, `gui.yml` and the `layouts/` folder are created.
3. Set the date, time and UTC offset when the first mayor’s term begins. Voting opens one vote window earlier. Replace the example timestamp with your own.
   ```text
   /mayor admin settings first_term_start 2030-03-01T00:00:00-05:00
   ```
4. Configure term length, vote window, apply requirements, displays, and perks from `/mayor admin`. Use config files only when you want deeper control.
5. Run `/mayor` in game.

Startup adds missing keys to the three main YAML files. Reload uses defaults in memory. After editing a [layout](docs/menus.md#change-button-positions), run `/mayor admin validate`, then `/mayor admin reload` and reopen the menu.

**Upgrading from 1.1.10?** Stop all writers and back up the plugin folder and database first. The upgrade adds tables. [Check downgrade compatibility](docs/storage.md#downgrading-the-plugin) before reverting.

## Documentation
- [Official website](https://louguerrier22.github.io/MayorSystem/)
- [Full docs hub](docs/README.md)
- [Commands](docs/commands/README.md)
- [Permissions](docs/permissions.md)
- [Configuration](docs/configuration.md)
- [Integrations](docs/integrations.md)
- [Storage](docs/storage.md)
- [PlaceholderAPI placeholders](docs/placeholders.md)
- [Menus](docs/menus.md)
- [Addon API](docs/addons/README.md)
- [How to make an addon](docs/addons/how-to-make-addon.md)
- [Architecture logic maps](docs/logic-map/README.md)
- [DeepWiki comparison](docs/deepwiki.md)
- [LuckPerms setup](docs/LUCKPERMS_SETUP.md)

## Build
```bash
./gradlew clean build
```

The normal plugin jar is written to `build/libs/`.
For Modrinth uploads and server installs, use `build/libs/MayorSystem-<version>.jar`, not an addon API or `-all` jar.

The Maven Central example uses the 1.1.5 API. For 1.2.0 election events, [build the matching API JAR](docs/building.md#addon-api-package).

<!-- Only bump this API coordinate after manually running the publish-maven-central-api GitHub Actions workflow for that version. -->

```kotlin
compileOnly("io.github.louguerrier22:mayorsystem-api:1.1.5")
```

See [Building](docs/building.md) and [How to make an addon](docs/addons/how-to-make-addon.md) for local plugin build and addon setup details.

## Support
- Use `/mayor admin health` for environment and integration checks.
- Use `/mayor admin performance` to check queued writes and database latency.
- Use `/mayor admin simulate` to preview the winner without ending the election.
- Use `/mayor admin audit` to review staff changes.
- Use `/mayor admin doctor <player>` to check voting, application and display reward eligibility.
- Run `/mayor admin validate` before applying file edits with `/mayor admin reload`.
- Stop the server before [backing up elections or moving between SQLite and MySQL](docs/storage.md#offline-backups-and-backend-transfers).
- Detailed troubleshooting is in [docs/README.md](docs/README.md).

## License
MayorSystem is licensed under the MIT License. See [LICENSE](LICENSE).
