"""Verify one-worker parity through the HGSDLC HTTP API, PostgreSQL, and real Git worktrees."""

import argparse
import base64
import contextlib
import hashlib
import io
import json
import os
import secrets
import shlex
import shutil
import socket
import subprocess
import sys
import tarfile
import tempfile
import time
import urllib.error
import urllib.request
import uuid
import zipfile
from pathlib import Path

LAB = Path(__file__).resolve().parents[1]
REPO = LAB.parents[1]
JAR = "human-guided-sdlc-0.0.1-SNAPSHOT.jar"
FLOW = (LAB / "fixtures/runtime-flow.yaml").read_text(encoding="utf-8")
REQUIREMENTS = "# Проверка\nПустая строка и UTF-8.\n\n".encode()
DIGEST = hashlib.sha256(REQUIREMENTS).hexdigest()
LOOPBACK = "-DsocksNonProxyHosts=127.0.0.1|localhost"


def command(*args, env=None, cwd=None, input_text=None, raw=False):
    result = subprocess.run(args, cwd=cwd, env=env, input=input_text, capture_output=True,
                            text=not raw, timeout=100, check=False)
    if result.returncode:
        raise RuntimeError(f"{Path(args[0]).name} exited {result.returncode}\n{result.stderr}")
    return result.stdout if raw else result.stdout.strip()


def port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def until(predicate, seconds=100):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        value = predicate()
        if value:
            return value
        time.sleep(0.25)
    raise AssertionError("Expected state did not arrive before the deadline")


class Postgres:
    username = "worker_lab"

    def __init__(self, resources, root, java, jar):
        self.java = java
        self.env = {**os.environ, "LAB_DB_PASSWORD": secrets.token_hex(24), "LC_ALL": "C"}
        pg_bin = os.getenv("LAB_TEST_PG_BIN")
        initdb = str(Path(pg_bin) / "initdb") if pg_bin else shutil.which("initdb")
        pg_ctl = str(Path(pg_bin) / "pg_ctl") if pg_bin else shutil.which("pg_ctl")
        if not initdb or not pg_ctl:
            raise RuntimeError("Set LAB_TEST_PG_BIN to the PostgreSQL 16 bin directory")
        self.port = port()
        data = root / "pg"
        socket_dir = resources.enter_context(tempfile.TemporaryDirectory(prefix="wlpg-", dir="/tmp"))
        password = root / "pg-password"
        with open(password, "x", opener=lambda name, flags: os.open(name, flags, 0o600)) as stream:
            stream.write(self.env["LAB_DB_PASSWORD"] + "\n")
        try:
            command(initdb, "-D", str(data), "-U", self.username, "-E", "UTF8",
                    "--auth=scram-sha-256", "--pwfile", str(password), env=self.env)
        finally:
            password.unlink()
        command(pg_ctl, "-D", str(data), "-o", f"-h 127.0.0.1 -p {self.port} -k {socket_dir}",
                "-l", str(root / "postgres.log"), "-w", "start", env=self.env)
        resources.callback(command, pg_ctl, "-D", str(data), "-m", "fast", "-w", "stop", env=self.env)
        with zipfile.ZipFile(jar) as archive:
            driver = next(name for name in archive.namelist() if name.startswith("BOOT-INF/lib/postgresql-"))
            self.driver = root / Path(driver).name
            self.driver.write_bytes(archive.read(driver))
        self.classes = root / "sql-client"
        command(str(Path(java).with_name("javac")), "-d", str(self.classes), str(LAB / "runtime/LabSql.java"))

    def url(self, database):
        return f"jdbc:postgresql://127.0.0.1:{self.port}/{database}"

    def sql_command(self, database):
        return (self.java, LOOPBACK, "-cp", os.pathsep.join(map(str, (self.driver, self.classes))),
                "LabSql", self.url(database), self.username)

    def sql(self, database, query):
        return command(*self.sql_command(database), env=self.env, input_text=query)

    def rows(self, database, query):
        return json.loads(self.sql(database, f"SELECT coalesce(json_agg(t), '[]') FROM ({query}) t"))


