import argparse
from contextlib import closing
import queue
import re
import shutil
import socket
import sqlite3
import subprocess
import tempfile
import threading
import time
from pathlib import Path
from zipfile import ZipFile


def prepare(folder, args):
    eula = args.paper.parent / "eula.txt"
    if not eula.exists() or "eula=true" not in eula.read_text().splitlines():
        raise SystemExit("Use a Paper test installation with an accepted eula.txt.")
    shutil.copyfile(eula, folder / "eula.txt")
    plugins = folder / "plugins"
    (plugins / "bStats").mkdir(parents=True)
    (plugins / "bStats/config.yml").write_text("enabled: false\n")
    shutil.copyfile(args.luckperms, plugins / "LuckPerms.jar")
    shutil.copyfile(args.upgrade_from or args.plugin, plugins / "MayorSystem.jar")
    for path in ("cache", "libraries", "plugins/LuckPerms/libs"):
        source = (args.cache or args.paper.parent) / path
        if source.is_dir():
            shutil.copytree(source, folder / path)
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    (folder / "server.properties").write_text(
        f"server-ip=127.0.0.1\nserver-port={port}\nonline-mode=true\nwhite-list=true\n"
        "enable-rcon=false\nview-distance=2\nsimulation-distance=3\ngenerate-structures=false\n"
    )


def check_reload(folder, command):
    command("validate", "Configuration validation passed.")
    command("doctor Nobody", "Choose a player who is online on this server.")
    command("simulate", "No eligible candidates.")
    command("performance", "pending,")
    config = folder / "plugins/MayorSystem/config.yml"
    forced = (
        "admin:\n  forced_mayor:\n    '0':\n"
        "      uuid: '00000000-0000-0000-0000-000000000123'\n      name: Alice\n"
    )
    original = config.read_text(encoding="utf-8")
    config.write_text(original.replace("admin:\n", forced, 1), encoding="utf-8")
    command("reload", "Reload complete")
    command("simulate", "Preview for term 1: Alice is the forced winner.")
    layout = config.parent / "layouts" / "vote_confirm.yml"
    valid_layout = layout.read_bytes()
    invalid = b"groups: [[0, 27]]\n"
    layout.write_bytes(invalid)
    config.write_text(original, encoding="utf-8")
    command("validate", "Configuration validation failed at layouts/vote_confirm.yml")
    command("reload", "Configuration validation failed at layouts/vote_confirm.yml")
    command("simulate", "Alice is the forced winner.")
    if layout.read_bytes() != invalid:
        raise RuntimeError("The rejected layout was overwritten")
    layout.write_bytes(valid_layout)
    command("settings reload", "Reload complete")
    command("simulate", "No eligible candidates.")


def smoke(folder, args, checks=None):
    with ZipFile(folder / "plugins/MayorSystem.jar") as jar:
        descriptor = jar.read("plugin.yml").decode()
        version = re.search(r"(?m)^version:\s*(\S+)", descriptor)[1].strip("'\"")
    enabled = False

    lines = queue.Queue()
    process = subprocess.Popen(
        [args.java, "-Xms512M", "-Xmx1536M", "-XX:ActiveProcessorCount=4",
         "-jar", str(args.paper.resolve()), "--nogui"],
        cwd=folder, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
        text=True, encoding="utf-8", errors="replace"
    )

    def read():
        for line in process.stdout:
            lines.put(re.sub(r"\x1b\[[0-9;]*m", "", line.rstrip()))
        lines.put(None)

    def expect(expected, timeout=30, retry_changes=False):
        nonlocal enabled
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            try:
                line = lines.get(timeout=max(0, deadline - time.monotonic()))
            except queue.Empty:
                break
            if line is None:
                if expected is None:
                    return
                raise RuntimeError(f"Paper exited before {expected}")
            print(line, flush=True)
            if line.endswith(f"[MayorSystem] Enabling MayorSystem v{version}"):
                enabled = True
            if " ERROR]" in line or "Exception in thread" in line:
                raise RuntimeError("Paper logged an error")
            if expected is not None and expected in line:
                return True
            if retry_changes and "Configuration changed while it was being checked." in line:
                return False
        raise TimeoutError(f"Did not see {expected}")

    def command(name, result):
        for _ in range(3):
            print(f"mayor admin {name}", file=process.stdin, flush=True)
            if expect(result, retry_changes=name in ("validate", "reload", "settings reload")):
                return
        raise RuntimeError(f"Settings kept changing during {name}")

    reader = threading.Thread(target=read, daemon=True)
    reader.start()
    try:
        expect("[LuckPerms] Successfully enabled", 180)
        expect("[MayorSystem] Ready.", 120)
        if not enabled:
            raise RuntimeError(f"Expected MayorSystem {version}")
        if checks:
            checks(folder, command)
        print("stop", file=process.stdin, flush=True)
        deadline = time.monotonic() + 60
        expect("[MayorSystem] Disabling MayorSystem")
        expect(None, max(0, deadline - time.monotonic()))
        if process.wait(timeout=max(0, deadline - time.monotonic())) != 0:
            raise RuntimeError("Paper shutdown failed")
    finally:
        if process.poll() is None:
            try:
                print("stop", file=process.stdin, flush=True)
                process.wait(timeout=30)
            except (BrokenPipeError, subprocess.TimeoutExpired):
                process.kill()
                process.wait()
        reader.join(timeout=5)


