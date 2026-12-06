"""Exercise the panel, two copied HGSDLC JVMs, real files/Git, and an independent PostgreSQL observer."""

import base64
import concurrent.futures
import contextlib
import hashlib
import json
import os
import secrets
import shlex
import subprocess
import sys
import tempfile
import time
import unittest
import uuid
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "runtime"))
from verify import Api, JAR, LAB, LOOPBACK, Postgres, REQUIREMENTS, command, port, stop_process, until

FIRST = "dc1/run-0"
SECOND = "dc1/run-1"
CLUSTER_JAR = Path(os.getenv("LAB_CLUSTER_TEST_JAR", str(LAB / "build/runtime/cluster/build/libs" / JAR)))
PANEL_JAR = Path(os.getenv("LAB_PANEL_TEST_JAR", str(LAB / "lab-control/build/libs/lab-control.jar")))


class Panel:
    def __init__(self, resources, root, qwen=False, load_flow=True, acp_command=None):
        self.root = root
        self.java = os.getenv("LAB_TEST_JAVA") or str(Path(os.environ["JAVA_HOME"]) / "bin/java")
        self.db = Postgres(resources, root, self.java, CLUSTER_JAR)
        self.db.sql("postgres", "CREATE DATABASE worker_cluster")
        observer_password = secrets.token_hex(24)
        self.db.sql("worker_cluster", f"""
            CREATE ROLE lab_observer LOGIN PASSWORD '{observer_password}';
            ALTER DEFAULT PRIVILEGES GRANT SELECT ON TABLES TO lab_observer
        """)
        test_worker_env = {
            "LAB_WORKER_TEST_CONTROLS": "true", "RUNTIME_WORKER_HEARTBEAT_INTERVAL": "250ms",
            "RUNTIME_WORKER_QUEUE_POLL_INTERVAL": "350ms", "RUNTIME_WORKER_HEARTBEAT_STALE_AFTER": "2500ms",
            "LAB_OBSERVER_USER": "lab_observer",
            "LAB_OBSERVER_PASSWORD": observer_password, "LAB_DB_USER": "worker_lab",
            "LAB_JDBC_URL": self.db.url("worker_cluster"), "LAB_ROOT": str(root / "panel"),
            "LAB_WORKER_JAR": str(CLUSTER_JAR), "LAB_WORKERS": "2",
            "LAB_ACP_COMMAND": acp_command or (os.getenv("LAB_QWEN_COMMAND", "qwen --acp --yolo") if qwen
                else shlex.join([sys.executable, str(LAB / "runtime/acp_fixture.py")])),
        }
        address = port()
        with (root / "panel.log").open("w") as log:
            self.process = subprocess.Popen([self.java, LOOPBACK, "-Xmx384m", "-XX:ActiveProcessorCount=2",
                                             "-jar", str(PANEL_JAR), f"--server.port={address}"],
                                            cwd=LAB, env={**self.db.env, **test_worker_env},
                                            stdout=log, stderr=subprocess.STDOUT)
        resources.callback(stop_process, self.process)
        self.api = Api(f"http://127.0.0.1:{address}")
        try:
            for worker in (FIRST, SECOND):
                self.wait_worker(worker)
        except (RuntimeError, AssertionError):
            self.log_tail()
            raise
        self.project = self.api.get("/lab/projects")[0]["id"]
        if not load_flow:
            return
        _, content = self.api.request("GET", "/fixture-flow.yaml")
        self.yaml = content.decode()
        self.flow = self.import_flow("run-worker-lab-runtime", self.yaml)

    def import_flow(self, flow_id, yaml):
        return self.expect(self.ingress("POST", f"/api/flows/{flow_id}/save", {
            "flow_id": flow_id, "flow_yaml": yaml, "scope": "team", "coding_agent": "qwen",
            "platform_code": "BACK", "lifecycle_status": "active", "publish": True, "release": False,
            "resource_version": 0,
        }, key=str(uuid.uuid4())), 200)["canonical_name"]

    @staticmethod
    def expect(reply, code):
        status, body = reply
        assert status == code, (status, body)
        return body.get("data", body) if isinstance(body, dict) else body

    def ingress(self, method, path, body=None, *, worker=SECOND, key=None, file=None):
        return self.api.request("POST", "/lab/request", {"worker": worker, "method": method,
                                                       "path": path, "body": body, "key": key, "file": file})

    def wait_worker(self, worker, previous=None):
        def ready():
            if self.process.poll() is not None:
                raise RuntimeError("Panel JVM stopped during startup")
            try:
                status, body = self.ingress("GET", "/api/worker", worker=worker)
                if status != 200:
                    return None
                data = self.expect((status, body), 200)
                return data if data.get("ready") and data.get("incarnation") != previous else None
            except (OSError, ValueError):
                return None
        return until(ready, 65)

    def restart(self, worker=FIRST):
        incarnation = self.wait_worker(worker)["incarnation"]
        self.api.post("/lab/nodes/restart", {"worker": worker, "crash": True})
        return self.wait_worker(worker, incarnation)

    def arm(self, point, worker=FIRST):
        return self.barrier(point, "POST", worker)

    def release(self, point, worker=FIRST):
        return self.barrier(point, "DELETE", worker)

    def barrier(self, point, method="GET", worker=FIRST):
        return self.expect(self.ingress(method, "/api/lab/internal/barriers/" + point, worker=worker), 200)

    def reached(self, point, worker=FIRST):
        def reached():
            data = self.barrier(point, worker=worker)
            return data if data["status"] == "REACHED" else None
        return until(reached, 20)

    def create(self, *, mode="local", key=None, worker=SECOND, feature="Verify the bytes of requirements.md",
               flow=None, external_gate_bindings=None, user_files=None, expected=201):
        body = {
            "flow_canonical_name": flow or self.flow, "feature_request": feature,
            "debug_mode": False, "publish_mode": mode, "repository_aliases": ["app", "lib"],
            "ai_session_mode": "isolated_attempt_sessions",
        }
        if external_gate_bindings is not None:
            body["external_gate_bindings"] = external_gate_bindings
        if user_files is not None:
            body["user_files"] = user_files
        return self.expect(self.ingress("POST", f"/api/projects/{self.project}/runs", body,
                                        key=key or str(uuid.uuid4()), worker=worker), expected)

    def observe(self, run_id):
        return self.api.get(f"/lab/runs/{run_id}/observations")

    def state(self, run_id, status, seconds=100, *, worker=SECOND):
        def lookup():
            view = self.expect(self.ingress("GET", f"/api/runs/{run_id}", worker=worker), 200)
            if view["status"] == status:
                return view
            if view["status"] in {"failed", "publish_failed", "cancelled", "crashed"}:
                raise AssertionError(f"Run reached {view['status']}: {view.get('error_code')} {view.get('error_message')}")
            return None
        return until(lookup, seconds)

    def gate(self, run_id, kind, previous=None):
        def read():
            state = self.state(run_id, "waiting_gate", 220)
            gate = state["current_gate"]
            return gate if gate["gate_kind"] == kind and gate["gate_id"] != previous else None
        return until(read, 220)

    def act(self, gate, action, fields, *, key=None, worker=SECOND):
        return self.ingress("POST", f"/api/gates/{gate['gate_id']}/{action}",
                            {"expected_gate_version": gate["resource_version"], **fields},
                            key=key or str(uuid.uuid4()), worker=worker)

    def answer(self, gate):
        return self.expect(self.act(gate, "answer", {"text": "Test an empty line and UTF-8 bytes."}), 202)

    def upload(self, gate, content=REQUIREMENTS, *, worker=SECOND):
        return self.act(gate, "submit-input", {"artifacts": [{
            "artifact_key": "requirements", "path": "requirements.md", "scope": "run",
            "content_base64": base64.b64encode(content).decode(),
        }]}, worker=worker)

    def origin(self, alias="app"):
        return self.root / "panel/fixtures" / (alias + ".git")

    def log_tail(self):
        for log in [self.root / "panel.log", *self.root.glob("panel/workers/*/*/worker.log")]:
            if log.exists():
                lines = [line for line in log.read_text(errors="replace").splitlines()
                         if "rendered_prompt" not in line and "password=" not in line]
                diagnostics = [line for line in lines if "Caused by:" in line or "APPLICATION FAILED" in line]
                print(f"{log}\n" + "\n".join(diagnostics[-8:] + lines[-15:]), file=sys.stderr)


