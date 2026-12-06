"""Run through the panel's HTTP ingress. Read DB via its independent observer and Git directly."""
import base64
import concurrent.futures
import contextlib
import hashlib
import json
import os
import pathlib
import secrets
import shutil
import socket
import subprocess
import tempfile
import time
import unittest
import urllib.error
import urllib.request
import uuid

FIRST = "dc1/run-0"
SECOND = "dc1/run-1"
PROJECT = "f0b82534-5339-4ca0-b70f-1c2d7d2721fc"
SERIAL_PROJECT = "f0b82534-5339-4ca0-b70f-1c2d7d2721fd"
FLOW = "run-worker-lab"
FOLLOWUP_FLOW = "run-worker-lab-followup"
ROOT = pathlib.Path.cwd()


def port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def until(predicate, seconds=25):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        try:
            result = predicate()
            if result:
                return result
        except (ConnectionError, urllib.error.URLError):
            pass
        time.sleep(0.075)
    raise AssertionError("The expected observation did not arrive before the deadline")


def run(*args, env=None):
    result = subprocess.run(args, env=env, capture_output=True, text=True, timeout=35)
    if result.returncode:
        message = result.stderr.strip()
        for key in ("LAB_DB_PASSWORD", "LAB_OBSERVER_PASSWORD"):
            secret = (env or os.environ).get(key)
            if secret:
                message = message.replace(secret, "[redacted]")
        raise RuntimeError(f"{pathlib.Path(args[0]).name} exited {result.returncode}\n{message}")
    return result.stdout.strip()


class WorkerLabArchitectureTest(unittest.TestCase):
    def test_engine_dependencies_point_toward_application_and_domain(self):
        worker = ROOT / "engine/src/main/java/ru/hgd/sdlc/worker"
        for source in (worker / "application").rglob("*.java"):
            with self.subTest(source=source.name):
                self.assertNotRegex(source.read_text(), r"ru\.hgd\.sdlc\.worker\.(?:infrastructure|repository|http)\.")
        for source in (worker / "domain").rglob("*.java"):
            with self.subTest(source=source.name):
                self.assertNotRegex(source.read_text(), r"ru\.hgd\.sdlc\.worker\.(?:application|infrastructure|repository|http)\.")

    def test_ports_and_adapters_have_role_suffixes(self):
        worker = ROOT / "engine/src/main/java/ru/hgd/sdlc/worker"
        for source in (worker / "application/port").rglob("*.java"):
            self.assertTrue(source.stem.endswith("Port"), source.name)
        for adapters in ("infrastructure", "repository"):
            for source in (worker / adapters).glob("*.java"):
                self.assertTrue(source.stem.endswith("Adapter"), source.name)


class WorkerLabTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix="worker-lab-test-")
        cls.addClassCleanup(cls.temp.cleanup)
        cls.directory = pathlib.Path(cls.temp.name)
        cls.root = cls.directory / "lab"
        cls.env = dict(os.environ, LC_ALL="C", LAB_DB_USER="worker_lab",
                       LAB_DB_PASSWORD=secrets.token_hex(16), LAB_OBSERVER_PASSWORD=secrets.token_hex(16),
                       LAB_ROOT=str(cls.root), LAB_QUEUE_MS="350", LAB_HEARTBEAT_MS="350",
                       LAB_STALE_MS="3500", LAB_STOP_MS="100", LAB_WORKERS=os.getenv("LAB_TEST_WORKERS", "2"))
        java = os.environ["LAB_TEST_JAVA"]
        configured = os.getenv("LAB_TEST_PG_BIN")
        pg_bin = pathlib.Path(configured) if configured else None

        def binary(name):
            path = str(pg_bin / name) if pg_bin else shutil.which(name)
            if not path:
                raise RuntimeError("Set LAB_TEST_PG_BIN to the PostgreSQL 16 bin directory")
            return path

        pg = cls.directory / "pg"
        pg_port = port()
        database_url = f"jdbc:postgresql://127.0.0.1:{pg_port}/"
        cls.env["LAB_JDBC_URL"] = database_url + "hgsdlc_worker_lab"
        secret = cls.directory / "pg-secret"
        secret.touch(mode=0o600)
        secret.write_text(cls.env["LAB_DB_PASSWORD"] + "\n")
        run(binary("initdb"), "-D", str(pg), "-U", "worker_lab", "-E", "UTF8",
            "--auth=scram-sha-256", "--pwfile", str(secret), env=cls.env)
        secret.unlink()
        # Keep Unix socket name short and independent of the database path.
        sockets = tempfile.TemporaryDirectory(prefix="wlpg-", dir="/tmp")
        cls.addClassCleanup(sockets.cleanup)
        ctl = binary("pg_ctl")
        run(ctl, "-D", str(pg), "-o", f"-h 127.0.0.1 -p {pg_port} -k {sockets.name}",
            "-l", str(cls.directory / "postgres.log"), "-w", "start", env=cls.env)
        cls.addClassCleanup(run, ctl, "-D", str(pg), "-m", "fast", "-w", "stop", env=cls.env)
        run(java, "-cp", os.environ["LAB_TEST_PG_DRIVER"],
            str(ROOT / "lab-control/src/integration/LabDatabaseSetup.java"),
            database_url + "postgres", cls.env["LAB_JDBC_URL"], env=cls.env)
        cls.panel = f"http://127.0.0.1:{port()}"
        with (cls.directory / "control.log").open("w") as log:
            cls.supervisor = subprocess.Popen([java, "-Xmx256m", "-XX:ActiveProcessorCount=2", "-jar",
                                               str(ROOT / "lab-control/build/libs/lab-control.jar"),
                                               "--server.port=" + cls.panel.rsplit(":", 1)[1]],
                                              env=cls.env, stdout=log, stderr=subprocess.STDOUT)
        cls.addClassCleanup(cls.stop_supervisor)
        try:
            expected = [FIRST, SECOND]
            if cls.env["LAB_WORKERS"] == "6":
                expected.extend(["dc1/run-2", "dc2/run-0", "dc2/run-1", "dc2/run-2"])
            until(lambda: all(cls.ingress("GET", "/api/worker", worker=worker)[0] == 200 for worker in expected),
                  seconds=45)
        except AssertionError:
            cls.print_logs()
            raise

    @classmethod
    def stop_supervisor(cls):
        if cls.supervisor.poll() is None:
            cls.supervisor.terminate()
            try:
                cls.supervisor.wait(timeout=30)
            except subprocess.TimeoutExpired:
                cls.supervisor.kill()
                cls.supervisor.wait(timeout=10)

    @classmethod
    def tearDownClass(cls):
        if any(error for _, error in cls._outcome_results()):
            cls.print_logs()

    @classmethod
    def _outcome_results(cls):
        return getattr(cls, "failures", [])

    @classmethod
    def print_logs(cls):
        for log in [cls.directory / "control.log", *cls.root.glob("workers/*/*/worker.log")]:
            if log.exists():
                print(f"\n{log}\n" + "\n".join(log.read_text().splitlines()[-60:]))

    @classmethod
    def call(cls, path, body=None):
        req = urllib.request.Request(cls.panel + path, data=None if body is None else json.dumps(body).encode(),
                                     headers={"Content-Type": "application/json"})
        try:
            result = urllib.request.urlopen(req, timeout=7)
        except urllib.error.HTTPError as failure:
            result = failure
        with contextlib.closing(result):
            raw = result.read()
            if result.headers.get_content_type() == "application/octet-stream":
                return result.status, raw
            return result.status, json.loads(raw) if raw else None

    @classmethod
    def ingress(cls, method, path, body=None, *, worker=SECOND, key=None, file=None, query=None):
        return cls.call("/lab/request", {"worker": worker, "path": path, "method": method,
                                       "body": body, "key": key, "file": file, "query": query, "actor": "integration"})

    def ok(self, result, expected=200):
        code, body = result
        self.assertEqual(expected, code, body)
        return body

    def barrier(self, point, method="GET", worker=FIRST):
        return self.ok(self.ingress(method, "/internal/lab/barriers/" + point, worker=worker))

    def reached(self, point, worker=FIRST):
        return until(lambda: self.barrier(point, worker=worker)["status"] == "REACHED")

    def create(self, mode="shared_run_session", key=None, feature="test feature", *, project=PROJECT, worker=SECOND, flow=FLOW):
        body = {"project_id": project, "flow_canonical_name": flow, "feature_request": feature, "ai_session_mode": mode}
        return self.ok(self.ingress("POST", "/api/runs", body, key=key or str(uuid.uuid4()), worker=worker), 201)

    def run_view(self, run_id, expected):
        def state():
            view = self.ok(self.ingress("GET", "/api/runs/" + run_id))
            return view if view["status"] == expected.lower() else None
        return until(state)

    def inspect(self, run_id):
        return self.ok(self.call(f"/lab/runs/{run_id}/observations"))

    def gate(self, run_id, kind):
        run = self.run_view(run_id, "WAITING_GATE")
        gate = self.ok(self.ingress("GET", f"/api/runs/{run_id}/gates/current"))
        self.assertEqual(run["current_gate"], gate)
        self.assertEqual(kind.lower(), gate["gate_kind"], gate)
        return gate

    def gate_action(self, gate, decision, text, key=None, worker=SECOND):
        action = {"ANSWER": "submit-input", "SUBMIT_INPUT": "submit-input", "APPROVE": "approve", "REWORK": "request-rework"}[decision]
        body = {"expected_gate_version": gate["resource_version"]}
        if decision == "SUBMIT_INPUT":
            body["artifacts"] = [{"artifact_key": "requirements", "path": "requirements.md", "scope": "run",
                                  "content_base64": base64.b64encode(text.encode()).decode()}]
        elif decision == "REWORK":
            body.update(instruction=text, keep_changes=True, session_policy="resume_previous_session",
                        expected_discussion_version=gate["discussion_version"])
        else:
            body["comment"] = text
        if decision in {"APPROVE", "REWORK"} and key is None:
            key = str(uuid.uuid4())
        return self.ingress("POST", f"/api/gates/{gate['gate_id']}/{action}", body, key=key, worker=worker)

    def decide(self, gate, decision, text="", key=None, expected=200, worker=SECOND):
        return self.ok(self.gate_action(gate, decision, text, key, worker), expected)

    def stop(self, run_id):
        return self.ok(self.ingress("POST", f"/api/runs/{run_id}/cancel"))

    def restart(self, worker=FIRST):
        before = self.ok(self.ingress("GET", "/api/worker", worker=worker))["incarnation"]
        self.ok(self.call("/lab/nodes/restart", {"worker": worker, "crash": True}))
        def registered():
            code, payload = self.ingress("GET", "/api/worker", worker=worker)
            return code == 200 and payload["incarnation"] != before
        until(registered, seconds=40)

    def test_01_flow_sessions_versions_and_git(self):
        self.barrier("AFTER_FIRST_CHECKOUT", "POST")
        self.barrier("AFTER_SESSION", "POST")
        key = str(uuid.uuid4())
        created = self.create("isolated_attempt_sessions", key)
        run_id = created["run_id"]
        self.assertEqual(FIRST, self.inspect(run_id)["run"][0]["worker_id"])
        self.assertEqual("created", created["status"])
        self.reached("AFTER_FIRST_CHECKOUT")
        self.assertEqual(created, self.create("isolated_attempt_sessions", key))
        self.run_view(run_id, "CREATED")
        self.assertEqual(2, len(self.inspect(run_id)["repositories"]))
        self.barrier("AFTER_FIRST_CHECKOUT", "DELETE")
        self.reached("AFTER_SESSION")
        self.run_view(run_id, "QUEUED")
        self.assertEqual([], self.inspect(run_id)["attempts"])
        history = self.root / "workers" / FIRST / "agent-home" / run_id / "1"
        session_files = list(history.glob("*.jsonl"))
        self.assertEqual(1, len(session_files))
        self.assertNotIn('"prompt"', session_files[0].read_text())
        self.barrier("BEFORE_PROCESS_EXIT", "POST")
        self.barrier("AFTER_SESSION", "DELETE")
        clarification = self.gate(run_id, "CLARIFICATION")
        self.reached("BEFORE_PROCESS_EXIT")
        attempt = self.inspect(run_id)["attempts"][0]
        receipt = str(uuid.uuid4())
        answer = self.decide(clarification, "ANSWER", "пустая строка", key=receipt)
        self.assertEqual(answer, self.decide(clarification, "ANSWER", "пустая строка", key=receipt, worker=FIRST))
        self.run_view(run_id, "QUEUED")
        self.assertNotIn('"load"', session_files[0].read_text())
        self.barrier("BEFORE_PROCESS_EXIT", "DELETE")
        input_gate = self.gate(run_id, "HUMAN_INPUT")
        self.assertEqual(attempt["id"], input_gate["node_execution_id"])
        journal = [json.loads(line) for line in session_files[0].read_text().splitlines()]
        old_pid = journal[0]["pid"]
        self.assertNotEqual(old_pid, next(entry["pid"] for entry in journal if entry["event"] == "load"))
        with self.assertRaises(ProcessLookupError):
            os.kill(old_pid, 0)
        self.barrier("BEFORE_GATE_APPLY", "POST")
        with concurrent.futures.ThreadPoolExecutor() as pool:
            replies = list(pool.map(lambda item: self.gate_action(input_gate, "SUBMIT_INPUT", item[1], worker=item[0]),
                [(FIRST, "строка A"), (SECOND, "строка B")]))
        self.assertEqual([200, 409], sorted(code for code, _ in replies))
        accepted = ("строка A" if replies[0][0] == 200 else "строка B").encode()
        self.reached("BEFORE_GATE_APPLY")
        self.ok(self.ingress("GET", f"/api/runs/{run_id}/file", file="requirements.md"), 404)
        self.barrier("BEFORE_GATE_APPLY", "DELETE")
        approval = self.gate(run_id, "HUMAN_APPROVAL")
        file = self.ok(self.ingress("GET", f"/api/runs/{run_id}/file", file="requirements.md"))
        digest = hashlib.sha256(accepted).hexdigest()
        self.assertEqual(accepted, file["content"].encode())
        self.assertEqual(digest, file["hash"])
        result = self.ok(self.ingress("GET", f"/api/runs/{run_id}/file", file="app/src/result.txt"))
        self.assertTrue(result["content"].startswith(f"requirements-sha256={digest}\n"))
        self.assertEqual(approval, self.ok(self.ingress("GET", "/api/gates/" + approval["gate_id"])))
        reads = [event for event in self.ok(self.call(f"/lab/runs/{run_id}/trace"))
                 if event["event"] == "OWNER_FILE_READ"]
        self.assertEqual([(FIRST, "requirements.md"), (FIRST, "app/src/result.txt")],
                         [(event["worker_id"], event["detail"]) for event in reads])
        self.assertNotEqual(attempt["session_id"], self.inspect(run_id)["attempts"][-1]["session_id"])

        self.ok(self.ingress("POST", f"/api/runtime/gates/{approval['gate_id']}/review-comments",
                             {"body": "добавить проверку", "client_request_id": str(uuid.uuid4())}))
        self.decide(approval, "REWORK", "поправить", expected=409)
        updated = self.ok(self.ingress("GET", "/api/gates/" + approval["gate_id"]))
        self.decide(updated, "REWORK", "поправить")
        new_approval = until(lambda: self._new_gate(run_id, approval["gate_id"]))
        self.decide(approval, "APPROVE", expected=409)
        self.barrier("AFTER_GIT_PUSH", "POST")
        self.decide(new_approval, "APPROVE")
        self.reached("AFTER_GIT_PUSH")
        self.run_view(run_id, "WAITING_PUBLISH")
        wanted = self.inspect(run_id)["effects"][0]["wanted_sha"]
        origin = self.root / "fixtures/app.git"
        actual = run("git", "--git-dir", str(origin), "rev-parse", f"refs/heads/lab/{run_id}")
        self.assertEqual(wanted, actual)
        self.restart()
        self.run_view(run_id, "COMPLETED")
        effects = self.inspect(run_id)["effects"]
        self.assertEqual(["CONFIRMED", "CONFIRMED"], [effect["state"] for effect in effects])
        self.assertEqual(actual, run("git", "--git-dir", str(origin), "rev-parse", f"refs/heads/lab/{run_id}"))
        for effect in effects:
            log = self.root / "fixtures" / (effect["effect_key"] + ".git") / "lab-receive.log"
            updates = [line.split() for line in log.read_text().splitlines() if line.endswith(f"/{run_id}")]
            self.assertEqual([["0" * 40, effect["wanted_sha"], f"refs/heads/lab/{run_id}"]], updates)
        self.check_trace_snapshots(run_id, digest)

    def check_trace_snapshots(self, run_id, digest):
        path = f"/lab/runs/{run_id}/trace"
        events = self.ok(self.call(path))
        self.assertEqual(sorted(event["seq"] for event in events), [event["seq"] for event in events])
        self.assertTrue(any(run["id"] == run_id for run in self.ok(self.call("/lab/trace/runs"))))
        self.assertEqual(["CREATE_REQUEST_RECEIVED", "CREATE_RUN_COMMAND_VALIDATED", "WORKER_POOL_EVALUATED", "CREATED"],
                         [event["event"] for event in events[:4]])
        self.assertEqual(SECOND, events[0]["worker_id"])
        self.assertEqual("CreateRunCommand", events[1]["detail"])
        self.assertEqual(SECOND, events[1]["worker_id"])
        self.assertEqual(sorted(event["at"] for event in events[:3]), [event["at"] for event in events[:3]])
        selection = json.loads(events[2]["detail"])
        self.assertEqual(FIRST, selection["owner"])
        self.assertEqual(int(self.env["LAB_WORKERS"]), len(selection["candidates"]))

        def snapshot(kind):
            number = next(event["seq"] for event in events if event["event"] == kind)
            return self.ok(self.call(f"{path}/{number}"))["tables"]

        self.assertIsNone(snapshot("CREATE_REQUEST_RECEIVED"))
        self.assertIsNone(snapshot("CREATE_RUN_COMMAND_VALIDATED"))
        self.assertIsNone(snapshot("WORKER_POOL_EVALUATED"))
        created = snapshot("CREATED")
        self.assertEqual("CREATED", created["runs"][0]["status"])
        self.assertEqual({"app", "lib"}, {repo["alias"] for repo in created["run_repositories"]})
        self.assertTrue(all(repo["base_sha"] is None for repo in created["run_repositories"]))
        workspace = snapshot("WORKSPACE_READY")
        self.assertEqual("QUEUED", workspace["runs"][0]["status"])
        self.assertTrue(all(len(repo["base_sha"]) == 40 for repo in workspace["run_repositories"]))
        session = snapshot("ACP_SESSION_READY")
        self.assertEqual("QUEUED", session["runs"][0]["status"])
        self.assertIsNone(session["node_executions"])
        permitted = snapshot("DELIVERY_PERMITTED")
        self.assertEqual("RUNNING", permitted["runs"][0]["status"])
        self.assertIsNotNone(permitted["node_executions"][0]["session_id"])
        written = snapshot("GATE_FILE_WRITTEN")
        self.assertIsNone(written["artifact_versions"])
        self.assertIn(digest, {blob["digest"] for blob in written["run_input_blob"]})
        completed = snapshot("COMPLETED")
        self.assertEqual("COMPLETED", completed["runs"][0]["status"])
        self.assertEqual(["CONFIRMED", "CONFIRMED"], [effect["state"] for effect in completed["run_effect"]])
        self.ok(self.call(f"/lab/runs/{uuid.uuid4()}/trace/{events[0]['seq']}"), 404)
        lab_sources = ROOT / "engine/src/main/java/ru/hgd/sdlc/worker"
        backend_sources = ROOT / "../../backend/src/main/java/ru/hgd/sdlc"
        for file, path in (
                ("RunPlacementTxService.java", lab_sources / "application/RunPlacementTxService.java"),
                ("RunCommandService.java", lab_sources / "application/RunCommandService.java"),
                ("RunQueueService.java", lab_sources / "application/RunQueueService.java"),
                ("RunQueryService.java", lab_sources / "application/RunQueryService.java"),
                ("RunRepositoryAdapter.java", lab_sources / "repository/RunRepositoryAdapter.java"),
                ("WorkerPool.java", lab_sources / "domain/WorkerPool.java"),
                ("backend-RunCreationFacade.java", backend_sources / "adapters/rest/runtime/RunCreationFacade.java"),
                ("backend-RuntimeQueryService.java", backend_sources / "application/execution/service/RuntimeQueryService.java")):
            with urllib.request.urlopen(self.panel + "/trace-source/" + file, timeout=5) as source:
                self.assertEqual(path.read_bytes(), source.read(), file)

    def _new_gate(self, run_id, old):
        item = self.ok(self.ingress("GET", "/api/runs/" + run_id))
        gate = item["current_gate"]
        if gate and gate["gate_id"] != old:
            return gate
        return None

    def test_02_stop_during_checkout(self):
        self.barrier("AFTER_FIRST_CHECKOUT", "POST")
        run_id = self.create()["run_id"]
        self.reached("AFTER_FIRST_CHECKOUT")
        self.assertEqual("stopping", self.stop(run_id)["status"])
        self.run_view(run_id, "CANCELLED")
        self.barrier("AFTER_FIRST_CHECKOUT", "DELETE")
        self.assertEqual([], self.inspect(run_id)["attempts"])
        self.assertNotIn("WORKSPACE_READY", [event["event"] for event in self.inspect(run_id)["events"]])

    def test_03_created_waits_for_original_owner(self):
        self.barrier("BEFORE_WORKSPACE_COMMIT", "POST")
        run_id = self.create()["run_id"]
        self.reached("BEFORE_WORKSPACE_COMMIT")
        self.ok(self.ingress("GET", f"/api/runs/{run_id}/file", file="feature.txt"), 404)
        self.barrier("BEFORE_HEARTBEAT", "POST")
        self.reached("BEFORE_HEARTBEAT")
        try:
            time.sleep(4.5)
            waiting = self.inspect(run_id)
            self.assertEqual(("CREATED", FIRST, 1), tuple(waiting["run"][0][key]
                             for key in ("status", "worker_id", "assignment_version")))
            self.assertFalse(waiting["attempts"])
            self.assertNotIn("REASSIGNED", [event["event"] for event in waiting["events"]])
        finally:
            self.barrier("BEFORE_WORKSPACE_COMMIT", "DELETE")
            self.barrier("BEFORE_HEARTBEAT", "DELETE")
        gate = self.gate(run_id, "CLARIFICATION")
        resumed = self.inspect(run_id)["run"][0]
        self.assertEqual((FIRST, 1), (resumed["worker_id"], resumed["assignment_version"]))
        events = self.inspect(run_id)["events"]
        ready = [event["worker_id"] for event in events if event["event"] == "WORKSPACE_READY"]
        self.assertEqual([FIRST], ready)
        self.stop(run_id)
        self.run_view(run_id, "CANCELLED")
        self.assertEqual(run_id, gate["run_id"])

    def test_04_crash_after_prompt_requires_recover(self):
        self.barrier("AFTER_AGENT_WRITE", "POST")
        run_id = self.create()["run_id"]
        self.reached("AFTER_AGENT_WRITE")
        self.run_view(run_id, "RUNNING")
        interrupted = self.inspect(run_id)["attempts"][0]
        self.restart()
        self.run_view(run_id, "CRASHED")
        path = f"/api/runs/{run_id}"
        self.ok(self.ingress("POST", path + "/retry"), 409)
        self.ok(self.ingress("POST", path + "/publish/retry"), 409)
        queued = self.ok(self.ingress("POST", path + "/recover"))
        self.assertEqual("queued", queued["status"])
        self.gate(run_id, "CLARIFICATION")
        attempts = self.inspect(run_id)["attempts"]
        self.assertEqual(2, len(attempts))
        self.assertEqual(interrupted["id"], attempts[-1]["retry_of"])
        self.stop(run_id)
        self.run_view(run_id, "CANCELLED")

    def test_05_review_versions_and_shared_session(self):
        run_id = self.create()["run_id"]
        clarification = self.gate(run_id, "CLARIFICATION")
        self.decide(clarification, "ANSWER", "пробел")
        self.decide(self.gate(run_id, "HUMAN_INPUT"), "SUBMIT_INPUT", "ввод для review")
        gate = self.gate(run_id, "HUMAN_APPROVAL")
        attempts = self.inspect(run_id)["attempts"]
        self.assertEqual(attempts[0]["session_id"], attempts[1]["session_id"])
        path = "/api/runtime/gates/" + gate["gate_id"]
        self.assertIsNone(self.ok(self.ingress("GET", path + "/review"))["cycle"])
        start = {"expected_gate_version": gate["resource_version"], "initial_verdict": "APPROVE",
                 "client_request_id": str(uuid.uuid4())}
        self.ok(self.ingress("POST", path + "/start-review", start, key=str(uuid.uuid4())), 400)
        review = self.ok(self.ingress("POST", path + "/start-review", start))
        self.assertEqual("REVIEW_IN_PROGRESS", review["phase"])
        self.assertEqual(review, self.ok(self.ingress("POST", path + "/start-review", start, worker=FIRST)))
        self.decide(gate, "APPROVE", expected=409, worker=FIRST)
        self.run_view(run_id, "WAITING_GATE")
        vote_path = path + "/review-decision"
        votes = [{"expected_cycle_version": review["cycle"]["version"], "reviewer_role": role, "verdict": "APPROVE",
                  "client_request_id": str(uuid.uuid4())} for role in ["PRODUCT_OWNER", "QA"]]
        with concurrent.futures.ThreadPoolExecutor() as pool:
            replies = list(pool.map(lambda item: self.ingress("POST", vote_path, item[1], worker=item[0]),
                                    zip([FIRST, SECOND], votes)))
        self.assertEqual([200, 409], sorted(code for code, _ in replies))
        missing = votes[0 if replies[0][0] == 409 else 1]
        current = self.ok(self.ingress("GET", path + "/review"))
        self.assertEqual(["APPROVED", "PENDING"], sorted(slot["status"] for slot in current["slots"]))
        missing["expected_cycle_version"] = current["cycle"]["version"]
        missing["client_request_id"] = str(uuid.uuid4())
        decision = self.ok(self.ingress("POST", vote_path, missing, key=missing["client_request_id"]))
        self.assertEqual("APPROVED", decision["phase"])
        self.assertEqual("COMPLETED_UNANIMOUS", decision["cycle"]["status"])
        self.assertEqual(decision, self.ok(self.ingress("POST", vote_path, missing, worker=FIRST)))
        self.ok(self.ingress("POST", vote_path, dict(missing, comment="changed")), 409)
        self.run_view(run_id, "COMPLETED")

    def test_06_timer_picks_up_run_before_remote_wake(self):
        self.barrier("BEFORE_WAKE_DELIVERY", "POST", worker=SECOND)
        run_id = self.create()["run_id"]
        self.reached("BEFORE_WAKE_DELIVERY", worker=SECOND)
        self.gate(run_id, "CLARIFICATION")
        self.assertEqual("REACHED", self.barrier("BEFORE_WAKE_DELIVERY", worker=SECOND)["status"])
        self.barrier("BEFORE_WAKE_DELIVERY", "DELETE", worker=SECOND)
        self.assertEqual(1, len(self.inspect(run_id)["attempts"]))
        self.stop(run_id)
        self.run_view(run_id, "CANCELLED")

    def test_07_stop_after_file_write_before_artifact_commit(self):
        run_id = self.create()["run_id"]
        self.decide(self.gate(run_id, "CLARIFICATION"), "ANSWER", "готово")
        gate = self.gate(run_id, "HUMAN_INPUT")
        self.barrier("AFTER_GATE_WRITE", "POST")
        self.decide(gate, "SUBMIT_INPUT", "байты до Stop")
        self.reached("AFTER_GATE_WRITE")
        state = self.inspect(run_id)
        self.assertEqual([], state["artifacts"])
        self.assertEqual("QUEUED", state["run"][0]["status"])
        self.stop(run_id)
        self.run_view(run_id, "CANCELLED")
        state = self.inspect(run_id)
        self.assertEqual([], state["artifacts"])
        self.assertEqual(1, len(state["attempts"]))
        file = self.ok(self.ingress("GET", f"/api/runs/{run_id}/file", file="requirements.md"))
        self.assertEqual("байты до Stop", file["content"])

    def test_08_restart_before_attempt_commit(self):
        self.barrier("AFTER_SESSION", "POST")
        run_id = self.create()["run_id"]
        self.reached("AFTER_SESSION")
        folder = self.root / "workers" / FIRST / "agent-home" / run_id / "1"
        abandoned = next(folder.glob("*.jsonl"))
        self.assertEqual([], self.inspect(run_id)["attempts"])
        self.restart()
        gate = self.gate(run_id, "CLARIFICATION")
        self.assertNotIn('"prompt"', abandoned.read_text())
        self.assertNotEqual(abandoned.stem, self.inspect(run_id)["attempts"][0]["session_id"])
        self.assertEqual(run_id, gate["run_id"])
        self.stop(run_id)
        self.run_view(run_id, "CANCELLED")

    def test_09_simultaneous_create_with_one_key(self):
        key = str(uuid.uuid4())
        payload = {"project_id": PROJECT, "feature_request": "same key", "ai_session_mode": "shared_run_session"}
        with concurrent.futures.ThreadPoolExecutor() as pool:
            accepted = list(pool.map(lambda worker: self.ok(self.ingress("POST", "/api/runs",
                payload, key=key, worker=worker), 201), [FIRST, SECOND]))
        self.assertEqual(accepted[0], accepted[1])
        self.ok(self.ingress("POST", "/api/runs", dict(payload, feature_request="different"), key=key), 409)
        self.ok(self.ingress("POST", "/api/runs", dict(payload, flow_canonical_name=FOLLOWUP_FLOW), key=key), 409)
        run_id = accepted[0]["run_id"]
        trace = self.ok(self.call(f"/lab/runs/{run_id}/trace"))
        for event in ("CREATE_REQUEST_RECEIVED", "CREATE_RUN_COMMAND_VALIDATED", "WORKER_POOL_EVALUATED", "CREATED"):
            self.assertEqual(1, sum(row["event"] == event for row in trace))
        self.stop(run_id)
        self.run_view(run_id, "CANCELLED")

    def test_10_adjacent_nodes_share_process_and_use_isolated_sessions(self):
        created = self.create("isolated_attempt_sessions", flow=FOLLOWUP_FLOW)
        self.assertEqual(FOLLOWUP_FLOW, created["flow_canonical_name"])
        run_id = created["run_id"]
        self.decide(self.gate(run_id, "CLARIFICATION"), "ANSWER", "подтверждено")
        self.gate(run_id, "HUMAN_INPUT")
        ai1, followup = self.inspect(run_id)["attempts"]
        self.assertEqual("AI_FOLLOWUP", followup["position"])
        self.assertEqual(ai1["tick_id"], followup["tick_id"])
        self.assertNotEqual(ai1["session_id"], followup["session_id"])
        folder = self.root / "workers" / FIRST / "agent-home" / run_id / "1"
        def process_for(attempt, position):
            return next(event["pid"] for event in map(json.loads,
                (folder / (attempt["session_id"] + ".jsonl")).read_text().splitlines())
                if event["event"] == "completed" and event["detail"] == position)
        self.assertEqual(process_for(ai1, "AI1"), process_for(followup, "AI_FOLLOWUP"))
        self.stop(run_id)
        self.run_view(run_id, "CANCELLED")

    def test_11_restart_between_ai_nodes_preserves_next_position(self):
        self.barrier("BETWEEN_AI_NODES", "POST")
        run_id = self.create(flow=FOLLOWUP_FLOW)["run_id"]
        self.decide(self.gate(run_id, "CLARIFICATION"), "ANSWER", "продолжить")
        self.reached("BETWEEN_AI_NODES")
        first_attempt = self.inspect(run_id)["attempts"][0]
        self.assertEqual("COMPLETED", first_attempt["status"])
        self.restart()
        crashed = self.run_view(run_id, "CRASHED")
        self.assertEqual(("AI_FOLLOWUP", FOLLOWUP_FLOW), (crashed["current_node_id"], crashed["flow_canonical_name"]))
        self.ok(self.ingress("POST", f"/api/runs/{run_id}/recover"))
        self.gate(run_id, "HUMAN_INPUT")
        self.assertEqual(["AI1", "AI_FOLLOWUP"], [attempt["position"] for attempt in self.inspect(run_id)["attempts"]])
        self.stop(run_id)
        self.run_view(run_id, "CANCELLED")

    def test_12_placement_trace_explains_shorter_queue(self):
        self.barrier("AFTER_FIRST_CHECKOUT", "POST")
        first = self.create(feature="Занять очередь первого воркера")
        self.assertEqual(FIRST, self.inspect(first["run_id"])["run"][0]["worker_id"])
        self.reached("AFTER_FIRST_CHECKOUT")
        second = self.create(feature="Проверить выбор по длине очереди")
        owner = self.inspect(second["run_id"])["run"][0]["worker_id"]
        self.assertEqual(SECOND, owner)
        events = self.ok(self.call(f"/lab/runs/{second['run_id']}/trace"))
        choice = json.loads(next(row["detail"] for row in events if row["event"] == "WORKER_POOL_EVALUATED"))
        self.assertEqual(owner, choice["owner"])
        pool = {candidate["workerId"]: candidate for candidate in choice["candidates"]}
        self.assertEqual(1, pool[FIRST]["queued"])
        self.assertEqual(0, pool[SECOND]["queued"])
        self.assertIsNone(pool[FIRST]["exclusion"])
        self.assertIsNone(pool[SECOND]["exclusion"])
        for run_id in (first["run_id"], second["run_id"]):
            self.stop(run_id)
            self.run_view(run_id, "CANCELLED")

    def test_13_serial_project_waits_without_checkout_and_admits_in_order(self):
        first = self.create(project=SERIAL_PROJECT, feature="Занять проект")
        self.gate(first["run_id"], "CLARIFICATION")
        key = str(uuid.uuid4())
        second = self.create(project=SERIAL_PROJECT, feature="Первый в очереди", key=key, worker=FIRST)
        third = self.create(project=SERIAL_PROJECT, feature="Второй в очереди")
        cancelled = self.create(project=SERIAL_PROJECT, feature="Отменить в очереди")
        other = self.create(feature="Другой проект")
        self.gate(other["run_id"], "CLARIFICATION")

        for waiting in (second, third, cancelled):
            run_id = waiting["run_id"]
            self.assertEqual("waiting_project", waiting["status"])
            self.run_view(run_id, "WAITING_PROJECT")
            observed = self.inspect(run_id)
            self.assertEqual((None, 0), (observed["run"][0]["worker_id"], observed["run"][0]["assignment_version"]))
            trace = self.ok(self.call(f"/lab/runs/{run_id}/trace"))
            self.assertEqual(["CREATE_REQUEST_RECEIVED", "CREATE_RUN_COMMAND_VALIDATED", "WAITING_PROJECT"],
                             [row["event"] for row in trace])
            self.assertEqual({("app", "refs/heads/main", None), ("lib", "refs/heads/main", None)},
                             {(row["alias"], row["source_ref"], row["base_sha"]) for row in observed["repositories"]})
            self.assertEqual([], list(self.root.glob(f"workers/*/*/workspace/{run_id}")))
        self.assertEqual(second, self.create(project=SERIAL_PROJECT, feature="Первый в очереди", key=key))
        self.ok(self.ingress("POST", f"/api/runs/{second['run_id']}/wake"), 202)
        self.assertEqual("cancelled", self.stop(cancelled["run_id"])["status"])

        # Move main while Run is still waiting. Checkout must use the new HEAD.
        bare = str(self.root / "fixtures/app.git")
        checkout = str(self.directory / "advance-app-main")
        run("git", "clone", bare, checkout)
        run("git", "-C", checkout, "-c", "user.name=Worker Lab", "-c", "user.email=lab@example.invalid",
            "commit", "--allow-empty", "-m", "Advance main while Run waits")
        base_sha = run("git", "-C", checkout, "rev-parse", "HEAD")
        run("git", "-C", checkout, "push", "origin", "HEAD:refs/heads/main")

        self.stop(first["run_id"])
        self.run_view(first["run_id"], "CANCELLED")
        self.gate(second["run_id"], "CLARIFICATION")
        observed = self.inspect(second["run_id"])
        trace = self.ok(self.call(f"/lab/runs/{second['run_id']}/trace"))
        self.assertEqual(["CREATE_REQUEST_RECEIVED", "CREATE_RUN_COMMAND_VALIDATED", "WAITING_PROJECT",
                          "WORKER_POOL_EVALUATED", "PROJECT_ADMITTED"], [row["event"] for row in trace[:5]])
        self.assertEqual(1, observed["run"][0]["assignment_version"])
        self.assertEqual(base_sha, next(row["base_sha"] for row in observed["repositories"] if row["alias"] == "app"))
        self.run_view(third["run_id"], "WAITING_PROJECT")

        self.stop(second["run_id"])
        self.gate(third["run_id"], "CLARIFICATION")
        for run_id in (third["run_id"], other["run_id"]):
            self.stop(run_id)
            self.run_view(run_id, "CANCELLED")

    def test_14_ingress_with_unavailable_local_worker_assigns_remote_owner(self):
        ingress = self.ok(self.ingress("GET", "/api/worker", worker=FIRST))
        # Replace the worker registration while the HTTP endpoint of the old JVM remains reachable.
        run(os.environ["LAB_TEST_JAVA"], "-cp", os.environ["LAB_TEST_PG_DRIVER"],
            str(ROOT / "lab-control/src/integration/LabWorkerAvailabilityFixture.java"), FIRST, env=self.env)
        try:
            until(lambda: self.ingress("GET", "/api/worker", worker=FIRST)[0] == 503)
            created = self.create(worker=FIRST, feature="Запрос на pod с недоступным локальным воркером")
            run_id = created["run_id"]
            self.assertEqual(SECOND, self.inspect(run_id)["run"][0]["worker_id"])
            trace = self.ok(self.call(f"/lab/runs/{run_id}/trace"))
            self.assertEqual(FIRST, trace[0]["worker_id"])
            self.assertEqual(ingress["incarnation"], trace[0]["incarnation_id"])
            selection = json.loads(next(row["detail"] for row in trace if row["event"] == "WORKER_POOL_EVALUATED"))
            candidates = {row["workerId"]: row for row in selection["candidates"]}
            self.assertEqual("STARTING", candidates[FIRST]["status"])
            self.assertEqual("STATUS", candidates[FIRST]["exclusion"])
            self.assertIsNone(candidates[SECOND]["exclusion"])

            clarification = self.gate(run_id, "CLARIFICATION")
            self.decide(clarification, "ANSWER", "Ответ через тот же pod", worker=FIRST)
            self.gate(run_id, "HUMAN_INPUT")
            self.ok(self.ingress("POST", f"/api/runs/{run_id}/cancel", worker=FIRST))
            self.run_view(run_id, "CANCELLED")
        finally:
            self.ok(self.call("/lab/nodes/restart", {"worker": FIRST, "crash": True}))
            until(lambda: self.ingress("GET", "/api/worker", worker=FIRST)[0] == 200, seconds=40)

    def test_15_response_contracts_and_error_routes(self):
        missing = str(uuid.uuid4())
        failure = self.ok(self.ingress("GET", "/api/runs/" + missing), 404)
        self.assertEqual("error", failure["status"])
        self.assertEqual({"code": "not_found", "message": "Run not found"}, failure["error"])
        self.assertIn("timestamp", failure["meta"])
        self.ok(self.ingress("GET", f"/api/runtime/gates/{missing}/review-comments"), 404)
        self.ok(self.call("/lab/request", {"worker": FIRST, "path": "/invalid", "method": "GET"}), 400)

        key = str(uuid.uuid4())
        invalid = {"project_id": PROJECT, "feature_request": " ", "ai_session_mode": "shared_run_session"}
        self.assertEqual("validation_error", self.ok(self.ingress("POST", "/api/runs", invalid, key=key), 400)["error"]["code"])
        project_path = f"/api/projects/{PROJECT}/runs"
        create_body = {"feature_request": "lab API contract", "ai_session_mode": "shared_run_session",
                       "publish_mode": "branch", "gate_mode": "require_all_gates", "debug_mode": False}
        self.ok(self.ingress("POST", project_path, create_body), 400)
        created = self.ok(self.ingress("POST", project_path, create_body, key=key), 201)
        self.assertEqual({"run_id", "status", "ai_session_mode",
                          "flow_canonical_name", "run_session_id", "resource_version", "warnings", "model_resolution"},
                         set(created))
        self.assertEqual(created, self.ok(self.ingress("POST", project_path, create_body, key=key, worker=FIRST), 201))
        run_id = created["run_id"]
        gate = self.gate(run_id, "CLARIFICATION")
        run_view = self.ok(self.ingress("GET", "/api/runs/" + run_id))
        self.assertEqual(run_id, run_view["run_id"])
        self.assertEqual(PROJECT, run_view["project_id"])
        self.assertEqual("integration", run_view["created_by"])
        self.assertEqual(("AI1", FLOW), (run_view["current_node_id"], run_view["flow_canonical_name"]))
        self.assertFalse({"worker_id", "assignment_version", "position", "manifest", "attempt_id",
                          "continuation_id", "context", "retry_of"} & run_view.keys())
        self.assertGreater(run_view["resource_version"], created["resource_version"])
        rows = self.ok(self.ingress("GET", "/api/runs", query={
            "project_id": PROJECT, "search": "lab API contract", "created_by": "integration", "size": "1"}))
        self.assertEqual([run_id], [row["run_id"] for row in rows])
        self.assertEqual([], self.ok(self.ingress("GET", "/api/runs", query={"search": "lab API contract", "page": "1"})))
        self.assertEqual([gate], self.ok(self.ingress("GET", f"/api/runs/{run_id}/gates")))
        stale = dict(gate, resource_version=gate["resource_version"] + 1)
        self.decide(stale, "ANSWER", "stale", expected=409)
        self.assertEqual(gate, self.ok(self.ingress("GET", f"/api/runs/{run_id}/gates/current")))

        assignment = self.inspect(run_id)["run"][0]
        workspace = (self.root / "workers" / assignment["worker_id"] / "workspace" / run_id
                     / f"assign-{assignment['assignment_version']}")
        (workspace / "oversized.txt").write_bytes(b"x" * (1024 * 1024 + 1))
        self.ok(self.ingress("GET", f"/api/runs/{run_id}/file", file="oversized.txt"), 413)
        invalid_path = self.ok(self.ingress("GET", f"/api/runs/{run_id}/file",
                                           worker=assignment["worker_id"], file="invalid\0path"), 400)
        self.assertEqual("Invalid file path", invalid_path["error"]["message"])
        binary = b"\x00\xff"
        (workspace / "sample.bin").write_bytes(binary)
        preview = self.ok(self.ingress("GET", f"/api/runs/{run_id}/file", file="sample.bin"))
        self.assertEqual({"run_id", "path", "content", "size_bytes", "is_binary", "too_large", "language", "hash"},
                         set(preview))
        self.assertTrue(preview["is_binary"])
        self.assertIsNone(preview["content"])
        self.assertEqual(binary, self.ok(self.ingress("GET", f"/api/runs/{run_id}/file/raw", file="sample.bin")))
        self.assertEqual(gate, self.ok(self.ingress("GET", f"/api/runs/{run_id}/gates/current")))
        submitted = self.decide(gate, "ANSWER", "valid")
        self.assertEqual({"gate_id", "status", "resource_version", "next_run_status", "transition", "completion_mode"}, set(submitted))
        self.assertEqual(("submitted", "queued", "on_submit"),
                         (submitted["status"], submitted["next_run_status"], submitted["transition"]))
        self.gate(run_id, "HUMAN_INPUT")
        stopped = self.stop(run_id)
        self.assertEqual((run_id, "stopping"), (stopped["run_id"], stopped["status"]))
        self.run_view(run_id, "CANCELLED")
        self.assertIsNone(self.ok(self.ingress("GET", f"/api/runs/{run_id}/gates/current")))
        events = self.inspect(run_id)["events"]
        self.assertTrue(any(event["event"] == "STOPPING" and event["detail"] == "integration" for event in events))
        accepted = next(event for event in events if event["event"] == "GATE_ACCEPTED")
        self.assertEqual(gate["gate_id"] + " ANSWER integration", accepted["detail"])

    def test_16_review_disagreement_requires_fresh_assignee_decision(self):
        run_id = self.create()["run_id"]
        self.decide(self.gate(run_id, "CLARIFICATION"), "ANSWER", "продолжай")
        self.decide(self.gate(run_id, "HUMAN_INPUT"), "SUBMIT_INPUT", "ввод")
        gate = self.gate(run_id, "HUMAN_APPROVAL")
        path = f"/api/runtime/gates/{gate['gate_id']}"
        review = self.ok(self.ingress("POST", path + "/start-review", {
            "expected_gate_version": gate["resource_version"], "initial_verdict": "REWORK",
            "rework": {"instruction": "уточнить результат", "keep_changes": True, "session_policy": "resume_previous_session"},
            "client_request_id": str(uuid.uuid4()),
        }))
        for role in ("QA", "PRODUCT_OWNER"):
            review = self.ok(self.ingress("POST", path + "/review-decision", {
                "expected_cycle_version": review["cycle"]["version"], "reviewer_role": role, "verdict": "APPROVE",
                "client_request_id": str(uuid.uuid4()),
            }))
        self.assertEqual("RETURNED_TO_ASSIGNEE", review["cycle"]["status"])
        self.assertEqual("AWAITING_FINAL_ASSIGNEE_DECISION", review["phase"])
        self.decide(gate, "APPROVE", expected=409)
        final_gate = self.gate(run_id, "HUMAN_APPROVAL")
        self.assertEqual("awaiting_final_assignee_decision", final_gate["status"])
        approve_key = str(uuid.uuid4())
        approved = self.decide(final_gate, "APPROVE", key=approve_key)
        self.assertEqual(approved, self.decide(final_gate, "APPROVE", key=approve_key, worker=FIRST))
        self.run_view(run_id, "COMPLETED")

    def test_17_retry_failed_node_and_retry_publication_are_separate(self):
        created = self.create()
        run_id = created["run_id"]
        self.decide(self.gate(run_id, "CLARIFICATION"), "ANSWER", "продолжай")
        self.decide(self.gate(run_id, "HUMAN_INPUT"), "SUBMIT_INPUT", "ввод")
        approval = self.gate(run_id, "HUMAN_APPROVAL")
        assignment = self.inspect(run_id)["run"][0]
        workspace = (self.root / "workers" / assignment["worker_id"] / "workspace" / run_id
                     / f"assign-{assignment['assignment_version']}")
        result = workspace / "app/src/result.txt"
        valid_result = result.read_bytes()
        result.write_text("invalid digest")
        self.decide(approval, "APPROVE")
        self.run_view(run_id, "FAILED")
        failed_attempt = self.inspect(run_id)["attempts"][-1]["id"]
        path = f"/api/runs/{run_id}"
        self.ok(self.ingress("POST", path + "/recover"), 409)
        result.write_bytes(valid_result)
        hook = self.root / "fixtures/app.git/hooks/pre-receive"
        hook.write_text("#!/bin/sh\nexit 1\n")
        hook.chmod(0o700)
        try:
            queued = self.ok(self.ingress("POST", path + "/retry"))
            self.assertEqual("queued", queued["status"])
            self.run_view(run_id, "PUBLISH_FAILED")
            self.ok(self.ingress("POST", path + "/retry"), 409)
        finally:
            hook.unlink()
        publishing = self.ok(self.ingress("POST", path + "/publish/retry"))
        self.assertEqual("waiting_publish", publishing["status"])
        self.run_view(run_id, "COMPLETED")
        self.assertEqual(failed_attempt, self.inspect(run_id)["attempts"][-1]["retry_of"])

    def tearDown(self):
        result = self._outcome.result
        self.__class__.failures = result.failures + result.errors
        for worker in [FIRST, SECOND]:
            for point in ["AFTER_FIRST_CHECKOUT", "AFTER_SESSION", "BEFORE_PROCESS_EXIT", "BEFORE_GATE_APPLY",
                          "AFTER_GIT_PUSH", "BEFORE_WORKSPACE_COMMIT", "BEFORE_HEARTBEAT", "AFTER_AGENT_WRITE",
                          "BEFORE_WAKE_DELIVERY", "AFTER_GATE_WRITE", "BETWEEN_AI_NODES"]:
                self.ingress("DELETE", "/internal/lab/barriers/" + point, worker=worker)


if __name__ == "__main__":
    unittest.main(verbosity=2, failfast=True)