class Api:
    def __init__(self, address):
        self.address = address
        self.token = None
        self.opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def request(self, method, path, body=None, key=None):
        headers = {"Content-Type": "application/json"}
        if self.token:
            headers["Authorization"] = "Bearer " + self.token
        if key:
            headers["Idempotency-Key"] = key
        request = urllib.request.Request(self.address + path, method=method, headers=headers,
                                         data=None if body is None else json.dumps(body).encode())
        try:
            response = self.opener.open(request, timeout=25)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            payload = response.read()
            try:
                return response.status, json.loads(payload) if payload else None
            except json.JSONDecodeError:
                return response.status, payload

    def call(self, method, path, body=None, key=None, expected=200):
        status, response = self.request(method, path, body, key)
        if status != expected:
            detail = "" if path == "/api/auth/login" else response
            raise AssertionError(f"{method} {path}: expected HTTP {expected}, got {status}: {detail}")
        return response.get("data", response) if isinstance(response, dict) else response

    def post(self, path, body, expected=200, key=None):
        return self.call("POST", path, body, key or str(uuid.uuid4()), expected)

    def get(self, path):
        return self.call("GET", path)

    def login(self):
        self.token = self.post("/api/auth/login", {"username": "admin", "password": "admin"})["token"]


def prepare_repositories(root):
    root.mkdir()
    fixtures = []
    env = {**os.environ, "GIT_AUTHOR_NAME": "Worker Lab", "GIT_AUTHOR_EMAIL": "worker-lab@example.invalid",
           "GIT_COMMITTER_NAME": "Worker Lab", "GIT_COMMITTER_EMAIL": "worker-lab@example.invalid",
           "GIT_AUTHOR_DATE": "2000-01-01T00:00:00Z", "GIT_COMMITTER_DATE": "2000-01-01T00:00:00Z"}
    for alias in ("app", "lib"):
        seed, origin = root / alias, root / (alias + ".git")
        command("git", "init", "--bare", "-b", "main", str(origin), env=env)
        command("git", "init", "-b", "main", str(seed), env=env)
        (seed / "README.md").write_text(f"Base fixture for {alias}\n", encoding="utf-8")
        command("git", "-C", str(seed), "add", "README.md", env=env)
        command("git", "-C", str(seed), "-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false",
                "commit", "-m", "Base " + alias, env=env)
        command("git", "-C", str(seed), "-c", "core.hooksPath=/dev/null", "push", str(origin),
                "HEAD:refs/heads/main", env=env)
        fixtures.append({"alias": alias, "repo_url": origin.as_uri().replace("file://", "file://127.0.0.1", 1),
                         "default_branch": "main"})
    return fixtures


def fixture_project(api, repositories):
    options = api.get("/api/settings/runtime")["scm_providers"]
    scm = next(option for option in options if option["default_provider"])
    name = "worker-lab-local-git"
    providers = api.get("/api/settings/scm-providers")
    provider = next((provider for provider in providers if provider["name"] == name), None)
    if provider is None:
        provider = api.post("/api/settings/scm-providers", {
            "name": name, "scm_provider": scm["value"], "api_base_url": "http://127.0.0.1:9/api",
        }, expected=201)
    return api.post("/api/projects", {"name": "Worker Lab " + uuid.uuid4().hex[:8],
                                     "scm_provider_id": provider["id"], "repositories": repositories})["id"]


def stop_process(process):
    if process.poll() is None:
        process.terminate()
        try:
            process.wait(timeout=20)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait(timeout=5)