class PanelTestCase(unittest.TestCase):
    def tearDown(self):
        outcome = self._outcome.result
        failures = outcome.failures + outcome.errors
        failures.extend(getattr(self._outcome, "errors", ()))
        if any(test is self and failure for test, failure in failures):
            self.panel.log_tail()


class ClusterRuntimeTest(PanelTestCase):
    @classmethod
    def setUpClass(cls):
        cls.resources = contextlib.ExitStack()
        cls.addClassCleanup(cls.resources.close)
        directory = cls.resources.enter_context(tempfile.TemporaryDirectory(prefix="worker-cluster-", dir="/tmp"))
        cls.root = Path(directory).resolve()
        cls.panel = Panel(cls.resources, cls.root, qwen=os.getenv("LAB_TEST_REAL_QWEN") == "1")

    def setUp(self):
        def healthy():
            rows = self.panel.api.get("/lab/nodes")["registry"]
            return len(rows) == 2 and all(row["ready"] and row["heartbeat_age"] < 0.9 for row in rows)
        until(healthy, 10)

    def test_01_flow_sessions_versions_and_git(self):
        panel = self.panel
        key = str(uuid.uuid4())
        created = panel.create(mode="branch", key=key)
        run_id = created["run_id"]
        self.assertEqual(created, panel.create(mode="branch", key=key, worker=FIRST))
        question = panel.gate(run_id, "ai_clarification")
        changes = panel.api.get(f"/lab/db/activity?run={run_id}")
        created_row, = [row for row in changes if row["event"] == "runs.insert"]
        create_tx = [row for row in changes if row["transaction_id"] == created_row["transaction_id"]]
        self.assertIn("run_repositories.insert", {row["event"] for row in create_tx})
        self.assertIn(f"projects [{panel.project}]", {lock["target"] for lock in created_row["locks"]})
        self.assertIn(f"run_workers [{FIRST}, {SECOND}]", {lock["target"] for lock in created_row["locks"]})
        initial = panel.observe(run_id)
        self.assertEqual(FIRST, initial["runs"][0]["worker_id"])
        self.assertEqual(1, initial["runs"][0]["assignment_version"])
        expected_heads = {
            alias: command("git", "--git-dir", str(panel.origin(alias)), "rev-parse", "refs/heads/main")
            for alias in ("app", "lib")
        }
        self.assertEqual(expected_heads, {repo["alias"]: repo["base_head_sha"] for repo in initial["run_repositories"]})
        self.assertEqual([{"present": False}],
                         panel.db.rows("worker_cluster", "SELECT to_regclass('run_repository_source') IS NOT NULL AS present"))
        attempt = initial["node_executions"][0]
        self.assertEqual("WAITING_GATE", attempt["status"])
        self.assertTrue(attempt["agent_session_id"])
        self.assertEqual(attempt["id"], question["node_execution_id"])

        key = str(uuid.uuid4())
        answer = {"text": "Проверить пустую строку."}
        accepted = panel.expect(panel.act(question, "answer", answer, key=key), 202)
        self.assertEqual(accepted, panel.expect(panel.act(question, "answer", answer, key=key, worker=FIRST), 202))
        self.assertEqual(409, panel.act(question, "answer", {"text": "Другое"}, key=key, worker=FIRST)[0])
        input_gate = panel.gate(run_id, "human_input")
        self.assertNotEqual(attempt["id"], input_gate["node_execution_id"])
        with concurrent.futures.ThreadPoolExecutor() as threads:
            candidates = [(SECOND, REQUIREMENTS), (FIRST, REQUIREMENTS + b"\n")]
            submitted = list(threads.map(lambda pair: panel.upload(input_gate, pair[1], worker=pair[0]), candidates))
        self.assertEqual([202, 409], sorted(status for status, _ in submitted))
        content = candidates[0 if submitted[0][0] == 202 else 1][1]
        digest = hashlib.sha256(content).hexdigest()

        changes = panel.api.get(f"/lab/db/activity?run={run_id}")
        blob, = [row for row in changes if row["event"] == "run_input_blob.insert"]
        self.assertTrue(blob["transaction_id"])
        self.assertEqual({"run_input_blob.insert", "run_gate_request.insert", "runs.update"},
                         {row["event"] for row in changes if row["transaction_id"] == blob["transaction_id"]})
        self.assertEqual({f"runs [{run_id}]", f"gate_instances [{input_gate['gate_id']}]"},
                         {lock["target"] for lock in blob["locks"]})
        self.assertTrue(all(lock["mode"] == "PESSIMISTIC_WRITE" and lock["held_ms"] >= 0 for lock in blob["locks"]))
        snapshot = panel.api.get(f"/lab/runs/{run_id}/trace/{blob['seq']}")
        self.assertEqual((blob["transaction_id"], blob["locks"]), (snapshot["transaction_id"], snapshot["locks"]))

        gate = panel.gate(run_id, "human_approval")
        workspace = Path(panel.observe(run_id)["runs"][0]["workspace_root"])
        self.assertEqual(content, (workspace / ".hgsdlc/nodes/requirements/attempt-1/requirements.md").read_bytes())
        self.assertEqual(f"requirements-sha256={digest}\nrevision=1\n", (workspace / "app/src/result.txt").read_text())
        file_route = f"/api/runs/{run_id}/file"
        file_path = "app/README.md"
        old_file = panel.expect(panel.ingress("GET", file_route, file=file_path), 200)
        edit = {"content": old_file["content"] + "Edited by the operator.\n", "base_hash": old_file["hash"]}
        saved = panel.expect(panel.ingress("PUT", file_route, edit, file=file_path), 200)
        self.assertEqual(hashlib.sha256(edit["content"].encode()).hexdigest(), saved["hash"])
        panel.expect(panel.ingress("PUT", file_route, edit, file=file_path), 409)
        fresh = panel.expect(panel.ingress("GET", file_route, file=file_path, worker=FIRST), 200)
        self.assertEqual(edit["content"], fresh["content"])
        panel.restart()
        resumed_gate = panel.gate(run_id, "human_approval")
        self.assertEqual((gate["gate_id"], gate["resource_version"]),
                         (resumed_gate["gate_id"], resumed_gate["resource_version"]))
        self.assertEqual(edit["content"], (workspace / "app/README.md").read_text())
        comment_key = str(uuid.uuid4())
        discussion = f"/api/runtime/gates/{gate['gate_id']}/review-comments"
        comment = {"body": "Review the format of the second line", "client_request_id": comment_key}
        original = panel.expect(panel.ingress("POST", discussion, comment, key=comment_key), 200)
        self.assertEqual(original, panel.expect(panel.ingress("POST", discussion, comment, key=comment_key, worker=FIRST), 200))
        rework = {"instruction": "Set the second line to revision=2.", "keep_changes": True, "session_policy": "new_session"}
        panel.expect(panel.act(gate, "request-rework", {**rework, "expected_discussion_version": gate["discussion_version"]}), 409)
        refreshed = panel.gate(run_id, "human_approval")
        self.assertEqual(gate["discussion_version"] + 1, refreshed["discussion_version"])
        candidates = [(SECOND, "Review A"), (FIRST, "Review B")]

        def rework_from(candidate):
            worker, comment = candidate
            return panel.act(refreshed, "request-rework", {
                **rework, "comment": comment, "expected_discussion_version": refreshed["discussion_version"],
            }, worker=worker)
        with concurrent.futures.ThreadPoolExecutor() as threads:
            decisions = list(threads.map(rework_from, candidates))
        self.assertEqual([202, 409], sorted(status for status, _ in decisions))
        winner, winning_comment = candidates[0 if decisions[0][0] == 202 else 1]
        self.assertEqual(409, panel.act(gate, "approve", {"comment": "Old gate"}, worker=FIRST)[0])
        new_gate = panel.gate(run_id, "human_approval", gate["gate_id"])

        origin = str(panel.origin())
        ref = f"refs/heads/run/{run_id}"
        original_sha = command("git", "--git-dir", origin, "rev-parse", "refs/heads/main")
        command("git", "--git-dir", origin, "update-ref", ref, original_sha)
        panel.arm("AFTER_PUSH")
        panel.expect(panel.act(new_gate, "approve", {"comment": "Digest confirmed"}), 202)
        panel.reached("AFTER_PUSH")
        pending = panel.observe(run_id)
        effect = next(item for item in pending["run_effect"] if item["effect_kind"] == "GIT_PUSH" and item["effect_key"] == "app")
        self.assertEqual("PERMITTED", effect["state"])
        published_sha = command("git", "--git-dir", origin, "rev-parse", ref)
        self.assertEqual((ref, original_sha, published_sha),
                         tuple(effect["evidence"][key] for key in ("ref", "remote_before", "wanted_sha")))
        command("git", "--git-dir", origin, "update-ref", ref, original_sha, published_sha)

        panel.restart()
        run_path = f"/api/runs/{run_id}"
        interrupted = panel.expect(panel.ingress("GET", run_path), 200)
        self.assertEqual(("publish_failed", "PUBLISH_INTERRUPTED"), (interrupted["status"], interrupted.get("error_code")))
        self.assertEqual(original_sha, command("git", "--git-dir", origin, "rev-parse", ref))
        receive_log = panel.origin() / "lab-receive.log"
        delivery = f"{original_sha} {published_sha} {ref}"
        self.assertEqual(1, receive_log.read_text().splitlines().count(delivery))

        panel.expect(panel.ingress("POST", run_path + "/publish/retry"), 200)
        panel.state(run_id, "completed")

        result = panel.observe(run_id)
        expected = ["ai1", "requirements", "ai2", "approval", "ai2", "approval", "verify-a", "terminal"]
        self.assertEqual(expected, [node["node_id"] for node in result["node_executions"]])
        self.assertEqual([1, 2], [node["attempt_no"] for node in result["node_executions"] if node["node_id"] == "ai2"])
        self.assertEqual(["SUBMITTED", "SUBMITTED", "REWORK_REQUESTED", "APPROVED"], [item["status"] for item in result["gate_instances"]])
        review_request, = [item for item in result["run_gate_request"] if item["action"] == "REWORK"]
        self.assertEqual((winner, "APPLIED"), (review_request["ingress_worker"], review_request["state"]))
        self.assertEqual(winning_comment, json.loads(result["gate_instances"][2]["payload_json"])["comment"])
        self.assertEqual(digest, result["run_input_blob"][0]["sha256"])
        turns = [json.loads(event["payload_json"]) for event in result["audit_events"]
                 if event["event_type"] == "agent_invocation_started" and event["node_execution_id"] == attempt["id"]]
        self.assertEqual(2, len(turns))
        self.assertEqual(attempt["agent_session_id"], turns[1]["session_id"])
        self.assertEqual("clarification", turns[1]["resume_strategy"])
        self.assertEqual({"GIT_PUSH"}, {effect["effect_kind"] for effect in result["run_effect"]})
        self.assertTrue(all(effect["state"] == "CONFIRMED" for effect in result["run_effect"]))
        self.assertEqual("terminal", result["runs"][0]["current_node_id"])
        self.assertEqual(2, receive_log.read_text().splitlines().count(delivery))
        self.assertEqual(f"verified-a {digest}", command("git", "--git-dir", origin, "show", ref + ":src/command-a.txt"))
        self.assertEqual(f"requirements-sha256={digest}\nrevision=2",
                         command("git", "--git-dir", origin, "show", ref + ":src/result.txt"))
        traced = panel.api.get("/lab/requests")
        input_traces = [item for item in traced if item["gateId"] == input_gate["gate_id"]
                        and item["path"].endswith("/submit-input")]
        self.assertEqual([202, 409], sorted(item["result"]["status"] for item in input_traces))
        accepted_trace = next(item for item in input_traces if item["result"]["status"] == 202)
        details = panel.api.get(f"/lab/requests/{accepted_trace['id']}")
        self.assertEqual(FIRST, details["run"]["worker_id"])
        self.assertEqual(("APPLIED", FIRST), (details["receipt"]["state"], details["receipt"]["applied_by"]))
        changes = panel.api.get(f"/lab/db/activity?run={run_id}")
        self.assertTrue(any(row["event"] == "run_effect.update" and row["value"] == "CONFIRMED" for row in changes))
        print(f"YAML run {run_id} finished as COMPLETED, requirements {digest}, Git {ref} {published_sha}", flush=True)

    def test_02_timer_picks_up_lost_wake(self):
        panel = self.panel
        panel.arm("WAKE", SECOND)
        try:
            run_id = panel.create()["run_id"]
            panel.reached("WAKE", SECOND)
            panel.gate(run_id, "ai_clarification")
            trace = panel.api.get(f"/lab/runs/{run_id}/trace")
            self.assertTrue(any(event["event"] == "wake_dropped" for event in trace))
            self.assertTrue(any(event["event"] == "workspace_ready" and event["worker_id"] == FIRST for event in trace))
            panel.expect(panel.ingress("POST", f"/api/runs/{run_id}/cancel"), 202)
            panel.state(run_id, "cancelled")
        finally:
            panel.release("WAKE", SECOND)

    def test_03_created_waits_for_original_owner(self):
        panel = self.panel
        incarnation = panel.wait_worker(FIRST)["incarnation"]
        panel.arm("BEFORE_READY")
        try:
            run_id = panel.create()["run_id"]
            self.assertEqual(run_id, panel.reached("BEFORE_READY")["run_id"])
            before = panel.observe(run_id)
            previous = before["runs"][0]
            self.assertEqual(("CREATED", FIRST, 1), (previous["status"], previous["worker_id"], previous["assignment_version"]))
            self.assertTrue(all(repo["base_head_sha"] is None for repo in before["run_repositories"]))
            panel.arm("HEARTBEAT")
            until(lambda: next(row for row in panel.api.get("/lab/nodes")["registry"]
                               if row["worker_id"] == FIRST)["heartbeat_age"] > 3.5, 10)
            # Keep the owner paused for several queue scans after its heartbeat expires.
            time.sleep(1.1)
            waiting = panel.observe(run_id)
            self.assertEqual(("CREATED", FIRST, 1, previous["workspace_root"]),
                             tuple(waiting["runs"][0][key] for key in
                                   ("status", "worker_id", "assignment_version", "workspace_root")))
            self.assertFalse(waiting["node_executions"])

            panel.api.post("/lab/nodes/stop", {"worker": FIRST, "crash": True})
            other_id = panel.create(worker=SECOND)["run_id"]
            panel.gate(other_id, "ai_clarification")
            self.assertEqual(SECOND, panel.observe(other_id)["runs"][0]["worker_id"])
            self.assertEqual(("CREATED", FIRST, 1, previous["workspace_root"]),
                             tuple(panel.observe(run_id)["runs"][0][key] for key in
                                   ("status", "worker_id", "assignment_version", "workspace_root")))
            panel.expect(panel.ingress("POST", f"/api/runs/{other_id}/cancel"), 202)
            panel.state(other_id, "cancelled")

            panel.api.post("/lab/nodes/start", {"worker": FIRST})
            panel.wait_worker(FIRST, incarnation)
            gate = panel.gate(run_id, "ai_clarification")
            current = panel.observe(run_id)["runs"][0]
            self.assertEqual((FIRST, 1, previous["workspace_root"]),
                             (current["worker_id"], current["assignment_version"], current["workspace_root"]))
            workspace = Path(current["workspace_root"])
            self.assertTrue((workspace / ".hgsdlc/ready.json").is_file())
            trace = panel.api.get(f"/lab/runs/{run_id}/trace")
            self.assertFalse(any(entry["event"] == "reassigned" for entry in trace))
            self.assertEqual([FIRST], [entry["worker_id"] for entry in trace if entry["event"] == "workspace_ready"])
            after = panel.observe(run_id)
            self.assertEqual(1, len(after["node_executions"]))
            self.assertEqual(gate["node_execution_id"], after["node_executions"][0]["id"])
            app, = [repo for repo in after["run_repositories"] if repo["alias"] == "app"]
            self.assertEqual(command("git", "-C", str(workspace / "app"), "rev-parse", "HEAD"), app["base_head_sha"])
            panel.expect(panel.ingress("POST", f"/api/runs/{run_id}/cancel"), 202)
            panel.state(run_id, "cancelled")
        finally:
            panel.api.post("/lab/nodes/start", {"worker": FIRST})
            panel.wait_worker(FIRST)
            panel.release("BEFORE_READY")
            panel.release("HEARTBEAT")

    def test_04_stop_during_checkout(self):
        panel = self.panel
        panel.arm("BEFORE_READY")
        run_id = panel.create()["run_id"]
        try:
            self.assertEqual(run_id, panel.reached("BEFORE_READY")["run_id"])
            def busy_worker():
                rows = panel.api.get("/lab/nodes")["registry"]
                return next((row for row in rows if row["worker_id"] == FIRST and row["executor_active"] > 0), None)
            pool = until(busy_worker, 8)
            self.assertLessEqual(pool["executor_active"], pool["executor_threads"])
            self.assertLessEqual(pool["executor_threads"], pool["capacity"])
            reply = panel.expect(panel.ingress("POST", f"/api/runs/{run_id}/cancel"), 202)
            self.assertEqual("stopping", reply["status"])
            panel.state(run_id, "cancelled")
            rows = panel.observe(run_id)
            self.assertFalse(rows["node_executions"])
            self.assertIsNone(rows["runs"][0]["workspace_ready_hash"])
            self.assertEqual("admin", rows["runs"][0]["stop_requested_by"])
        finally:
            panel.release("BEFORE_READY")

    def test_05_recovery_after_sent_prompt(self):
        panel = self.panel
        panel.arm("AFTER_PROMPT")
        run_id = panel.create()["run_id"]
        self.assertEqual(run_id, panel.reached("AFTER_PROMPT")["run_id"])
        before = panel.observe(run_id)
        self.assertTrue(before["node_executions"][0]["agent_session_id"])
        panel.restart()
        panel.state(run_id, "crashed")
        crashed = panel.observe(run_id)
        previous, = crashed["node_executions"]
        self.assertEqual("CRASHED", previous["status"])
        path = f"/api/runs/{run_id}/recover"
        panel.arm("BEFORE_ATTEMPT")
        try:
            receipt = panel.expect(panel.ingress("POST", path, worker=SECOND), 200)
            self.assertEqual("queued", receipt["status"])
            self.assertEqual(run_id, panel.reached("BEFORE_ATTEMPT")["run_id"])
            queued = panel.observe(run_id)
            self.assertEqual("QUEUED", queued["runs"][0]["status"])
            self.assertEqual([previous["id"]], [row["id"] for row in queued["node_executions"]])
            panel.expect(panel.ingress("POST", path, worker=FIRST), 409)
        finally:
            panel.release("BEFORE_ATTEMPT")
        panel.gate(run_id, "ai_clarification")
        after = panel.observe(run_id)
        self.assertEqual(["CRASHED", "WAITING_GATE"], [row["status"] for row in after["node_executions"]])
        self.assertEqual([1, 2], [row["attempt_no"] for row in after["node_executions"]])
        self.assertNotEqual(before["node_executions"][0]["agent_session_id"], after["node_executions"][1]["agent_session_id"])
        self.assertEqual([], after["run_effect"])
        admission, = [event for event in after["audit_events"] if event["event_type"] == "run_crash_recovery_requested"]
        self.assertEqual("admin", admission["actor_id"])
        self.assertEqual("ai1", json.loads(admission["payload_json"])["resumed_node_id"])
        panel.expect(panel.ingress("POST", f"/api/runs/{run_id}/cancel"), 202)
        panel.state(run_id, "cancelled")

    def test_06_input_survives_owner_restart_after_file_write(self):
        panel = self.panel
        run_id = panel.create()["run_id"]
        panel.answer(panel.gate(run_id, "ai_clarification"))
        gate = panel.gate(run_id, "human_input")
        panel.arm("AFTER_INPUT_WRITE")
        panel.expect(panel.upload(gate), 202)
        self.assertEqual(run_id, panel.reached("AFTER_INPUT_WRITE")["run_id"])
        before = panel.observe(run_id)
        self.assertEqual("ACCEPTED", before["run_gate_request"][-1]["state"])
        root = Path(before["runs"][0]["workspace_root"])
        self.assertEqual(REQUIREMENTS, (root / ".hgsdlc/nodes/requirements/attempt-1/requirements.md").read_bytes())
        panel.restart()
        panel.gate(run_id, "human_approval")
        after = panel.observe(run_id)
        self.assertEqual("APPLIED", after["run_gate_request"][-1]["state"])
        self.assertEqual(1, sum(row["kind"] == "HUMAN_INPUT" for row in after["artifact_versions"]))
        panel.expect(panel.ingress("POST", f"/api/runs/{run_id}/cancel"), 202)
        panel.state(run_id, "cancelled")

    def test_07_restart_before_attempt_permission(self):
        panel = self.panel
        panel.arm("BEFORE_ATTEMPT")
        run_id = panel.create()["run_id"]
        self.assertEqual(run_id, panel.reached("BEFORE_ATTEMPT")["run_id"])
        before = panel.observe(run_id)
        self.assertEqual("QUEUED", before["runs"][0]["status"])
        self.assertEqual([], before["node_executions"])
        self.assertEqual([], before["run_effect"])
        panel.restart()
        panel.gate(run_id, "ai_clarification")
        self.assertEqual([1], [row["attempt_no"] for row in panel.observe(run_id)["node_executions"]])
        panel.expect(panel.ingress("POST", f"/api/runs/{run_id}/cancel"), 202)
        panel.state(run_id, "cancelled")

    def test_08_external_dispatch_recovery_belongs_to_owner(self):
        panel = self.panel
        run_id = panel.create()["run_id"]
        panel.gate(run_id, "ai_clarification")
        observed = panel.observe(run_id)
        owner = observed["runs"][0]["worker_id"]
        foreign = SECOND if owner == FIRST else FIRST
        attempt = observed["node_executions"][0]["id"]
        execution, binding = uuid.uuid4(), uuid.uuid4()
        panel.db.sql("worker_cluster", f"""
            UPDATE runs SET status='WAITING_EXTERNAL_GATE' WHERE id='{run_id}';
            INSERT INTO external_adapter_config(id, project_id, provider_type, display_name, active_display_name,
                    config_yaml, config_sha256, secret_ref, status, created_at, updated_at)
                VALUES ('jenkins@dispatch-probe', '{panel.project}', 'jenkins', 'Dispatch probe', 'Dispatch probe',
                    '', repeat('0', 64), 'test-only', 'ACTIVE', now(), now());
            INSERT INTO run_external_gate_binding(id, run_id, node_id, adapter_id, config_yaml,
                    config_sha256, binding_source, bound_at)
                VALUES ('{binding}', '{run_id}', 'external', 'jenkins@dispatch-probe', '', repeat('0', 64), 'AUTO_SINGLE', now());
            INSERT INTO external_gate_execution(id, run_id, node_execution_id, node_id, binding_id, adapter_id,
                    provider_type, completion_mode, status, deadline_at, started_at, updated_at, dispatch_attempts)
                VALUES ('{execution}', '{run_id}', '{attempt}', 'external', '{binding}', 'jenkins@dispatch-probe',
                    'jenkins', 'POLLING', 'DISPATCHING', now() + interval '10 minute', now(), now(), 1);
        """)

        def dispatch():
            return panel.db.rows("worker_cluster", f"""
                SELECT status, resource_version, dispatch_attempts FROM external_gate_execution WHERE id='{execution}'
            """)[0]

        panel.restart(owner)
        until(lambda: dispatch()["status"] == "DELIVERY_UNKNOWN", 20)
        # Model a new in-flight dispatch once the owner's startup scan has finished.
        panel.db.sql("worker_cluster", f"""
            UPDATE external_gate_execution SET status='DISPATCHING', error_code=null, resource_version=resource_version+1
                WHERE id='{execution}'
        """)
        before = dispatch()
        panel.restart(foreign)
        # Allow the foreign JVM's scheduled startup recovery to run.
        time.sleep(6)
        self.assertEqual(before, dispatch())
        panel.restart(owner)
        recovered = until(lambda: (row if (row := dispatch())["status"] == "DELIVERY_UNKNOWN" else None), 20)
        self.assertEqual(1, recovered["dispatch_attempts"])
        self.assertEqual(before["resource_version"] + 1, recovered["resource_version"])
        panel.expect(panel.ingress("POST", f"/api/runs/{run_id}/cancel"), 202)
        panel.state(run_id, "cancelled")

    def test_09_clear_runs_and_requests_preserves_workers(self):
        panel = self.panel
        key = str(uuid.uuid4())
        panel.arm("BEFORE_READY", FIRST)
        try:
            checkout = panel.create(key=key)["run_id"]
            self.assertEqual(checkout, panel.reached("BEFORE_READY", FIRST)["run_id"])
            run = panel.create(worker=FIRST)["run_id"]
            panel.answer(panel.gate(run, "ai_clarification"))
            panel.expect(panel.upload(panel.gate(run, "human_input")), 202)
            panel.gate(run, "human_approval")
            observation = panel.observe(run)
            self.assertEqual(SECOND, observation["runs"][0]["worker_id"])
            self.assertTrue(observation["run_input_blob"])
            self.assertTrue(panel.api.get("/lab/requests"))
            self.assertTrue(panel.api.get("/lab/db/activity"))

            nodes = panel.api.get("/lab/nodes")
            runs_before = int(panel.db.sql("worker_cluster", "SELECT count(*) FROM runs"))
            self.assertEqual({"deleted_runs": runs_before}, panel.api.post("/lab/reset", {}))
            self.assertEqual([], panel.api.get("/lab/requests"))
            self.assertEqual([], panel.api.get("/lab/db/activity"))
            self.assertEqual([], panel.api.get("/lab/trace/runs"))
            tables = ("runs", "node_executions", "gate_instances", "artifact_versions", "audit_events",
                      "run_repositories", "run_gate_request", "run_input_blob",
                      "run_effect", "run_launch_input", "run_worker_trace", "run_worker_trace_lock", "idempotency_keys",
                      "run_workspace_cleanup_log", "run_purge_audit")
            counts = panel.db.rows("worker_cluster", " UNION ALL ".join(
                f"SELECT '{table}' AS name, count(*) AS total FROM {table}" for table in tables))
            self.assertEqual({table: 0 for table in tables}, {row["name"]: row["total"] for row in counts})
            after = panel.api.get("/lab/nodes")
            self.assertEqual(nodes["processes"], after["processes"])
            self.assertEqual([(row["worker_id"], row["incarnation_id"]) for row in nodes["registry"]],
                             [(row["worker_id"], row["incarnation_id"]) for row in after["registry"]])
            self.assertTrue(all(row["ready"] and row["available"] for row in after["registry"]))
        finally:
            panel.release("BEFORE_READY", FIRST)

        self.assertEqual({"deleted_runs": 0}, panel.api.post("/lab/reset", {}))
        fresh_run = panel.create(key=key)["run_id"]
        self.assertNotEqual(checkout, fresh_run)
        panel.gate(fresh_run, "ai_clarification")
        panel.expect(panel.ingress("POST", f"/api/runs/{fresh_run}/cancel"), 202)
        panel.state(fresh_run, "cancelled")

    def test_10_jenkins_callback_waits_for_owner_and_applies_rework_once(self):
        panel = self.panel
        adapter = panel.api.post("/lab/jenkins/adapter", {"projectId": panel.project, "worker": SECOND})["adapter_id"]
        yaml = (LAB / "fixtures/external-gate-flow.yaml").read_text()
        flow = panel.import_flow("run-worker-lab-jenkins", yaml)

        def result(execution_id, status):
            return panel.expect(panel.api.request("POST", "/lab/jenkins/callback", {
                "worker": SECOND, "executionId": execution_id, "result": status,
            }), 202)

        panel.arm("AFTER_EXTERNAL_TRIGGER")
        try:
            run_id = panel.create(flow=flow, external_gate_bindings={"jenkins": adapter})["run_id"]
            self.assertEqual(run_id, panel.reached("AFTER_EXTERNAL_TRIGGER")["run_id"])
            before = panel.observe(run_id)
            self.assertEqual(FIRST, before["runs"][0]["worker_id"])
            first, = before["external_gate_execution"]
            self.assertEqual("DISPATCHING", first["status"])
            panel.restart(SECOND)
            still_dispatching, = panel.observe(run_id)["external_gate_execution"]
            self.assertEqual(("DISPATCHING", first["resource_version"]),
                             (still_dispatching["status"], still_dispatching["resource_version"]))
            panel.restart(FIRST)

            def delivery_unknown():
                gate, = panel.observe(run_id)["external_gate_execution"]
                return gate if gate["status"] == "DELIVERY_UNKNOWN" else None

            unknown = until(delivery_unknown, 20)
            self.assertEqual(first["dispatch_attempts"], unknown["dispatch_attempts"])
        finally:
            panel.release("AFTER_EXTERNAL_TRIGGER")

        panel.api.post("/lab/nodes/stop", {"worker": FIRST, "crash": True})
        try:
            self.assertEqual("accepted", result(first["id"], "FAILURE")["result"])
            pending = panel.observe(run_id)
            saved, = pending["external_gate_execution"]
            self.assertEqual("WAITING_EXTERNAL_GATE", pending["runs"][0]["status"])
            self.assertEqual(("DELIVERY_UNKNOWN", SECOND), (saved["status"], saved["callback_received_by"]))
            self.assertEqual("FAILURE", json.loads(saved["callback_result_json"])["terminal"]["providerResult"])
            before_rework = Path(pending["runs"][0]["workspace_root"]) / "app/src/jenkins-input.txt"
            self.assertEqual("jenkins-check\n", before_rework.read_text())
            self.assertEqual([("prepare", 1), ("jenkins", 1)],
                             [(row["node_id"], row["attempt_no"]) for row in pending["node_executions"]])
            # Simulate the deadline passing while the owner is offline after accepting the callback.
            panel.db.sql("worker_cluster", f"""
                UPDATE external_gate_execution SET deadline_at=clock_timestamp()-interval '1 second'
                WHERE id='{first['id']}'
            """)
            self.assertEqual("duplicate", result(first["id"], "FAILURE")["result"])
        finally:
            panel.api.post("/lab/nodes/start", {"worker": FIRST})
            panel.wait_worker(FIRST)

        def second_build():
            gates = panel.observe(run_id)["external_gate_execution"]
            return gates[1] if len(gates) == 2 and gates[1]["status"] == "WAITING" else None

        second = until(second_build, 50)
        self.assertEqual("accepted", result(second["id"], "SUCCESS")["result"])
        panel.state(run_id, "completed")
        observed = panel.observe(run_id)
        self.assertEqual(["on_rework", "on_success"], [gate["route"] for gate in observed["external_gate_execution"]])
        self.assertEqual([1, 2], [row["attempt_no"] for row in observed["node_executions"] if row["node_id"] == "prepare"])
        callback, = [row for row in observed["external_gate_exchange"]
                     if row["execution_id"] == first["id"] and row["exchange_type"] == "CALLBACK"]
        self.assertEqual(1, callback["duplicate_count"])
        self.assertEqual(saved["terminal_exchange_id"], callback["id"])
        traces = panel.api.get(f"/lab/runs/{run_id}/trace")
        self.assertEqual([SECOND, SECOND], [row["worker_id"] for row in traces if row["event"] == "external_gate_callback_accepted"])
        self.assertEqual([FIRST, FIRST], [row["worker_id"] for row in traces if row["event"] == "external_gate_callback_applying"])
        self.assertEqual("jenkins-check\n", before_rework.read_text())

    def test_11_calendar_dispatch_leader_failover(self):
        panel = self.panel

        def registry():
            return panel.api.get("/lab/nodes")["registry"]

        def leaders():
            elected = [row["worker_id"] for row in registry() if row["schedule_leader"]]
            self.assertLessEqual(len(elected), 1)
            return elected

        leader, = until(leaders, 30)
        standby, = {FIRST, SECOND} - {leader}
        incarnation = panel.wait_worker(leader)["incarnation"]
        flow = panel.import_flow("run-worker-lab-command", (LAB / "fixtures/command-flow.yaml").read_text())
        api = Api(next(row["endpoint"] for row in registry() if row["worker_id"] == standby))
        api.login()
        schedule = api.post("/api/run-schedules", {
            "project_id": panel.project, "flow_canonical_name": flow, "target_branch": "main",
            "feature_request": "Verify scheduled worker election", "publish_mode": "local",
            "ai_session_mode": "isolated_attempt_sessions",
            "repository_aliases": ["app", "lib"], "cron_expr": "0 0 0 1 1 *",
            "timezone": "UTC", "overlap_strategy": "START_ANYWAY",
        }, expected=201)["id"]

        def dispatch(expected_count, expected_leader):
            panel.db.sql("worker_cluster", f"""
                UPDATE run_schedules SET next_fire_at=(clock_timestamp() AT TIME ZONE 'UTC')-interval '1 minute'
                WHERE id='{schedule}'
            """)

            def dispatched():
                rows = panel.db.rows("worker_cluster", f"""
                    SELECT r.id,t.worker_id FROM runs r JOIN run_worker_trace t ON t.run_id=r.id AND t.event='assigned'
                    WHERE r.schedule_id='{schedule}' ORDER BY r.created_at,r.id
                """)
                return rows if len(rows) >= expected_count else None

            try:
                runs = until(dispatched, 40)
            except AssertionError as error:
                state = panel.db.rows("worker_cluster", f"""
                    SELECT next_fire_at,last_run_id,last_launch_error_code,last_launch_error_message
                    FROM run_schedules WHERE id='{schedule}'
                """)
                self.fail(f"{error}. Schedule state: {state}")
            self.assertEqual(expected_count, len(runs))
            self.assertEqual(expected_leader, runs[-1]["worker_id"])
            panel.state(runs[-1]["id"], "completed", worker=expected_leader)

        dispatch(1, leader)
        panel.api.post("/lab/nodes/stop", {"worker": leader, "crash": True})
        try:
            until(lambda: leaders() == [standby], 35)
            dispatch(2, standby)
        finally:
            panel.api.post("/lab/nodes/start", {"worker": leader})
            panel.wait_worker(leader, incarnation)
        self.assertEqual([standby], leaders())

    def test_12_journal_keeps_a_transaction_intact_at_feed_limit(self):
        panel = self.panel
        run_id, other_run, legacy_run = (uuid.uuid4() for _ in range(3))
        target = f"projects [{panel.project}]"
        panel.db.sql("worker_cluster", f"""
            INSERT INTO run_worker_trace(run_id,worker_id,event,after_row,transaction_id)
            VALUES ('{legacy_run}','fixture','runs.insert','{{}}',NULL);
            BEGIN;
            SELECT id FROM projects WHERE id='{panel.project}' FOR UPDATE;
            INSERT INTO run_worker_trace_lock(target,mode) VALUES ('{target}','FOR UPDATE');
            INSERT INTO run_worker_trace(run_id,worker_id,event,after_row)
            SELECT '{run_id}','fixture','runs.update','{{}}' FROM generate_series(1,42);
            INSERT INTO run_worker_trace(run_id,worker_id,event,after_row)
            VALUES ('{other_run}','fixture','runs.update','{{}}');
            SELECT pg_sleep(1.05);
            COMMIT;
            BEGIN;
            INSERT INTO run_worker_trace(run_id,worker_id,event,after_row)
            VALUES ('{run_id}','fixture','runs.insert','{{}}');
            ROLLBACK;
        """)
        changes = panel.api.get(f"/lab/db/activity?run={run_id}")
        self.assertEqual(42, len(changes))
        transaction = changes[0]["transaction_id"]
        self.assertTrue(transaction)
        self.assertEqual({(str(run_id), transaction, "runs.update")},
                         {(row["run_id"], row["transaction_id"], row["event"]) for row in changes})
        lock, = changes[-1]["locks"]
        self.assertEqual((target, "FOR UPDATE"), (lock["target"], lock["mode"]))
        self.assertGreaterEqual(lock["held_ms"], 1000)
        self.assertEqual(43, sum(row["transaction_id"] == transaction for row in panel.api.get("/lab/db/activity")))
        legacy, = panel.api.get(f"/lab/db/activity?run={legacy_run}")
        self.assertIsNone(legacy["transaction_id"])
        self.assertEqual([], legacy["locks"])


