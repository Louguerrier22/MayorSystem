import argparse
import queue
import re
import shutil
import socket
import subprocess
import tempfile
import threading
import time
from pathlib import Path


def prepare(folder, args):
    eula = args.paper.parent / "eula.txt"
    if not eula.exists() or "eula=true" not in eula.read_text().splitlines():
        raise SystemExit("Use a Paper test installation with an accepted eula.txt.")
    shutil.copyfile(eula, folder / "eula.txt")
    plugins = folder / "plugins"
    (plugins / "bStats").mkdir(parents=True)
    (plugins / "bStats/config.yml").write_text("enabled: false\n")
    shutil.copyfile(args.luckperms, plugins / "LuckPerms.jar")
    shutil.copyfile(args.plugin, plugins / "MayorSystem.jar")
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


def smoke(folder, args):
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

    def expect(expected, timeout=30):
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
            if " ERROR]" in line or "Exception in thread" in line:
                raise RuntimeError("Paper logged an error")
            if expected is not None and expected in line:
                return
        raise TimeoutError(f"Did not see {expected}")

    def command(name, result):
        print(f"mayor admin {name}", file=process.stdin, flush=True)
        expect(result)

    reader = threading.Thread(target=read, daemon=True)
    reader.start()
    try:
        expect("[LuckPerms] Successfully enabled", 180)
        expect("[MayorSystem] Ready.", 120)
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


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Start an isolated loopback Paper server with LuckPerms.")
    parser.add_argument("--paper", type=Path, required=True)
    parser.add_argument("--luckperms", type=Path, required=True)
    parser.add_argument("--plugin", type=Path, required=True)
    parser.add_argument("--cache", type=Path)
    parser.add_argument("--java", default="java")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="mayorsystem-paper-") as directory:
        prepare(Path(directory), args)
        smoke(Path(directory), args)
    print("Paper smoke test passed")