def launch(resources, root, db, database, jar, acp_command):
    address = port()
    workspace = root / "workspace"
    workspace.mkdir(parents=True)
    log = root / "backend.log"
    env = {**db.env, "DB_URL": db.url(database), "DB_USERNAME": db.username,
           "DB_PASSWORD": db.env["LAB_DB_PASSWORD"], "LAB_AGENT_HISTORY": str(root / "agent-history"),
           "HGSDLC_SECRET_STORE_ENCRYPTION_KEY": base64.b64encode(secrets.token_bytes(32)).decode(),
           "GIT_CONFIG_NOSYSTEM": "1", "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_ALLOW_PROTOCOL": "file"}
    with log.open("w", encoding="utf-8") as output:
        process = subprocess.Popen([db.java, LOOPBACK, "-Xmx512m", "-XX:ActiveProcessorCount=2", "-jar", str(jar),
                                    "--spring.profiles.active=local", "--server.address=127.0.0.1",
                                    f"--server.port={address}", "--catalog.seed.repo-url=",
                                    "--spring.h2.console.enabled=false", "--logging.file.name=" + str(root / "app.log")],
                                   cwd=root, env=env, stdout=output, stderr=subprocess.STDOUT)
    resources.callback(stop_process, process)
    api = Api(f"http://127.0.0.1:{address}")

    def ready():
        if process.poll() is not None:
            raise RuntimeError(f"{database} JVM exited. Log at {log}")
        try:
            api.login()
            return True
        except (AssertionError, ConnectionError, urllib.error.URLError):
            return False

    until(ready)
    api.call("PUT", "/api/settings/runtime", {"workspace_root": str(workspace), "coding_agent": "qwen",
                                              "ai_timeout_seconds": 180, "disk_min_free_gb": 0,
                                              "agent_settings_json_enabled": False,
                                              "agent_login_shell_enabled": False,
                                              "agent_launch_command": acp_command})
    return api, workspace


def import_flow(api, yaml):
    flow_id = next(line.split(": ", 1)[1] for line in yaml.splitlines() if line.startswith("id: "))
    status, current = api.request("GET", "/api/flows/" + flow_id)
    version = current.get("data", current)["resource_version"] if status == 200 else 0
    saved = api.post(f"/api/flows/{flow_id}/save", {
        "flow_id": flow_id, "flow_yaml": yaml, "coding_agent": "qwen", "scope": "team",
        "platform_code": "BACK", "lifecycle_status": "active", "publish": False, "release": False,
        "resource_version": version,
    })
    return saved["canonical_name"]


def wait_run(api, run_id, status, gate_kind=None, except_gate=None, seconds=100):
    def lookup():
        row = api.get(f"/api/runs/{run_id}")
        if row["status"] in {"failed", "publish_failed", "cancelled"} and row["status"] != status:
            raise AssertionError(f"{run_id} reached {row['status']}: {row.get('error_code')} {row.get('error_message')}")
        gate = row.get("current_gate") or {}
        if row["status"] == status and (gate_kind is None or
                (gate.get("gate_kind") == gate_kind and gate.get("gate_id") != except_gate)):
            return row
        return None

    return until(lookup, seconds)


def snapshot(db, database, run_id, workspace):
    assert str(uuid.UUID(run_id)) == run_id
    condition = f"run_id = '{run_id}'"
    queries = {
        "run": f"SELECT status, current_node_id, publish_status, flow_snapshot_json FROM runs WHERE id = '{run_id}'",
        "attempts": f"""SELECT node_id, node_kind, attempt_no, status, agent_session_id IS NOT NULL AS session,
                                resource_version FROM node_executions WHERE {condition} ORDER BY started_at, attempt_no""",
        "gates": f"""SELECT gate_kind, node_id, status, resource_version FROM gate_instances
                     WHERE {condition} ORDER BY opened_at""",
        "artifacts": f"""SELECT node_id, artifact_key, scope, kind, path, checksum, size_bytes, version_no
                         FROM artifact_versions WHERE {condition} ORDER BY created_at, version_no""",
        "repositories": f"SELECT alias, target_branch, base_head_sha FROM run_repositories WHERE {condition} ORDER BY alias",
        "audit": f"""SELECT a.event_type, n.node_id, g.gate_kind,
                            CASE WHEN a.event_type='transition_applied' THEN a.payload_json::jsonb->>'transition' END AS transition,
                            CASE WHEN a.event_type='transition_applied' THEN a.payload_json::jsonb->>'target_node_id' END AS target
                     FROM audit_events a
                     LEFT JOIN node_executions n ON a.node_execution_id=n.id
                     LEFT JOIN gate_instances g ON a.gate_id=g.id WHERE a.{condition} ORDER BY a.sequence_no""",
    }
    result = {key: db.rows(database, query) for key, query in queries.items()}
    result["run"][0]["flow_snapshot_json"] = json.loads(result["run"][0]["flow_snapshot_json"])
    for artifact in result["artifacts"]:
        path = Path(artifact["path"])
        if path.is_absolute():
            artifact["path"] = str(path.relative_to(workspace.resolve()))
    return result