class AcpStartupTest(PanelTestCase):
    @classmethod
    def setUpClass(cls):
        resources = contextlib.ExitStack()
        cls.addClassCleanup(resources.close)
        cls.root = Path(resources.enter_context(tempfile.TemporaryDirectory(prefix="acp-startup-", dir="/tmp")))
        command = shlex.join([sys.executable, str(Path(__file__).with_name("slow_acp_initialize.py").resolve()),
                              str(cls.root), str(LAB / "runtime/acp_fixture.py")])
        cls.panel = Panel(resources, cls.root, acp_command=command)
        # Leave one READY worker so both Runs compete for ACP slots in the same JVM.
        cls.panel.api.post("/lab/nodes/stop", {"worker": SECOND, "crash": False})

    def hold_initialize(self):
        (self.root / "held.json").unlink(missing_ok=True)
        (self.root / "hold-next-initialize").touch()
        run_id = self.panel.create(worker=FIRST)["run_id"]
        marker = self.root / "held.json"
        held = until(lambda: json.loads(marker.read_text()) if marker.is_file() else None, 20)
        self.assertEqual(run_id, held["run_id"])
        self.assertEqual(held["group"], held["child_group"])
        observation = self.panel.observe(run_id)
        self.assertEqual("QUEUED", observation["runs"][0]["status"])
        self.assertIsNone(observation["runs"][0]["acp_process_pid"])
        self.assertEqual([], observation["node_executions"])
        return held

    @staticmethod
    def alive(pid):
        result = subprocess.run(["ps", "-p", str(pid), "-o", "stat="], capture_output=True, text=True, check=False)
        return result.returncode == 0 and not result.stdout.strip().startswith("Z")

    def state(self, run_id, status):
        def find():
            row = self.panel.observe(run_id)["runs"][0]
            if row["status"] in {"FAILED", "CRASHED"}:
                self.fail(f"{row['status']}: {row['error_code']} {row['error_message']}")
            return row if row["status"] == status else None
        return until(find, 20)

    def cancel(self, run_id):
        self.panel.expect(self.panel.ingress("POST", f"/api/runs/{run_id}/cancel", worker=FIRST), 202)
        self.state(run_id, "CANCELLED")

    def suspend_before_pid(self):
        self.panel.arm("AFTER_ACP_SPAWN")
        run_id = self.panel.create(worker=FIRST)["run_id"]
        self.assertEqual(run_id, self.panel.reached("AFTER_ACP_SPAWN")["run_id"])
        observed = self.panel.observe(run_id)
        self.assertEqual("QUEUED", observed["runs"][0]["status"])
        self.assertIsNone(observed["runs"][0]["acp_process_pid"])
        self.assertEqual([], observed["node_executions"])
        listing = subprocess.check_output(["ps", "-ax", "-o", "pid=", "-o", "stat=", "-o", "command="], text=True)
        matches = [row.split(maxsplit=2) for row in listing.splitlines() if f"hgsdlc-acp-{run_id}_" in row]
        self.assertEqual(1, len(matches))
        pid, state, _ = matches[0]
        self.assertTrue(state.startswith("T"), state)
        return run_id, int(pid)

    def test_parallel_initialize_and_independent_stop(self):
        held = self.hold_initialize()
        second = self.panel.create(worker=FIRST)["run_id"]
        self.assertEqual(FIRST, self.state(second, "WAITING_GATE")["worker_id"])
        self.assertTrue(self.alive(held["pid"]))
        self.assertTrue(self.alive(held["child_pid"]))
        self.cancel(held["run_id"])
        self.assertFalse(self.alive(held["pid"]))
        self.assertFalse(self.alive(held["child_pid"]))
        self.state(second, "WAITING_GATE")
        self.cancel(second)

    def test_restart_reaps_unregistered_attempt_and_descendant(self):
        held = self.hold_initialize()
        self.panel.api.post("/lab/nodes/start", {"worker": SECOND, "crash": False})
        self.panel.wait_worker(SECOND)
        self.assertTrue(self.alive(held["pid"]))
        self.panel.restart(FIRST)
        self.assertFalse(self.alive(held["pid"]))
        self.assertFalse(self.alive(held["child_pid"]))
        self.state(held["run_id"], "WAITING_GATE")
        observed = self.panel.observe(held["run_id"])
        self.assertEqual([1], [attempt["attempt_no"] for attempt in observed["node_executions"]])
        self.cancel(held["run_id"])

    @unittest.skipUnless(sys.platform == "darwin", "Darwin spawns ACP suspended until the PID is saved")
    def test_restart_reaps_suspended_launch_before_pid_is_saved(self):
        run_id, old_pid = self.suspend_before_pid()
        self.panel.restart(FIRST)
        self.assertFalse(self.alive(old_pid))
        self.state(run_id, "WAITING_GATE")
        attempts = self.panel.observe(run_id)["node_executions"]
        self.assertEqual([1], [attempt["attempt_no"] for attempt in attempts])
        self.cancel(run_id)

    @unittest.skipUnless(sys.platform == "darwin", "Darwin spawns ACP suspended until the PID is saved")
    def test_stop_revokes_suspended_launch(self):
        run_id, pid = self.suspend_before_pid()
        try:
            self.cancel(run_id)
            self.assertFalse(self.alive(pid))
            self.assertEqual([], self.panel.observe(run_id)["node_executions"])
        finally:
            self.panel.release("AFTER_ACP_SPAWN")


