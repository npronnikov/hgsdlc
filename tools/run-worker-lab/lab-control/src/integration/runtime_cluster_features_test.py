"""Accepted cluster service contracts, using real worker APIs and disposable PostgreSQL."""

import concurrent.futures
import contextlib
from datetime import datetime, timedelta, timezone
import json
import tempfile
import time
import urllib.error
import urllib.request
import unittest
import uuid
from pathlib import Path

from runtime_cluster_test import Api, FIRST, SECOND, Panel, PanelTestCase, command, until


class ClusterServicesTest(PanelTestCase):
    @classmethod
    def setUpClass(cls):
        cls.resources = contextlib.ExitStack()
        cls.addClassCleanup(cls.resources.close)
        folder = cls.resources.enter_context(tempfile.TemporaryDirectory(prefix="worker-services-", dir="/tmp"))
        cls.root = Path(folder).resolve()
        cls.panel = Panel(cls.resources, cls.root)

    def direct(self, worker, username="admin", password="admin"):
        registry = self.panel.api.get("/lab/nodes")["registry"]
        endpoint = next(row["endpoint"] for row in registry if row["worker_id"] == worker)
        api = Api(endpoint)
        api.token = api.post("/api/auth/login", {"username": username, "password": password})["token"]
        return api

    def traced(self, api, method, path, body=None):
        request = urllib.request.Request(api.address + path, method=method,
            headers={"Authorization": "Bearer " + api.token, "X-Lab-Request-Id": str(uuid.uuid4()),
                     "Content-Type": "application/json"}, data=None if body is None else json.dumps(body).encode())
        try:
            response = api.opener.open(request, timeout=30)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            raw = response.read()
            result = json.loads(raw) if raw else None
            return response.status, response.headers.get("X-Lab-Executed-By"), result

    def review(self, verdict="APPROVE"):
        panel = self.panel
        name = "queued-review-" + uuid.uuid4().hex[:8]
        yaml = panel.yaml.replace("run-worker-lab-runtime", name).replace(
            "    review_artifacts: []", "    review_artifacts: []\n    reviewers: [QA]")
        run = panel.create(flow=panel.import_flow(name, yaml))["run_id"]
        panel.answer(panel.gate(run, "ai_clarification"))
        panel.expect(panel.upload(panel.gate(run, "human_input")), 202)
        gate = panel.gate(run, "human_approval")
        owner = panel.observe(run)["runs"][0]["worker_id"]
        ingress = SECOND if owner == FIRST else FIRST
        api = self.direct(ingress)
        team = panel.db.rows("worker_cluster", f"SELECT team_id FROM projects WHERE id='{panel.project}'")[0]["team_id"]
        username, password = "qa_" + uuid.uuid4().hex[:8], uuid.uuid4().hex
        created = api.request("POST", "/api/admin/users", {"username": username, "password": password,
            "display_name": "Queue reviewer", "team_role": "QA", "team_id": team})
        self.assertIn(created[0], (200, 201), created)
        reviewer = self.direct(ingress, username, password)
        path = f"/api/runtime/gates/{gate['gate_id']}"
        key = str(uuid.uuid4())
        start = {"expected_gate_version": gate["resource_version"], "initial_verdict": verdict,
                 "client_request_id": key}
        if verdict == "REWORK":
            start["rework"] = {"instruction": "Set the second line to revision=2.",
                               "keep_changes": True, "session_policy": "new_session"}
        panel.expect(api.request("POST", path + "/start-review", start, key), 200)
        cycle, = panel.db.rows("worker_cluster", f"SELECT id,resource_version FROM gate_review_cycles WHERE gate_id='{gate['gate_id']}'")
        key = str(uuid.uuid4())
        vote = {"expected_cycle_version": cycle["resource_version"], "reviewer_role": "QA", "verdict": verdict,
                "comment": "Apply the accepted review", "client_request_id": key}
        return run, gate, cycle, owner, reviewer, path, key, vote

    def command_flow(self):
        name = "service-command-" + uuid.uuid4().hex[:8]
        return self.panel.import_flow(name, f'''id: {name}
version: "1.0"
canonical_name: {name}@1.0
title: Service command
start_node_id: command
failure_node_id: terminal
multirepository: true
nodes:
  - id: command
    title: Command
    type: command
    routing_type: static
    execution_context: []
    idempotent: true
    instruction: echo service
    produced_artifacts: []
    expected_mutations: []
    on_success:
      transition: terminal
  - id: terminal
    title: Complete
    type: terminal
    execution_context: []
    produced_artifacts: []
    expected_mutations: []
''')

    def test_01_review_vote_and_queue_commit_together(self):
        panel = self.panel
        run, gate, cycle, owner, reviewer, path, key, vote = self.review()
        panel.arm("BEFORE_GATE_APPLY", owner)
        try:
            panel.expect(reviewer.request("POST", path + "/review-decision", vote, key), 200)
            observed = panel.observe(run)
            row, = observed["runs"]
            self.assertEqual(("QUEUED", gate["gate_id"]), (row["status"], row["pending_gate_id"]))
            request, = [r for r in observed["run_gate_request"] if r["action"] == "REVIEW_OUTCOME"]
            self.assertEqual(("REVIEW_OUTCOME", "ACCEPTED"), (request["action"], request["state"]))
            versions, = panel.db.rows("worker_cluster", f"""
                SELECT r.xmin::text run_tx, c.xmin::text cycle_tx, q.xmin::text command_tx, c.status
                FROM runs r JOIN gate_review_cycles c ON c.gate_id='{gate['gate_id']}'
                JOIN run_gate_request q ON q.run_id=r.id AND q.action='REVIEW_OUTCOME' WHERE r.id='{run}'
                """)
            self.assertEqual("COMPLETED_UNANIMOUS", versions["status"])
            self.assertEqual(versions["run_tx"], versions["cycle_tx"])
            self.assertEqual(versions["run_tx"], versions["command_tx"])
            self.assertEqual(run, panel.reached("BEFORE_GATE_APPLY", owner)["run_id"])
            panel.expect(reviewer.request("POST", path + "/review-decision", vote, key), 200)
            self.assertEqual("1", panel.db.sql("worker_cluster", f"SELECT count(*) FROM run_gate_request WHERE run_id='{run}' AND action='REVIEW_OUTCOME'"))
            panel.restart(owner)
            panel.state(run, "completed")
            request, = [r for r in panel.observe(run)["run_gate_request"] if r["action"] == "REVIEW_OUTCOME"]
            self.assertEqual("APPLIED", request["state"])
            self.assertEqual("1", panel.db.sql("worker_cluster", f"SELECT count(*) FROM node_executions WHERE run_id='{run}' AND node_id='verify-a'"))
        finally:
            panel.release("BEFORE_GATE_APPLY", owner)

    def test_02_merge_poll_only_selects_owned_runs(self):
        panel = self.panel
        flow = self.command_flow()
        panel.arm("BEFORE_READY", FIRST)
        try:
            first = panel.create(flow=flow)["run_id"]
            panel.reached("BEFORE_READY", FIRST)
            second = panel.create(flow=flow)["run_id"]
            self.assertEqual(SECOND, panel.observe(second)["runs"][0]["worker_id"])
        finally:
            panel.release("BEFORE_READY", FIRST)
        for run in (first, second):
            panel.state(run, "completed")
        panel.db.sql("worker_cluster", f"UPDATE runs SET status='AWAITING_MERGE' WHERE id IN ('{first}','{second}')")
        for worker in (FIRST, SECOND):
            panel.expect(panel.ingress("POST", "/api/lab/internal/merge-poll", worker=worker), 200)
        for run, owner in [(first, FIRST), (second, SECOND)]:
            events = panel.api.get(f"/lab/runs/{run}/trace")
            selected = [e for e in events if e["event"] == "merge_poll_started"]
            self.assertTrue(selected)
            self.assertEqual({owner}, {e["worker_id"] for e in selected})
            self.assertEqual("AWAITING_MERGE", panel.observe(run)["runs"][0]["status"])

    def test_03_review_is_queued_offline_and_stop_waits_for_owner(self):
        panel = self.panel
        run, gate, cycle, owner, reviewer, path, key, vote = self.review("REWORK")
        panel.api.post("/lab/nodes/stop", {"worker": owner, "crash": True})
        try:
            panel.expect(reviewer.request("POST", path + "/review-decision", vote, key), 200)
            row, = panel.observe(run)["runs"]
            self.assertEqual(("QUEUED", owner, gate["gate_id"]), (row["status"], row["worker_id"], row["pending_gate_id"]))
            panel.expect(panel.ingress("POST", f"/api/runs/{run}/cancel", worker=SECOND if owner == FIRST else FIRST), 202)
            self.assertEqual("STOPPING", panel.observe(run)["runs"][0]["status"])
        finally:
            panel.api.post("/lab/nodes/start", {"worker": owner})
            panel.wait_worker(owner)
        panel.state(run, "cancelled")
        self.assertEqual("1", panel.db.sql("worker_cluster", f"SELECT count(*) FROM node_executions WHERE run_id='{run}' AND node_id='ai2'"))

    def settings_state(self, worker):
        return self.panel.expect(self.panel.ingress("GET", "/api/lab/internal/settings/state", worker=worker), 200)

    def test_04_settings_heartbeat_recovers_missed_notification(self):
        panel = self.panel
        api = self.direct(FIRST)
        before = self.settings_state(SECOND)
        panel.arm("SETTINGS_NOTIFY", FIRST)
        panel.arm("HEARTBEAT", SECOND)
        try:
            panel.expect(api.request("PUT", "/api/settings/runtime", {"acp_max_live_processes": 14}), 200)
            wanted = int(panel.db.sql("worker_cluster", "SELECT revision FROM lab_settings_revision WHERE id=true"))
            self.assertEqual(before["settings_revision"] + 1, wanted)
            self.assertEqual(before["applied_revision"], self.settings_state(SECOND)["applied_revision"])
            panel.release("HEARTBEAT", SECOND)
            until(lambda: self.settings_state(SECOND)["applied_revision"] == wanted, 15)
            current = self.settings_state(SECOND)
            self.assertEqual(18, current["executor_core"])
            reads = current["full_snapshot_reads"]
            time.sleep(.9)
            self.assertEqual(reads, self.settings_state(SECOND)["full_snapshot_reads"])
            panel.expect(panel.ingress("POST", "/api/lab/internal/settings/apply", {"revision": wanted - 1}, worker=SECOND), 200)
            self.assertEqual((wanted, 18), tuple(self.settings_state(SECOND)[k] for k in ("applied_revision", "executor_core")))
        finally:
            panel.release("HEARTBEAT", SECOND)
            panel.release("SETTINGS_NOTIFY", FIRST)

    def test_05_settings_apply_uses_one_snapshot_and_never_reverts(self):
        panel = self.panel
        api = self.direct(FIRST)
        panel.arm("SETTINGS_APPLY", SECOND)
        panel.arm("SETTINGS_APPLIED", SECOND)
        try:
            panel.expect(api.request("PUT", "/api/settings/runtime", {"acp_max_live_processes": 10}), 200)
            panel.reached("SETTINGS_APPLY", SECOND)
            first = int(panel.db.sql("worker_cluster", "SELECT revision FROM lab_settings_revision WHERE id=true"))
            panel.expect(api.request("PUT", "/api/settings/runtime", {"acp_max_live_processes": 12}), 200)
            wanted = int(panel.db.sql("worker_cluster", "SELECT revision FROM lab_settings_revision WHERE id=true"))
            self.assertEqual(first + 1, wanted)
            panel.release("SETTINGS_APPLY", SECOND)
            panel.reached("SETTINGS_APPLIED", SECOND)
            current = self.settings_state(SECOND)
            self.assertEqual(14, current["executor_core"], "Snapshot applied mixed values from a newer save")
            self.assertLess(current["applied_revision"], first)
            panel.release("SETTINGS_APPLIED", SECOND)
            until(lambda: self.settings_state(SECOND)["applied_revision"] == wanted, 15)
            panel.expect(panel.ingress("POST", "/api/lab/internal/settings/apply", {"revision": first}, worker=SECOND), 200)
            self.assertEqual(16, self.settings_state(SECOND)["executor_core"])
            panel.restart(SECOND)
            state = self.settings_state(SECOND)
            self.assertEqual((wanted, 16), (state["applied_revision"], state["executor_core"]))
        finally:
            panel.release("SETTINGS_APPLY", SECOND)
            panel.release("SETTINGS_APPLIED", SECOND)

    def test_06_review_disagreement_keeps_waiting_for_assignee(self):
        panel = self.panel
        run, gate, cycle, owner, reviewer, path, key, vote = self.review()
        vote["verdict"] = "REWORK"
        panel.expect(reviewer.request("POST", path + "/review-decision", vote, key), 200)
        self.assertEqual("RETURNED_TO_ASSIGNEE", panel.db.rows("worker_cluster",
            f"SELECT status FROM gate_review_cycles WHERE id='{cycle['id']}'")[0]["status"])
        row = panel.observe(run)["runs"][0]
        self.assertEqual(("WAITING_GATE", None), (row["status"], row["pending_gate_id"]))
        self.assertEqual("0", panel.db.sql("worker_cluster", f"SELECT count(*) FROM run_gate_request WHERE run_id='{run}' AND action='REVIEW_OUTCOME'"))
        panel.expect(panel.ingress("POST", f"/api/runs/{run}/cancel"), 202)
        panel.state(run, "cancelled")

    def test_07_conversation_keeps_one_worker_across_ingress_and_restart(self):
        panel = self.panel
        ingress = self.direct(SECOND)
        conversation = panel.expect(ingress.request("POST", "/api/assistant/conversations", {}), 200)
        cid = conversation["id"]
        path = f"/api/assistant/conversations/{cid}/chat"
        with concurrent.futures.ThreadPoolExecutor() as threads:
            access = list(threads.map(lambda api: self.traced(api, "GET", path + "/models"),
                                      [ingress, self.direct(FIRST)]))
        self.assertEqual([200, 200], [reply[0] for reply in access], access)
        self.assertEqual(1, len({reply[1] for reply in access}))
        code, executed, body = self.traced(ingress, "POST", path, {"message": "LAB_ACTION=assistant_probe", "entity_ids": []})
        self.assertEqual(200, code, body)
        owner = panel.db.rows("worker_cluster", f"SELECT worker_id FROM lab_assistant_assignment WHERE conversation_id='{cid}'")[0]["worker_id"]
        self.assertEqual(owner, executed)
        other = self.direct(SECOND if owner == FIRST else FIRST)
        code, executed, body = self.traced(other, "POST", path, {"message": "LAB_ACTION=assistant_probe", "entity_ids": []})
        self.assertEqual((200, owner), (code, executed), body)
        self.assertEqual("1", panel.db.sql("worker_cluster", f"SELECT count(*) FROM lab_assistant_assignment WHERE conversation_id='{cid}'"))
        panel.api.post("/lab/nodes/stop", {"worker": owner, "crash": True})
        try:
            code, _, body = self.traced(other, "POST", path, {"message": "LAB_ACTION=assistant_probe", "entity_ids": []})
            self.assertEqual(503, code, body)
            self.assertEqual(owner, panel.db.rows("worker_cluster", f"SELECT worker_id FROM lab_assistant_assignment WHERE conversation_id='{cid}'")[0]["worker_id"])
        finally:
            panel.api.post("/lab/nodes/start", {"worker": owner})
            panel.wait_worker(owner)
        code, executed, body = self.traced(other, "POST", path, {"message": "LAB_ACTION=assistant_probe", "entity_ids": []})
        self.assertEqual((200, owner), (code, executed), body)
        self.assertEqual(204, self.traced(other, "DELETE", f"/api/assistant/conversations/{cid}")[0])

    def test_08_catalog_repair_uses_the_fixed_owners_mirror(self):
        panel = self.panel
        owner = panel.db.rows("worker_cluster", "SELECT worker_id FROM lab_cluster_role WHERE role_key='catalog'")[0]["worker_id"]
        other_worker = SECOND if owner == FIRST else FIRST
        api = self.direct(other_worker)
        work, origin = self.root / "catalog-source", self.root / "catalog.git"
        command("git", "init", "-b", "main", str(work))
        (work / "README.md").write_text("A catalogue owned by one worker\n")
        command("git", "-C", str(work), "add", "README.md")
        command("git", "-C", str(work), "-c", "user.name=Lab", "-c", "user.email=lab@example.invalid", "commit", "-m", "catalog")
        command("git", "clone", "--bare", str(work), str(origin))
        panel.expect(api.request("PUT", "/api/settings/catalog", {"catalog_repo_url": origin.as_uri(),
                     "catalog_default_branch": "main"}), 200)
        code, executed, body = self.traced(api, "PUT", "/api/settings/catalog/repair", {"mode": "pull_remote"})
        self.assertEqual((200, owner), (code, executed), body)
        roots = {r["worker_id"]: Path(r["workspace_root"]) for r in panel.api.get("/lab/nodes")["registry"]}
        self.assertTrue(list((roots[owner] / ".catalog-repo").glob("*/README.md")))
        self.assertFalse((roots[other_worker] / ".catalog-repo").exists())
        panel.api.post("/lab/nodes/stop", {"worker": owner, "crash": True})
        try:
            self.assertEqual(503, self.traced(api, "PUT", "/api/settings/catalog/repair", {"mode": "pull_remote"})[0])
            self.assertEqual(200, self.traced(api, "GET", "/api/flows")[0])
        finally:
            panel.api.post("/lab/nodes/start", {"worker": owner})
            panel.wait_worker(owner)
        self.assertEqual(owner, panel.db.rows("worker_cluster", "SELECT worker_id FROM lab_cluster_role WHERE role_key='catalog'")[0]["worker_id"])

    def test_09_observability_is_addressed_and_history_is_worker_scoped(self):
        panel = self.panel
        ingress = self.direct(SECOND)
        markers = {}
        for node in panel.api.get("/lab/nodes")["registry"]:
            worker = node["worker_id"]
            marker = "worker-specific-log-" + uuid.uuid4().hex
            markers[worker] = marker
            log = Path(node["workspace_root"]).parent / "app.log"
            with log.open("a") as output: output.write(marker + "\n")
        for worker in (FIRST, SECOND):
            code, executed, body = self.traced(ingress, "GET", "/api/runtime/server-state/live?worker_id=" + worker)
            live = panel.expect((code, body), 200)
            self.assertEqual((worker, worker), (live["worker_id"], executed))
            self.assertIn(worker, live["workspace_root"])
            code, executed, body = self.traced(ingress, "GET", "/api/runtime/server-state/log?worker_id=" + worker)
            data = panel.expect((code, body), 200)
            self.assertEqual(worker, data["worker_id"])
            self.assertIn(markers[worker], data["content"])
            self.assertNotIn(markers[SECOND if worker == FIRST else FIRST], data["content"])
        # Deterministic known values make a mixed series observable without relying on host CPU load.
        for index, worker in enumerate((FIRST, SECOND)):
            panel.db.sql("worker_cluster", f"""
                INSERT INTO server_metric_samples(id,captured_at,cpu_percent,mem_used_bytes,mem_total_bytes,worker_id,incarnation_id)
                VALUES('{uuid.uuid4()}',clock_timestamp(),{11+index},1,2,'{worker}',gen_random_uuid())
                """)
        now = datetime.now(timezone.utc)
        path = "/api/runtime/server-state/metrics?from=" + urllib.parse.quote((now-timedelta(hours=1)).isoformat())
        path += "&to=" + urllib.parse.quote((now+timedelta(minutes=1)).isoformat())
        for worker in (FIRST, SECOND):
            code, executed, body = self.traced(ingress, "GET", path + "&worker_id=" + worker)
            data = panel.expect((code, body), 200)
            self.assertTrue(data["samples"])
            self.assertEqual({worker}, {sample["worker_id"] for sample in data["samples"]})
            self.assertEqual(worker, executed)

    def test_10_benchmark_checks_candidate_and_logs_follow_baseline_owner(self):
        panel = self.panel
        flow = self.command_flow()
        run = panel.create(flow=flow)["run_id"]
        panel.state(run, "completed")
        source = panel.observe(run)["runs"][0]
        owner = source["worker_id"]
        other = SECOND if owner == FIRST else FIRST
        api = self.direct(other)
        # A newer remote main must not replace the baseline's frozen B in the candidate.
        advanced = self.root / "benchmark-new-main"
        command("git", "clone", str(panel.origin("app")), str(advanced))
        (advanced / "after-baseline.txt").write_text("Created after the baseline completed\n")
        command("git", "-C", str(advanced), "add", "after-baseline.txt")
        command("git", "-C", str(advanced), "-c", "user.name=Lab", "-c", "user.email=lab@example.invalid", "commit", "-m", "advance main")
        command("git", "-C", str(advanced), "push", "origin", "main")
        basket = panel.expect(api.request("POST", "/api/benchmark/baskets", {
            "projectId": panel.project, "referenceFlow": flow, "repositoryAliases": ["app", "lib"]}), 201)
        code, executed, body = self.traced(api, "POST", f"/api/benchmark/baskets/{basket['id']}/cases", {"sourceRunId": run})
        basket = panel.expect((code, body), 201)
        self.assertEqual(owner, executed)
        self.assertEqual("HEALTHY", basket["cases"][0]["healthStatus"])
        path = f"/api/benchmark/baskets/{basket['id']}/cases/{run}/health"
        self.assertEqual((200, owner), self.traced(api, "GET", path)[:2])
        config = {"basketId": basket["id"], "challengerFlow": flow, "judgeModel": "lab-fixture", "language": "en"}
        definition = panel.expect(api.request("POST", "/api/benchmark/benchmarks", config, str(uuid.uuid4())), 201)
        launched = panel.expect(api.request("POST", f"/api/benchmark/benchmarks/{definition['id']}/runs", {
            "resourceVersion": definition["resourceVersion"], "basketVersion": basket["resourceVersion"]}, str(uuid.uuid4())), 201)
        benchmark = launched["id"]
        def candidate_case():
            rows = panel.db.rows("worker_cluster", f"SELECT id,candidate_run_id,worker_id,status FROM benchmark_run_cases WHERE benchmark_run_id='{benchmark}'")
            return rows[0] if rows and rows[0]["candidate_run_id"] else None
        case = until(candidate_case, 40)
        candidate = case["candidate_run_id"]
        panel.state(candidate, "completed")
        self.assertEqual(owner, panel.observe(candidate)["runs"][0]["worker_id"])
        self.assertEqual(owner, case["worker_id"])
        self.assertEqual({r["alias"]:r["base_head_sha"] for r in panel.observe(run)["run_repositories"]},
                         {r["alias"]:r["base_head_sha"] for r in panel.observe(candidate)["run_repositories"]})
        def evaluated():
            return panel.db.rows("worker_cluster", f"SELECT e.id,e.attempt_no,v.root_path FROM benchmark_evaluations e JOIN benchmark_case_evidence v ON v.run_case_id=e.run_case_id WHERE e.run_case_id='{case['id']}' AND e.status<>'RUNNING'")
        evaluation = until(evaluated, 50)[0]
        panel.db.sql("worker_cluster", f"UPDATE benchmark_run_cases SET source_run_id=NULL,candidate_run_id=NULL WHERE id='{case['id']}'")
        # The strict fixture does not produce a Judge result; evidence and filesystem logs are real.
        log = Path(evaluation["root_path"]) / "judge" / f"attempt-{evaluation['attempt_no']}.stdout.log"
        log.parent.mkdir(parents=True, exist_ok=True)
        marker = "baseline-owner-judge-log-" + uuid.uuid4().hex
        with log.open("a") as output: output.write(marker + "\n")
        route = f"/api/benchmark/runs/{benchmark}/cases/{case['id']}/evaluations/{evaluation['id']}/log"
        code, executed, body = self.traced(api, "GET", route)
        self.assertEqual((200, owner), (code, executed), body)
        self.assertIn(marker, panel.expect((code, body), 200)["content"])
        roots = {n["worker_id"]: Path(n["workspace_root"]) for n in panel.api.get("/lab/nodes")["registry"]}
        evidence = {worker: root / "benchmark-evidence" / benchmark for worker, root in roots.items()}
        evidence[other].mkdir(parents=True, exist_ok=True)
        (evidence[other] / "retained.txt").write_text("pending owner-local deletion")
        until(lambda: panel.db.sql("worker_cluster", f"SELECT status FROM benchmark_runs WHERE id='{benchmark}'") != "RUNNING", 20)
        panel.api.post("/lab/nodes/stop", {"worker": other, "crash": True})
        local = self.direct(owner)
        try:
            self.assertEqual(204, self.traced(local, "DELETE", f"/api/benchmark/runs/{benchmark}")[0])
            until(lambda: not evidence[owner].exists(), 10)
            self.assertTrue(evidence[other].exists())
            pending = panel.db.rows("worker_cluster", f"SELECT worker_id FROM lab_workspace_purge WHERE run_id='{benchmark}' AND target_kind='BENCHMARK_EVIDENCE' AND completed_at IS NULL")
            self.assertEqual([{"worker_id": other}], pending)
            self.assertTrue(Path(source["workspace_root"]).exists())
        finally:
            panel.api.post("/lab/nodes/start", {"worker": other})
            panel.wait_worker(other)
        until(lambda: not evidence[other].exists(), 10)
        self.assertTrue(Path(source["workspace_root"]).exists())
        panel.api.post("/lab/nodes/stop", {"worker": owner, "crash": True})
        try:
            self.assertEqual(503, self.traced(self.direct(other), "GET", path)[0])
        finally:
            panel.api.post("/lab/nodes/start", {"worker": owner})
            panel.wait_worker(owner)
