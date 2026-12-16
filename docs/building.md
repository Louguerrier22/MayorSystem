# Building

## Plugin Jar
```bash
./gradlew clean build
```

The normal plugin jar is written to `build/libs/`.

Use `build/libs/MayorSystem-<version>.jar` for server installs and Modrinth uploads.
Do not upload `-api`, `-sources`, `-javadoc`, or `-all` jars to Modrinth; those are not the normal server plugin upload artifact.

## Addon API Package
MayorSystem provides the addon API on Maven Central so addon developers can use `mavenCentral()` with no repository credentials:

```text
io.github.louguerrier22:mayorsystem-api:<version>
```

Addon projects should use the API package as a `compileOnly` dependency. The full MayorSystem plugin jar is still required on the server at runtime.

Run `./gradlew apiJar` to build the API for this checkout. For 1.2.0, the output is `build/api-libs/MayorSystem-1.2.0-api.jar`. Use it to compile addons that listen for election events added in 1.2.0.

## Local Fat Jar
```bash
./gradlew shadowJar
```

Use the `-all` jar for local tests and the [offline storage tool](storage.md#offline-backups-and-backend-transfers). Use the normal jar for server installs and uploads.

## Documentation site

Use Node.js 22.23.4 or newer for the Astro build. From the repository root, run `npm ci` and `npm run build`. The static files are written to `dist/`. The site build uses the latest public GitHub release when available and falls back to `src/data/project.json` when offline. These npm dependencies are separate from the plugin JAR.

## Verification

Use Java 21 and Python 3.10 or later. Run the scripts from the project root. On Windows use `gradlew.bat` and `python`.

```sh
./gradlew build electionBenchmark
python3 scripts/storage-compatibility.py /path/to/previous/MayorSystem-1.1.10.jar
```

The benchmark checks vote counts, rankings and filters at 100, 1,000 and 10,000 candidates. It prints timings without imposing a hardware-specific speed target.

Use a trusted previous server JAR. The compatibility check loads its database implementation and alternates old and current reads and writes on fresh SQLite files. Add `--mysql` with Docker running and the `mysql:8.4` image available locally. That option also runs the full test suite, including transfers and failed-insert rollback, using disposable loopback databases. Use `--offline` when Gradle dependencies are cached. Pull requests to main run these checks against their base revision.

### Paper smoke test

Use a trusted Paper test installation with an accepted `eula.txt` beside the Paper JAR and a compatible LuckPerms Bukkit JAR. The script creates a temporary server bound to loopback with fresh plugin data. It sets a forced winner, then writes slot 27 to `layouts/vote_confirm.yml` (valid slots are 0–26). Both validate and reload must reject the edit, leave the file untouched and keep the forced winner active. The script restores the layout, reloads the original settings, checks the election preview and stops the server. It leaves the test installation alone. Use `--cache` with a test server directory to reuse cached libraries or `--java` to choose the Java executable.

```sh
python3 scripts/paper-smoke.py --paper /path/to/paper.jar --luckperms /path/to/LuckPerms.jar --plugin build/libs/MayorSystem-1.2.0.jar
```

### Upgrade a test server

Add `--upgrade-from /path/to/MayorSystem-1.2.0.jar` to the Paper command above. Use a trusted release. For versions with per-menu files, the test also checks that an existing custom layout survives the upgrade. Repeat with each version you support.

The script starts the old plugin twice with a temporary SQLite database. Between starts it sets a custom menu title and inserts a winner, two candidates and one ballot. Alice must beat Aaron by that vote, even though Aaron would win an alphabetical tie. It then replaces the JAR, checks the loaded version, validates and reloads the settings, and previews the election. It checks the records and title after shutdown, edits `layouts/main.yml` and starts the new plugin again to verify the edit survives. Use the separate storage compatibility test above for backend rollback checks.