def execute_flow(api, db, database, workspace, project, yaml=FLOW, command_name="a", publish_mode="local"):
    flow = import_flow(api, yaml)
    started = api.post(f"/api/projects/{project}/runs", {
        "flow_canonical_name": flow, "feature_request": "Run Worker Lab parity",
        "publish_mode": publish_mode, "debug_mode": True,
        "repository_aliases": ["app", "lib"], "flow_repository_alias": "app",
        "ai_session_mode": "isolated_attempt_sessions",
    }, expected=201)
    run_id = started["run_id"]
    run_dir = workspace / run_id
    checkpoints = [[started["status"], "ai1"]]

    def gate(kind, exclude=None):
        row = wait_run(api, run_id, "waiting_gate", kind, exclude, seconds=210)
        checkpoints.append([row["status"], row["current_node_id"]])
        return row["current_gate"]

    def decide(current, action, fields):
        payload = api.post(f"/api/gates/{current['gate_id']}/{action}", {
            "expected_gate_version": current["resource_version"], **fields,
        })
        assert payload["gate_id"] == current["gate_id"]
        return {key: payload[key] for key in ("status", "next_run_status", "transition", "resource_version")}

    decisions = [decide(gate("human_input"), "submit-input", {"artifacts": [{
        "artifact_key": "requirements", "path": "requirements.md", "scope": "run",
        "content_base64": base64.b64encode(REQUIREMENTS).decode(),
    }]})]
    approval = gate("human_approval")
    requirements = run_dir / ".hgsdlc/nodes/requirements/attempt-1/requirements.md"
    assert requirements.read_bytes() == REQUIREMENTS
    result = run_dir / "app/src/result.txt"
    assert result.read_text() == f"requirements-sha256={DIGEST}\nrevision=1\n"
    decisions.append(decide(approval, "request-rework", {
        "instruction": "Set the second line to revision=2.", "keep_changes": True,
        "session_policy": "new_session", "reviewed_artifact_version_ids": [],
    }))
    second_approval = gate("human_approval", approval["gate_id"])
    assert result.read_text() == f"requirements-sha256={DIGEST}\nrevision=2\n"
    decisions.append(decide(second_approval, "approve", {"comment": "The digest matches"}))
    end = wait_run(api, run_id, "completed")
    checkpoints.append([end["status"], end["current_node_id"]])
    result = snapshot(db, database, run_id, run_dir)
    command_path = run_dir / f"app/src/command-{command_name}.txt"
    command_bytes = command_path.read_bytes()
    assert command_bytes == f"verified-{command_name} {DIGEST}\n".encode()
    assert sorted(run_dir.glob("app/src/command-*.txt")) == [command_path]
    expected_order = ["ai1", "requirements", "ai2", "approval", "ai2", "approval", f"verify-{command_name}", "terminal"]
    assert [row["node_id"] for row in result["attempts"]] == expected_order, result["attempts"]
    assert [row["attempt_no"] for row in result["attempts"] if row["node_id"] == "ai2"] == [1, 2]
    assert [row["status"] for row in result["gates"]] == ["SUBMITTED", "REWORK_REQUESTED", "APPROVED"]
    approval_snapshot = next(node for node in result["run"][0]["flow_snapshot_json"]["nodes"] if node["id"] == "approval")
    assert approval_snapshot["on_approve"]["transition"] == f"verify-{command_name}"
    assert [(row["transition"], row["target"]) for row in result["audit"] if row["transition"]] == [
        ("on_success", "requirements"), ("on_submit", "ai2"), ("on_success", "approval"),
        ("on_rework", "ai2"), ("on_success", "approval"), ("on_approve", f"verify-{command_name}"),
        ("on_success", "terminal"),
    ]
    assert any(row["checksum"] == DIGEST and row["artifact_key"] == "requirements"
               and row["node_id"] == "requirements" for row in result["artifacts"]), result["artifacts"]
    assert [row["alias"] for row in result["repositories"]] == ["app", "lib"]
    result.update(checkpoints=checkpoints, decisions=decisions, input_sha256=DIGEST,
                  command_output=command_bytes.decode().strip())
    return result


