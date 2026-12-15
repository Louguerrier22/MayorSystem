import argparse
import os
import re
import secrets
import subprocess
import time
from pathlib import Path


def compatibility(env, offline):
    wrapper = r".\gradlew.bat" if os.name == "nt" else "./gradlew"
    args = [wrapper, "storageCompatibility", "--console=plain"]
    if "MAYOR_FIXTURE_PORT" in env:
        args.extend(["test", "--rerun"])
        env["MAYORSYSTEM_TEST_MYSQL_PORT"] = env["MAYOR_FIXTURE_PORT"]
        env["MAYORSYSTEM_TEST_MYSQL_PASSWORD"] = env["MAYOR_FIXTURE_PASSWORD"]
    if offline:
        args.append("--offline")
    subprocess.run(args, check=True, env=env)


def mysql(env, offline):
    password = secrets.token_hex(24)
    container = subprocess.check_output(
        ["docker", "run", "--rm", "--pull=never", "--detach", "--tmpfs", "/var/lib/mysql",
         "--publish", "127.0.0.1::3306", "-e", "MYSQL_ROOT_PASSWORD", "-e", "MYSQL_PASSWORD",
         "-e", "MYSQL_DATABASE=mayor_parity", "-e", "MYSQL_USER=parity", "mysql:8.4"],
        env=dict(env, MYSQL_ROOT_PASSWORD=secrets.token_hex(24), MYSQL_PASSWORD=password), text=True
    ).strip()
    if not re.fullmatch("[0-9a-f]{64}", container):
        raise RuntimeError("Unexpected Docker container id")
    try:
        address = subprocess.check_output(["docker", "port", container, "3306/tcp"], text=True).strip()
        if not re.fullmatch(r"127\.0\.0\.1:\d+", address):
            raise RuntimeError("Expected a loopback MySQL port")
        for _ in range(90):
            if subprocess.run(["docker", "exec", container, "mysqladmin", "ping", "--protocol=tcp",
                               "--silent"], capture_output=True).returncode == 0:
                break
            time.sleep(1)
        else:
            raise TimeoutError("Disposable MySQL did not start")
        subprocess.run(
            ["docker", "exec", "-i", container, "sh", "-c", 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -u root'],
            input="CREATE DATABASE mayor_restore; CREATE DATABASE mayor_failed; "
                  "GRANT ALL ON mayor_restore.* TO 'parity'@'%'; GRANT ALL ON mayor_failed.* TO 'parity'@'%';",
            text=True, check=True
        )
        compatibility(dict(env, MAYOR_FIXTURE_PORT=address.split(":")[1], MAYOR_FIXTURE_PASSWORD=password), offline)
    finally:
        subprocess.run(["docker", "stop", container], check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Verify storage upgrades and rollbacks using a trusted previous jar.")
    parser.add_argument("previous", type=Path)
    parser.add_argument("--mysql", action="store_true", help="Also use a disposable local mysql:8.4 container")
    parser.add_argument("--offline", action="store_true")
    args = parser.parse_args()
    env = dict(os.environ, MAYOR_PREVIOUS_JAR=str(args.previous.resolve(strict=True)))
    env.pop("MAYOR_FIXTURE_PORT", None)
    env.pop("MAYOR_FIXTURE_PASSWORD", None)
    env.pop("MAYORSYSTEM_TEST_MYSQL_PORT", None)
    env.pop("MAYORSYSTEM_TEST_MYSQL_PASSWORD", None)
    if args.mysql:
        mysql(env, args.offline)
    else:
        compatibility(env, args.offline)