if __name__ == "__main__":
    if "--browser" in sys.argv:
        with contextlib.ExitStack() as resources:
            folder = resources.enter_context(tempfile.TemporaryDirectory(prefix="worker-cluster-ui-", dir="/tmp"))
            panel = Panel(resources, Path(folder).resolve(), qwen="--qwen" in sys.argv, load_flow=False)
            browser_env = {**os.environ, "LAB_DB_PASSWORD": panel.db.env["LAB_DB_PASSWORD"],
                           "LAB_TEST_SQL_COMMAND": json.dumps(panel.db.sql_command("worker_cluster"))}
            result = subprocess.run(["node", str(Path(__file__).with_name("runtime_panel_browser.cjs")), panel.api.address],
                                    env=browser_env, capture_output=True, text=True, timeout=240, check=False)
            if result.returncode:
                print(result.stderr, file=sys.stderr, end="")
                panel.log_tail()
                raise SystemExit(result.returncode)
            observed = json.loads(result.stdout)
            command_state = panel.observe(observed["command_run_id"])
            assert [row["node_id"] for row in command_state["node_executions"]] == ["prepare", "verify", "terminal"]
            assert {row["effect_kind"] for row in command_state["run_effect"]} == {"GIT_PUSH"}
            command_ref = "refs/heads/run/" + str(uuid.UUID(observed["command_run_id"]))
            command_commit = command("git", "--git-dir", str(panel.origin()), "rev-parse", command_ref)
            assert command("git", "--git-dir", str(panel.origin()), "show", command_ref + ":src/smoke-check.txt") == "verified " + observed["command_sha256"]
            print(f"Command preset COMPLETED, Git {command_ref} {command_commit}")
            ref = "refs/heads/run/" + str(uuid.UUID(observed["run_id"]))
            actual = command("git", "--git-dir", str(panel.origin()), "rev-parse", ref)
            assert command("git", "--git-dir", str(panel.origin()), "show", ref + ":src/command-a.txt") == "verified-a " + observed["sha256"]
            assert command("git", "--git-dir", str(panel.origin()), "show", ref + ":README.md").endswith(observed["workspace_edit"])
            qwen_state = panel.observe(observed["run_id"])
            attempt_dir = Path(qwen_state["runs"][0]["workspace_root"]) / ".hgsdlc/nodes/ai2/attempt-2"
            rework_prompt = (attempt_dir / "prompt.md").read_text()
            assert "Set the second line to revision=2." in rework_prompt
            assert ".hgsdlc/nodes/ai2/attempt-2/step-summary.json" in rework_prompt
            summary_path = attempt_dir / "step-summary.json"
            attempt, = [row for row in qwen_state["node_executions"] if row["node_id"] == "ai2" and row["attempt_no"] == 2]
            if summary_path.is_file():
                assert json.loads(summary_path.read_text()) == json.loads(attempt["step_summary_json"])
            published = command("git", "--git-dir", str(panel.origin()), "ls-tree", "-r", "--name-only", ref)
            assert all(not path.endswith("/step-summary.json") for path in published.splitlines())
            print(f"AI2 attempt 2 prompt verified, summary file={summary_path.is_file()}, DB summary={bool(attempt['step_summary_json'])}")
            print(f"Panel run COMPLETED, requirements {observed['sha256']}, Git {ref} {actual}")
            print("Gate race verified in Chromium: Rework 202, Approve 409, one transaction with a long lock")
            jenkins_id = observed["jenkins_run_id"]
            jenkins_state = panel.observe(jenkins_id)
            assert [row["route"] for row in jenkins_state["external_gate_execution"]] == ["on_rework", "on_success"]
            assert {row["callback_received_by"] for row in jenkins_state["external_gate_execution"]} == {SECOND}
            jenkins_ref = "refs/heads/run/" + str(uuid.UUID(jenkins_id))
            assert command("git", "--git-dir", str(panel.origin()), "show", jenkins_ref + ":src/jenkins-input.txt") == "jenkins-check"
            print(f"Jenkins preset COMPLETED after rework, callbacks via {SECOND}, Git {jenkins_ref}")
    else:
        unittest.main(verbosity=2)
