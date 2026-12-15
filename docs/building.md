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

When built locally, addon API artifacts are written to `build/api-libs/` so they are kept separate from the server plugin jar.

## Local Fat Jar
```bash
./gradlew shadowJar
```

Use the `-all` jar for local tests and the [offline storage tool](storage.md#offline-backups-and-backend-transfers). Use the normal jar for server installs and uploads.

## Verification

Use Java 21 and Python 3.10 or later. Run the scripts from the project root. On Windows use `gradlew.bat` and `python`.

```sh
./gradlew build electionBenchmark
python3 scripts/storage-compatibility.py /path/to/previous/MayorSystem-1.1.10.jar
```

The benchmark checks vote counts, rankings and filters at 100, 1,000 and 10,000 candidates. It prints timings without imposing a hardware-specific speed target.

Use a trusted previous server JAR. The compatibility check loads its database implementation and alternates old and current reads and writes on fresh SQLite files. Add `--mysql` with Docker running and the `mysql:8.4` image available locally. That option also runs the full test suite, including transfers and failed-insert rollback, using disposable loopback databases. Use `--offline` when Gradle dependencies are cached. Pull requests to main run these checks against their base revision.

### Paper smoke test

Use a trusted Paper test installation with an accepted `eula.txt` beside the Paper JAR and a compatible LuckPerms Bukkit JAR. The script creates a temporary server bound to loopback with fresh plugin data. It checks startup, the admin commands, a forced winner, rejection of an invalid layout, recovery and shutdown. It leaves the test installation alone. Use `--cache` with a test server directory to reuse cached libraries or `--java` to choose the Java executable.

```sh
python3 scripts/paper-smoke.py --paper /path/to/paper.jar --luckperms /path/to/LuckPerms.jar --plugin build/libs/MayorSystem-1.1.10.jar
```
