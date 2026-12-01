"""Run the fixed, reviewed JDBC tool inside the existing pilot; no infrastructure mutations.

Requires the existing Azure CLI Python installation, authenticated operator, compiled
Java classes and private local .env. Only three source DB fields cross the protected
stdin channel. No credentials in command arguments, temporary files or reports.
"""
from pathlib import Path
from types import SimpleNamespace
import argparse
import base64
import json
import os
import re
import secrets
import sys
import time
import zipfile
from urllib.parse import urlparse


def source_credentials(path):
    values = {}
    for line in path.read_text(encoding="utf-8-sig").splitlines():
        match = re.fullmatch(r"\s*([A-Z][A-Z0-9_]*)\s*=\s*(.*)", line)
        if match:
            value = match[2].strip()
            if len(value) >= 2 and value[0] == value[-1] and value[0] in "\"'":
                value = value[1:-1]
            values[match[1]] = value
    result = {"url": values.get("DB_JDBC_URL", ""), "user": values.get("DB_USERNAME", ""),
              "password": values.get("DB_PASSWORD", "")}
    host = urlparse(result["url"].removeprefix("jdbc:")).hostname or ""
    if not host.endswith(".render.com") or not all(result.values()):
        raise RuntimeError("SOURCE_CONFIGURATION_REJECTED")
    return result