def upgrade(folder, args):
    smoke(folder, args)
    data = folder / "plugins/MayorSystem"
    layout = data / "layouts/main.yml"
    existing_layout = layout.is_file()
    custom_layout = "groups: [[20, 22]]\n"
    if existing_layout:
        layout.write_text(custom_layout, encoding="utf-8")
    gui = data / "gui.yml"
    original = gui.read_text(encoding="utf-8")
    custom = "<gold>Election Test Hall</gold>"
    gui.write_text(re.sub(r"(?m)^    title: .*", f"    title: {custom}", original, count=1), encoding="utf-8")
    config = data / "config.yml"
    settings = config.read_text(encoding="utf-8")
    settings, count = re.subn(r"(?m)^  tie_policy: .*$", "  tie_policy: ALPHABETICAL", settings)
    if count != 1:
        raise RuntimeError("Expected one tie policy in the previous config")
    config.write_text(settings, encoding="utf-8")
    database = data / "elections.db"
    rival = "00000000-0000-0000-0000-000000000333"
    candidate = "00000000-0000-0000-0000-000000000111"
    voter = "00000000-0000-0000-0000-000000000222"
    with closing(sqlite3.connect(database)) as db, db:
        db.execute("INSERT INTO candidates(term,uuid,name,status,applied_at,bio) VALUES(8,?,'Alice','ACTIVE',?,?)",
                   (candidate, "2025-01-01T00:00:00Z", "Old campaign"))
        db.execute("INSERT INTO candidates(term,uuid,name,status,applied_at,bio) VALUES(8,?,'Aaron','ACTIVE',?,?)",
                   (rival, "2025-01-01T00:00:00Z", "Rival"))
        db.execute("INSERT INTO votes(term,voter_uuid,candidate_uuid) VALUES(8,?,?)", (voter, candidate))
        db.execute("INSERT INTO terms(term,winner_uuid,winner_name) VALUES(7,?,'Alice')", (candidate,))

    def verify():
        if existing_layout and layout.read_text(encoding="utf-8") != custom_layout:
            raise RuntimeError("Lost pre-upgrade layout")
        if not re.search(r"(?m)^  tie_policy: .*ALPHABETICAL", config.read_text(encoding="utf-8")):
            raise RuntimeError("Lost alphabetical tie policy")
        if custom not in gui.read_text(encoding="utf-8"):
            raise RuntimeError("Lost custom menu title")
        with closing(sqlite3.connect(database)) as db:
            for query, expected in (
                ("SELECT uuid,name,status,bio FROM candidates WHERE term=8 AND name='Alice'", (candidate, "Alice", "ACTIVE", "Old campaign")),
                ("SELECT uuid,status FROM candidates WHERE term=8 AND name='Aaron'", (rival, "ACTIVE")),
                ("SELECT voter_uuid,candidate_uuid FROM votes WHERE term=8", (voter, candidate)),
                ("SELECT winner_uuid,winner_name FROM terms WHERE term=7", (candidate, "Alice")),
            ):
                if db.execute(query).fetchall() != [expected]:
                    raise RuntimeError(f"Election data changed: {query}")

    smoke(folder, args)
    verify()
    shutil.copyfile(args.plugin, folder / "plugins/MayorSystem.jar")

    def check_upgrade(_, command):
        command("validate", "Configuration validation passed.")
        command("reload", "Reload complete")
        command("simulate", "Preview for term 9: Alice would win.")

    smoke(folder, args, check_upgrade)
    verify()
    if len(list(layout.parent.glob("*.yml"))) != 60 or not layout.is_file():
        raise RuntimeError("Missing generated inventory layouts")
    custom_layout = "groups: [[20, 24]]\n"
    layout.write_text(custom_layout, encoding="utf-8")
    smoke(folder, args, check_upgrade)
    verify()
    if layout.read_text(encoding="utf-8") != custom_layout:
        raise RuntimeError("Lost layout after restart")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Start an isolated loopback Paper server with LuckPerms.")
    parser.add_argument("--paper", type=Path, required=True)
    parser.add_argument("--luckperms", type=Path, required=True)
    parser.add_argument("--plugin", type=Path, required=True)
    parser.add_argument("--upgrade-from", type=Path)
    parser.add_argument("--cache", type=Path)
    parser.add_argument("--java", default="java")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="mayorsystem-paper-") as directory:
        prepare(Path(directory), args)
        if args.upgrade_from:
            upgrade(Path(directory), args)
        else:
            smoke(Path(directory), args, check_reload)
    print("Paper smoke test passed")