def verify_source():
    revision = (LAB / "runtime/backend-revision").read_text().strip()
    prefix = "backend/src/main/"
    archive = command("git", "-C", str(REPO), "archive", revision, "backend/src/main", raw=True)
    staged = LAB / "build/runtime/baseline/src/main"
    with tarfile.open(fileobj=io.BytesIO(archive)) as source:
        expected_paths = {member.name.removeprefix(prefix) for member in source if member.isfile()}
        staged_paths = {str(path.relative_to(staged)) for path in staged.rglob("*") if path.is_file()}
        assert expected_paths == staged_paths, (expected_paths - staged_paths, staged_paths - expected_paths)
        for path in sorted(expected_paths):
            expected = source.extractfile(prefix + path).read()
            assert (staged / path).read_bytes() == expected, path
            assert (REPO / prefix / path).read_bytes() == expected, f"Current backend differs at {path}"
    return {"backend_sha": revision, "verified_main_files": len(expected_paths), "backend_main_tree":
            command("git", "-C", str(REPO), "rev-parse", revision + ":backend/src/main")}


def alternative(yaml):
    return (yaml.replace('version: "1.0"', 'version: "1.1"').replace("@1.0", "@1.1")
            .replace("verify-a", "verify-b").replace("командой A", "командой B")
            .replace("verified-a", "verified-b").replace("command-a.txt", "command-b.txt"))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--qwen", action="store_true", help="Use local Qwen Code for one lab run")
    parser.add_argument("--out", type=Path, help="Write the normalized results as JSON")
    options = parser.parse_args()
    java = os.getenv("LAB_TEST_JAVA") or str(Path(os.environ["JAVA_HOME"]) / "bin/java")
    reference = REPO / "backend/build/libs" / JAR
    copied = LAB / "build/runtime/baseline/build/libs" / JAR
    evidence = verify_source()
    fixture = shlex.join([sys.executable, str(LAB / "runtime/acp_fixture.py")])
    qwen = os.getenv("LAB_QWEN_COMMAND", "qwen --acp --yolo")
    with tempfile.TemporaryDirectory(prefix="runtime-lab-", dir="/tmp") as directory:
        root = Path(directory).resolve()
        try:
            with contextlib.ExitStack() as resources:
                database = Postgres(resources, root, java, copied)
                variants = [("manual", copied, qwen)] if options.qwen else [
                    ("reference", reference, fixture), ("baseline", copied, fixture),
                ]
                for name, jar, agent in variants:
                    database.sql("postgres", f"CREATE DATABASE {name}")
                    with contextlib.ExitStack() as runtime:
                        api, workspace = launch(runtime, root / name, database, name, jar, agent)
                        repositories = prepare_repositories(root / name / "origins")
                        project = fixture_project(api, repositories)
                        evidence[name] = execute_flow(api, database, name, workspace, project)
                        if name == "baseline":
                            evidence["alternative"] = execute_flow(api, database, name, workspace, project,
                                                                   alternative(FLOW), "b")
                    print(f"{name}: completed the YAML, rework and command", flush=True)
                if not options.qwen:
                    assert evidence["reference"] == evidence["baseline"], "Runtime observations differ"
        except (AssertionError, RuntimeError):
            for name in ("reference", "baseline", "manual"):
                log = root / name / "backend.log"
                if log.exists():
                    lines = log.read_text(encoding="utf-8", errors="replace").splitlines()
                    print(f"{name} backend log (tail):\n" + "\n".join(lines[-15:]), file=sys.stderr)
            raise
    if options.out:
        options.out.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"Input SHA-256 {DIGEST}", flush=True)


if __name__ == "__main__":
    main()