def safe_report(output):
    reports = []
    allowed = {"state", "fingerprint", "changedRows", "remappedIdentities", "sourceCounts",
               "backupSchema", "valuesVerified", "sourceReadOnly"}
    for line in output.splitlines():
        if line.startswith("MIGRATION_FAILED "):
            code = line.removeprefix("MIGRATION_FAILED ")
            raise RuntimeError(code if re.fullmatch(r"[A-Z_0-9]{3,80}", code) else "MIGRATION_FAILED")
        if not line.startswith("MIGRATION_REPORT "):
            continue
        report = json.loads(line.removeprefix("MIGRATION_REPORT "))
        if not isinstance(report, dict) or not set(report).issubset(allowed):
            raise RuntimeError("UNSAFE_REPORT_REJECTED")
        for key, value in report.items():
            if key == "sourceCounts":
                if not isinstance(value, dict) or any(not re.fullmatch(r"[a-z][a-z0-9_]*", k)
                                                      or type(v) is not int or v < 0 for k, v in value.items()):
                    raise RuntimeError("UNSAFE_REPORT_REJECTED")
            elif key == "fingerprint" and not re.fullmatch(r"[a-f0-9]{64}", str(value)):
                raise RuntimeError("UNSAFE_REPORT_REJECTED")
            elif key == "backupSchema" and not re.fullmatch(r"gymvip_migration_backup_[a-f0-9]{32}|NO_CHANGES", str(value)):
                raise RuntimeError("UNSAFE_REPORT_REJECTED")
            elif key == "state" and value not in ("PREVIEW", "COMMITTED"):
                raise RuntimeError("UNSAFE_REPORT_REJECTED")
            elif key in ("changedRows", "remappedIdentities") and (type(value) is not int or value < 0):
                raise RuntimeError("UNSAFE_REPORT_REJECTED")
            elif key in ("valuesVerified", "sourceReadOnly") and type(value) is not bool:
                raise RuntimeError("UNSAFE_REPORT_REJECTED")
        reports.append(report)
    if len(reports) != 1 or "MIGRATION_DONE" not in output.splitlines():
        raise RuntimeError("MIGRATION_NOT_CONFIRMED")
    return reports[0]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("mode", choices=("inspect", "apply"))
    parser.add_argument("--fingerprint")
    args = parser.parse_args()
    if args.mode == "apply" and (os.environ.get("GYMVIP_MIGRATION_APPROVED") != "RENDER_TEST_DATA_TO_AZURE_KEEP_SOURCE"
                                or not re.fullmatch(r"[a-f0-9]{64}", args.fingerprint or "")):
        raise RuntimeError("APPROVED_PREVIEW_REQUIRED")
    repo = Path(__file__).resolve().parents[3]
    credentials = source_credentials(repo / ".env")
    classes = repo / "target/classes"
    files = list((classes / "com/gymvip/util").glob("PilotDataMigration*.class"))
    if not files:
        raise RuntimeError("COMPILE_REVIEWED_TOOL_FIRST")
    jar = repo / "target/pilot-data-migration.jar"
    with zipfile.ZipFile(jar, "w", zipfile.ZIP_DEFLATED) as z:
        for file in files:
            z.write(file, file.relative_to(classes).as_posix())
    from azure.cli.core import get_default_cli
    from azure.cli.command_modules.containerapp._clients import ContainerAppClient
    from azure.cli.command_modules.containerapp._ssh_utils import WebSocketConnection, SSH_INPUT_PREFIX, SSH_TERM_RESIZE_PREFIX
    from websocket import WebSocketTimeoutException
    cmd = SimpleNamespace(cli_ctx=get_default_cli())
    rg, name = "rg-gymvip", "gymvip-api-pilot"
    app = ContainerAppClient.show(cmd, rg, name)
    if (app["properties"]["latestRevisionName"] != app["properties"]["latestReadyRevisionName"]
            or app["properties"]["template"]["scale"]["maxReplicas"] != 1):
        raise RuntimeError("PILOT_NOT_READY")
    revision = app["properties"]["latestReadyRevisionName"]
    replicas = ContainerAppClient.list_replicas(cmd, rg, name, revision)
    replicas = replicas.get("value", []) if isinstance(replicas, dict) else replicas
    if not replicas:
        raise RuntimeError("WAKE_EXISTING_API_WITH_READINESS_FIRST")
    container = app["properties"]["template"]["containers"][0]["name"]
    connection = WebSocketConnection(cmd, rg, name, revision, replicas[0]["name"], container, "sh")
    connection._socket.settimeout(3)
    nonce = secrets.token_hex(8)
    remote = "/tmp/gymvip-migration-" + nonce
    buffer = ""

    def send(text):
        connection.send(SSH_INPUT_PREFIX + text.encode("utf-8"))

    def wait(marker, timeout=90):
        nonlocal buffer
        until = time.monotonic() + timeout
        while time.monotonic() < until:
            if re.search(r"(?:^|\n)" + re.escape(marker) + r"\r?(?:\n|$)", buffer):
                return
            if "\nMIGRATION_FAILED " in buffer:
                # Only a sanitized code is released, never raw terminal content.
                safe_report(buffer)
            try:
                packet = connection.recv()
            except WebSocketTimeoutException:
                continue
            if not packet:
                break
            if isinstance(packet, bytes) and len(packet) > 2 and packet[0] == 0:
                buffer += packet[2:].decode("utf-8", "replace")
            if len(buffer) > 200000:
                raise RuntimeError("CONSOLE_OUTPUT_LIMIT")
        raise RuntimeError("CONSOLE_MARKER_TIMEOUT")

    try:
        connection.send(SSH_TERM_RESIZE_PREFIX + b'{"Width":120,"Height":40}')
        marker = "PRIVATE_CHANNEL_" + nonce
        send("stty -echo; stty -a | grep -Eq '(^|[ ;])-echo([ ;]|$)' && printf '\\n" + marker + "\\n'\n")
        wait(marker)
        buffer = ""
        send("umask 077; : > " + remote + ".b64\n")
        payload = base64.b64encode(jar.read_bytes()).decode("ascii")
        for offset in range(0, len(payload), 600):
            send("printf '%s' '" + payload[offset:offset + 600] + "' >> " + remote + ".b64\n")
        marker = "UPLOADED_" + nonce
        send("base64 -d " + remote + ".b64 > " + remote + ".jar; printf '\\n" + marker + "\\n'\n")
        wait(marker)
        buffer = ""
        suffix = " " + args.fingerprint if args.mode == "apply" else ""
        send("java -Xmx192m -cp '" + remote + ".jar:/app/libs/*' com.gymvip.util.PilotDataMigration "
             + args.mode + suffix + "; printf '\\nFINISHED_" + nonce + "\\n'\n")
        wait("MIGRATION_INPUT_READY")
        private_input = base64.b64encode(json.dumps(credentials).encode()).decode()
        credentials.clear()
        send(private_input + "\n")
        private_input = None
        wait("FINISHED_" + nonce, 240)
        report = safe_report(buffer)
        print(json.dumps(report, separators=(",", ":")))
        # Metadata only: fingerprints/counts/schema name; never the copied rows.
        out = repo / ("target/pilot-migration-" + args.mode + ".json")
        out.write_text(json.dumps(report, indent=2), encoding="utf-8")
    finally:
        credentials.clear()
        try:
            send("rm -f " + remote + ".jar " + remote + ".b64; exit\n")
        except Exception:
            pass
        connection._socket.close()


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        message = str(error)
        code = message if re.fullmatch(r"[A-Z_0-9]{3,80}", message) else type(error).__name__
        print(json.dumps({"state": "FAILED", "code": code}))
        sys.exit(2)
