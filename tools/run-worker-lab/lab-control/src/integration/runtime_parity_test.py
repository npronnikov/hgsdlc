"""Regressions for owner-local I/O, native command containment and accepted rework."""

import base64
import contextlib
import concurrent.futures
import hashlib
import io
import json
import os
import shlex
import sys
import tempfile
import time
import unittest
import urllib.error
import urllib.request
import uuid
import zipfile
from pathlib import Path

from runtime_cluster_test import Api, FIRST, SECOND, Panel, PanelTestCase, until


class WorkerParityTest(PanelTestCase):
    @classmethod
    def setUpClass(cls):
        cls.resources = contextlib.ExitStack()
        cls.addClassCleanup(cls.resources.close)
        folder = cls.resources.enter_context(tempfile.TemporaryDirectory(prefix="worker-parity-", dir="/tmp"))
        cls.root = Path(folder).resolve()
        cls.panel = Panel(cls.resources, cls.root)

    def flow(self, instruction):
        name = "parity-" + uuid.uuid4().hex[:12]
        yaml = f'''id: {name}
version: "1.0"
canonical_name: {name}@1.0
title: Worker parity
start_node_id: command
failure_node_id: terminal
multirepository: true
nodes:
  - id: command
    title: Managed command
    type: command
    routing_type: static
    execution_context: []
    idempotent: true
    instruction: |
{chr(10).join('      ' + line for line in instruction.splitlines())}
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
'''
        return self.panel.import_flow(name, yaml)

    def direct(self, worker):
        row, = [r for r in self.panel.api.get("/lab/nodes")["registry"] if r["worker_id"] == worker]
        api = Api(row["endpoint"])
        api.token = api.post("/api/auth/login", {"username": "admin", "password": "admin"})["token"]
        return api

    def traced(self, api, method, path, body=None):
        request = urllib.request.Request(api.address + path, method=method,
            headers={"Authorization": "Bearer " + api.token, "X-Lab-Request-Id": str(uuid.uuid4()),
                     "Content-Type": "application/json"},
            data=None if body is None else json.dumps(body).encode())
        try:
            reply = api.opener.open(request, timeout=25)
        except urllib.error.HTTPError as error:
            reply = error
        with reply:
            data = reply.read()
            try:
                value = json.loads(data) if data else None
            except json.JSONDecodeError:
                value = data.decode()
            return reply.status, reply.headers.get("X-Lab-Executed-By"), value

    def writer(self):
        ident = uuid.uuid4().hex
        script, writes = self.root / (ident + ".py"), self.root / (ident + ".writes")
        script.write_text("import time\nfrom pathlib import Path\np=Path(" + repr(str(writes)) + ")\n"
                          "while True:\n with p.open('a') as f: f.write('tick\\n')\n time.sleep(.05)\n")
        return f"{shlex.quote(sys.executable)} {shlex.quote(str(script))}", writes

    def stable(self, writes):
        size = writes.stat().st_size if writes.exists() else 0
        time.sleep(.4)
        self.assertEqual(size, writes.stat().st_size if writes.exists() else 0, "Writer survived confirmed cleanup")

    @staticmethod
    def attachment(name, content):
        return {"name": name, "content_base64": base64.b64encode(content).decode()}

    @staticmethod
    def office_zip(entries):
        output = io.BytesIO()
        with zipfile.ZipFile(output, "w", zipfile.ZIP_DEFLATED) as archive:
            for name, value in entries.items():
                archive.writestr(name, value)
        return output.getvalue()

    def test_01_command_output_and_background_children(self):
        shell, writes = self.writer()
        run = self.panel.create(flow=self.flow(shell + " &\nprintf 'managed stdout\\n'\nprintf 'managed stderr\\n' >&2\nsleep .3"))["run_id"]
        self.panel.state(run, "completed")
        row = self.panel.observe(run)["runs"][0]
        root = Path(row["workspace_root"])
        self.assertEqual("assignment-1", root.name)
        attempt = root / ".hgsdlc/nodes/command/attempt-1"
        self.assertEqual("managed stdout\n", (attempt / "command.stdout.log").read_text())
        self.assertEqual("managed stderr\n", (attempt / "command.stderr.log").read_text())
        self.assertTrue(writes.exists())
        self.stable(writes)

    def test_02_command_cancel_and_crash_stop_writers(self):
        for crash in (False, True):
            with self.subTest(crash=crash):
                shell, writes = self.writer()
                run = self.panel.create(flow=self.flow("exec " + shell))["run_id"]
                until(lambda: writes.exists() and writes.stat().st_size > 5, 25)
                owner = self.panel.observe(run)["runs"][0]["worker_id"]
                if crash:
                    self.panel.restart(owner)
                    self.panel.state(run, "crashed")
                    self.stable(writes)
                self.panel.expect(self.panel.ingress("POST", f"/api/runs/{run}/cancel"), 202)
                self.panel.state(run, "cancelled")
                self.stable(writes)

    def test_03_crash_before_command_identity_registration(self):
        panel = self.panel
        shell, writes = self.writer()
        panel.arm("AFTER_COMMAND_SPAWN", FIRST)
        try:
            run = panel.create(flow=self.flow("exec " + shell))["run_id"]
            self.assertEqual(run, panel.reached("AFTER_COMMAND_SPAWN", FIRST)["run_id"])
            row, = [r for r in panel.api.get("/lab/nodes")["registry"] if r["worker_id"] == FIRST]
            generation = Path(row["workspace_root"]) / ".acp-groups" / row["incarnation_id"]
            self.assertTrue(list(generation.glob(run + "_*")))
            panel.restart(FIRST)
            panel.state(run, "crashed")
            self.assertFalse(generation.exists())
            self.stable(writes)
            panel.expect(panel.ingress("POST", f"/api/runs/{run}/cancel"), 202)
            panel.state(run, "cancelled")
        finally:
            panel.release("AFTER_COMMAND_SPAWN", FIRST)

    def approval(self):
        panel = self.panel
        run = panel.create()["run_id"]
        panel.answer(panel.gate(run, "ai_clarification"))
        panel.expect(panel.upload(panel.gate(run, "human_input")), 202)
        return run, panel.gate(run, "human_approval")

    def test_04_logs_gate_and_saved_assistant_route_to_owner(self):
        panel = self.panel
        run, gate = self.approval()
        state = panel.observe(run)
        owner = state["runs"][0]["worker_id"]
        ingress = self.direct(SECOND if owner == FIRST else FIRST)
        attempt = next(a for a in state["node_executions"] if a["node_id"] == "ai2")
        routes = [f"/api/runs/{run}/nodes/{attempt['id']}/log?offset=0",
                  f"/api/gates/{gate['gate_id']}/chat", f"/api/gates/{gate['gate_id']}/chat/models",
                  f"/api/runs/{run}/debug-continuation/options"]
        for path in routes:
            status, executed, body = self.traced(ingress, "GET", path)
            self.assertIn(status, (200, 409), (path, body))
            self.assertEqual(owner, executed, path)
        conversation = ingress.post("/api/assistant/conversations", {"context_key": "run:" + run})
        cid = conversation["id"]
        status, executed, body = self.traced(ingress, "GET", f"/api/assistant/conversations/{cid}/chat/models")
        self.assertEqual((200, owner), (status, executed), body)
        turn = {"message": "LAB_ACTION=assistant_probe", "entity_ids": [{"type": "RUN", "id": run}]}
        status, executed, body = self.traced(ingress, "POST", f"/api/assistant/conversations/{cid}/chat", turn)
        self.assertEqual((200, owner), (status, executed), body)
        owner_row, = [r for r in panel.api.get("/lab/nodes")["registry"] if r["worker_id"] == owner]
        owner_tmp = str(Path(owner_row["workspace_root"]).parent / "tmp")
        self.assertIn(owner_tmp, json.dumps(body))
        status, executed, body = self.traced(ingress, "POST", f"/api/assistant/conversations/{cid}/chat/stream", turn)
        self.assertEqual((200, owner), (status, executed), body)
        self.assertIn("Assistant workspace:", str(body))
        status, _, _ = self.traced(ingress, "POST", f"/api/assistant/conversations/{cid}/chat",
                                  {"message": "wrong context", "entity_ids": [{"type": "RUN", "id": str(uuid.uuid4())}]})
        self.assertEqual(409, status)
        bad = urllib.request.Request(ingress.address + f"/api/assistant/conversations/{cid}/chat", method="POST",
            headers={"Authorization": "Bearer " + ingress.token, "Content-Type": "application/json"}, data=b'{')
        with self.assertRaises(urllib.error.HTTPError) as invalid:
            ingress.opener.open(bad, timeout=10)
        self.assertEqual(400, invalid.exception.code)
        invalid.exception.close()
        stale = urllib.request.Request(ingress.address + routes[0],
            headers={"Authorization": "Bearer " + ingress.token, "X-Lab-Assignment": "stale-incarnation"})
        with self.assertRaises(urllib.error.HTTPError) as changed:
            ingress.opener.open(stale, timeout=10)
        self.assertEqual(503, changed.exception.code)
        changed.exception.close()
        self.assertEqual((204, owner), self.traced(ingress, "DELETE", f"/api/assistant/conversations/{cid}")[:2])
        panel.arm("HEARTBEAT", owner)
        panel.db.sql("worker_cluster", f"UPDATE run_workers SET ready=false WHERE worker_id='{owner}'")
        try:
            status, _, _ = self.traced(ingress, "GET", routes[0])
            self.assertEqual(503, status)
            # Persisted history is still readable through another pod.
            self.assertEqual(200, ingress.request("GET", f"/api/runs/{run}")[0])
        finally:
            panel.db.sql("worker_cluster", f"UPDATE run_workers SET ready=true WHERE worker_id='{owner}'")
            panel.release("HEARTBEAT", owner)
            until(lambda: all(r["available"] for r in panel.api.get("/lab/nodes")["registry"]), 15)
        panel.expect(panel.ingress("POST", f"/api/runs/{run}/cancel"), 202)
        panel.state(run, "cancelled")

    def test_05_rework_applies_accepted_discussion_after_restart(self):
        panel = self.panel
        run, gate = self.approval()
        owner = panel.observe(run)["runs"][0]["worker_id"]
        path = f"/api/runtime/gates/{gate['gate_id']}/review-comments"
        key = str(uuid.uuid4())
        panel.expect(panel.ingress("POST", path, {"body": "accepted discussion bytes", "client_request_id": key}, key=key), 200)
        gate = panel.gate(run, "human_approval")
        body = {"instruction": "Set the second line to revision=2.", "keep_changes": True,
                "session_policy": "new_session", "expected_discussion_version": gate["discussion_version"]}
        key = str(uuid.uuid4())
        panel.arm("BEFORE_GATE_APPLY", owner)
        accepted = panel.expect(panel.act(gate, "request-rework", body, key=key), 202)
        panel.reached("BEFORE_GATE_APPLY", owner)
        receipt, = panel.db.rows("worker_cluster", f"SELECT request_json FROM run_gate_request WHERE gate_id='{gate['gate_id']}'")
        snapshot = json.loads(receipt["request_json"])
        self.assertIn("accepted discussion bytes", snapshot["instruction"])
        self.assertTrue(snapshot["sourceAttempts"])
        # Bypass the API's queued-state guard deliberately: applying must use saved data.
        panel.db.sql("worker_cluster", f"UPDATE gate_review_comments SET body='MUTATED AFTER ACCEPTANCE' WHERE gate_id='{gate['gate_id']}'")
        panel.restart(owner)
        fresh = until(lambda: (g if (g := panel.gate(run, "human_approval"))["gate_id"] != gate["gate_id"] else None), 60)
        workspace = Path(panel.observe(run)["runs"][0]["workspace_root"])
        prompt = (workspace / ".hgsdlc/nodes/ai2/attempt-2/prompt.md").read_text()
        self.assertIn("accepted discussion bytes", prompt)
        self.assertNotIn("MUTATED AFTER ACCEPTANCE", prompt)
        self.assertEqual(accepted, panel.expect(panel.act(gate, "request-rework", body, key=key), 202))
        panel.expect(panel.act(fresh, "approve", {}), 202)
        panel.state(run, "completed")

    def test_06_review_rework_uses_frozen_effective_parameters(self):
        panel = self.panel
        name = "review-snapshot-" + uuid.uuid4().hex[:8]
        yaml = panel.yaml.replace("run-worker-lab-runtime", name).replace("    review_artifacts: []",
                                                                               "    review_artifacts: []\n    reviewers: [QA]")
        run = panel.create(flow=panel.import_flow(name, yaml))["run_id"]
        panel.answer(panel.gate(run, "ai_clarification"))
        panel.expect(panel.upload(panel.gate(run, "human_input")), 202)
        gate = panel.gate(run, "human_approval")
        owner = panel.observe(run)["runs"][0]["worker_id"]
        api = self.direct(SECOND if owner == FIRST else FIRST)
        team = panel.db.rows("worker_cluster", f"SELECT team_id FROM projects WHERE id='{panel.project}'")[0]["team_id"]
        username, password = "qa_" + uuid.uuid4().hex[:8], uuid.uuid4().hex
        status, created = api.request("POST", "/api/admin/users", {"username": username, "password": password,
                                  "display_name": "Snapshot reviewer", "team_role": "QA", "team_id": team})
        self.assertIn(status, (200, 201), created)
        reviewer = Api(api.address)
        reviewer.token = reviewer.post("/api/auth/login", {"username": username, "password": password})["token"]
        path = f"/api/runtime/gates/{gate['gate_id']}"
        key = str(uuid.uuid4())
        panel.expect(panel.ingress("POST", path + "/review-comments",
                     {"body": "review snapshot before reservation", "client_request_id": key}, key=key), 200)
        gate = panel.gate(run, "human_approval")
        key = str(uuid.uuid4())
        api.post(path + "/start-review", {"expected_gate_version": gate["resource_version"],
                 "initial_verdict": "REWORK", "client_request_id": key,
                 "rework": {"instruction": "Set the second line to revision=2.", "keep_changes": False,
                            "session_policy": "new_session"}}, key=key)
        cycle = panel.db.rows("worker_cluster", f"SELECT resource_version FROM gate_review_cycles WHERE gate_id='{gate['gate_id']}'")[0]
        key = str(uuid.uuid4())
        vote = {"expected_cycle_version": cycle["resource_version"], "reviewer_role": "QA", "verdict": "REWORK",
                "comment": "Apply the accepted snapshot", "client_request_id": key}
        panel.arm("BEFORE_REWORK_EXECUTION", owner)
        with concurrent.futures.ThreadPoolExecutor(max_workers=1) as executor:
            request = executor.submit(reviewer.request, "POST", path + "/review-decision", vote, key)
            try:
                panel.reached("BEFORE_REWORK_EXECUTION", owner)
                saved = panel.db.rows("worker_cluster", f"SELECT payload_json FROM gate_instances WHERE id='{gate['gate_id']}'")[0]
                intent = json.loads(saved["payload_json"])["finalization_intent"]
                self.assertFalse(json.loads(intent["reworkCommandJson"])["keepChanges"])
                # A live reread here used to change keep_changes from false to true.
                panel.db.sql("worker_cluster", f"UPDATE gate_review_comments SET repository_alias='app',file_path='README.md',diff_side='HEAD',base_sha=repeat('a',40),head_sha=repeat('b',40),start_line=1,start_column=1,end_line=1,end_column=2,selected_text='old',body='MUTATED AFTER RESERVATION' WHERE gate_id='{gate['gate_id']}'")
            finally:
                panel.release("BEFORE_REWORK_EXECUTION", owner)
            panel.expect(request.result(timeout=25), 200)
        until(lambda: (g if (g := panel.gate(run, "human_approval"))["gate_id"] != gate["gate_id"] else None), 60)
        audit = panel.db.rows("worker_cluster", f"SELECT payload_json FROM audit_events WHERE run_id='{run}' AND event_type='revisit_requested' ORDER BY sequence_no DESC LIMIT 1")[0]
        self.assertFalse(json.loads(audit["payload_json"])["keep_changes"])
        workspace = Path(panel.observe(run)["runs"][0]["workspace_root"])
        prompt = (workspace / ".hgsdlc/nodes/ai2/attempt-2/prompt.md").read_text()
        self.assertIn("review snapshot before reservation", prompt)
        self.assertNotIn("MUTATED AFTER RESERVATION", prompt)
        panel.expect(reviewer.request("POST", path + "/review-decision", vote, key), 200)
        self.assertEqual("1", panel.db.sql("worker_cluster", f"SELECT count(*) FROM audit_events WHERE run_id='{run}' AND event_type='revisit_requested'"))
        panel.expect(panel.ingress("POST", f"/api/runs/{run}/cancel"), 202)
        panel.state(run, "cancelled")

    def test_07_launch_inputs_survive_restart_before_workspace(self):
        panel = self.panel
        docx = self.office_zip({"word/document.xml":
            '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">'
            '<w:body><w:p><w:r><w:t>Run attachment</w:t></w:r></w:p></w:body></w:document>'})
        ns = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        xlsx = self.office_zip({
            "xl/workbook.xml": f'<workbook xmlns="{ns}"><sheets><sheet name="Re/port:1" sheetId="1"/></sheets></workbook>',
            "xl/worksheets/sheet1.xml": f'<worksheet xmlns="{ns}"><sheetData><row r="1"><c r="A1"><v>7</v></c></row></sheetData></worksheet>',
        })
        legacy_doc = (Path(__file__).resolve().parents[5] / "backend/src/test/resources/attachments/sample-word.doc").read_bytes()
        originals = {"instructions.md": "\ufeff# Задача\r\n\r\nТочный ввод\r\n".encode(),
                     "requirements.docx": docx, "report.xlsx": xlsx, "legacy.doc": legacy_doc}
        files = [self.attachment(name, content) for name, content in originals.items()]
        key, flow = str(uuid.uuid4()), self.flow("echo launch-inputs-restored")
        panel.arm("BEFORE_WORKSPACE", FIRST)
        try:
            run = panel.create(flow=flow, key=key, user_files=files, worker=SECOND)["run_id"]
            self.assertEqual(run, panel.reached("BEFORE_WORKSPACE", FIRST)["run_id"])
            row = panel.observe(run)["runs"][0]
            root = Path(row["workspace_root"])
            self.assertEqual((FIRST, "CREATED", 1), (row["worker_id"], row["status"], row["assignment_version"]))
            self.assertFalse(root.exists(), "API or owner wrote the workspace before reading committed inputs")
            stored, = panel.db.rows("worker_cluster", f"SELECT files_json FROM run_launch_input WHERE run_id='{run}'")
            self.assertEqual(files, json.loads(stored["files_json"]))
            self.assertEqual(run, panel.create(flow=flow, key=key, user_files=files, worker=FIRST)["run_id"])
            panel.create(flow=flow, key=key, user_files=[self.attachment("instructions.md", b"changed")], expected=409)
            self.assertEqual("1", panel.db.sql("worker_cluster", f"SELECT count(*) FROM run_launch_input WHERE run_id='{run}'"))
            panel.restart(FIRST)
            panel.state(run, "completed")
        finally:
            panel.release("BEFORE_WORKSPACE", FIRST)
        observed = panel.observe(run)
        current = observed["runs"][0]
        self.assertEqual((row["worker_id"], row["assignment_version"], str(root)),
                         (current["worker_id"], current["assignment_version"], current["workspace_root"]))
        expected = {".hgsdlc/user_ctx/instructions.md", ".hgsdlc/user_ctx/requirements.docx.md",
                    ".hgsdlc/user_ctx/Re_port_1.report.csv", ".hgsdlc/user_ctx/legacy.doc.md"}
        self.assertEqual(expected, set(json.loads(current["context_file_manifest_json"])))
        self.assertEqual("# Задача\n\nТочный ввод\n", (root / ".hgsdlc/user_ctx/instructions.md").read_text())
        self.assertEqual("Run attachment\n\n", (root / ".hgsdlc/user_ctx/requirements.docx.md").read_text())
        self.assertEqual("7\n", (root / ".hgsdlc/user_ctx/Re_port_1.report.csv").read_text())
        self.assertTrue((root / ".hgsdlc/user_ctx/legacy.doc.md").read_text().strip())
        actual = {f["name"]: (f["size_bytes"], f["sha256"]) for f in observed["run_launch_input"]}
        self.assertEqual({name: (len(content), hashlib.sha256(content).hexdigest()) for name, content in originals.items()}, actual)
        foreign = next(r for r in panel.api.get("/lab/nodes")["registry"] if r["worker_id"] == SECOND)
        self.assertFalse((Path(foreign["workspace_root"]) / run).exists())

    def test_08_launch_input_failure_rolls_back_run_and_retry_key(self):
        panel = self.panel
        key, feature = str(uuid.uuid4()), "atomic-launch-input-" + uuid.uuid4().hex
        flow, files = self.flow("echo atomic-input"), [self.attachment("atomic.md", b"durable input")]
        panel.db.sql("worker_cluster", """
            CREATE FUNCTION reject_test_launch_input() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN RAISE EXCEPTION 'injected launch input storage failure'; END; $$;
            CREATE TRIGGER reject_test_launch_input BEFORE INSERT ON run_launch_input
                FOR EACH ROW EXECUTE FUNCTION reject_test_launch_input();
        """)
        try:
            panel.create(flow=flow, key=key, feature=feature, user_files=files, expected=500)
            self.assertEqual("0", panel.db.sql("worker_cluster", f"SELECT count(*) FROM runs WHERE feature_request='{feature}'"))
            self.assertEqual("0", panel.db.sql("worker_cluster", f"SELECT count(*) FROM idempotency_keys WHERE idempotency_key='{key}'"))
        finally:
            panel.db.sql("worker_cluster", "DROP TRIGGER reject_test_launch_input ON run_launch_input; DROP FUNCTION reject_test_launch_input();")
        run = panel.create(flow=flow, key=key, feature=feature, user_files=files)["run_id"]
        panel.state(run, "completed")
        self.assertEqual("1", panel.db.sql("worker_cluster", f"SELECT count(*) FROM run_launch_input WHERE run_id='{run}'"))

    def test_09_launch_input_validation_precedes_acceptance(self):
        panel = self.panel
        flow = self.flow("echo validated-input")
        invalid = [
            [{"name": "bad.md", "content_base64": "not base64!"}],
            [self.attachment("../escape.md", b"bad path")],
            [self.attachment("bad.md", b"\xc3\x28")],
            [self.attachment("bad.docx", b"not an office file")],
            [self.attachment("a.md", b"one"), self.attachment("A.md", b"two")],
        ]
        for files in invalid:
            with self.subTest(name=files[0]["name"], count=len(files)):
                feature = "invalid-launch-input-" + uuid.uuid4().hex
                panel.create(flow=flow, feature=feature, user_files=files, expected=400)
                self.assertEqual("0", panel.db.sql("worker_cluster", f"SELECT count(*) FROM runs WHERE feature_request='{feature}'"))

    def test_90_cleanup_is_owner_local_and_preserves_metadata(self):
        panel = self.panel
        files = [self.attachment("retained.md", b"Keep startup input while the Run is retained")]
        runs = [panel.create(flow=self.flow("echo retained"), user_files=files)["run_id"] for _ in range(3)]
        for run in runs:
            panel.state(run, "completed")
        rows = [panel.observe(run)["runs"][0] for run in runs]
        owner = rows[0]["worker_id"]
        foreign = SECOND if owner == FIRST else FIRST
        foreign_base, = [r for r in panel.api.get("/lab/nodes")["registry"] if r["worker_id"] == foreign]
        old = Path(rows[1]["workspace_root"])
        new = Path(foreign_base["workspace_root"]) / runs[1] / "assignment-1"
        if old != new:
            new.parent.mkdir(parents=True, exist_ok=True)
            old.rename(new)
            panel.db.sql("worker_cluster", f"UPDATE runs SET worker_id='{foreign}',workspace_root='{new}' WHERE id='{runs[1]}'")
        # A foreign Run may leave a directory on this PVC. Its worker_id still excludes it.
        shadow = Path(rows[0]["workspace_root"]).parent.parent / runs[1] / "assignment-1"
        shadow.mkdir(parents=True, exist_ok=True)
        marker = shadow / "foreign-run.txt"
        marker.write_text("Only the assigned worker may clean this Run")
        protected = runs[2]
        panel.db.sql("worker_cluster", f"""
            UPDATE runs SET created_at=clock_timestamp()-interval '400 days',queued_at=null,started_at=null,
                finished_at=clock_timestamp()-interval '400 days' WHERE id IN ({','.join(repr(r) for r in runs)});
            UPDATE runs SET benchmark_protected=true WHERE id='{protected}';
            DELETE FROM audit_events WHERE run_id IN ({','.join(repr(r) for r in runs)});
            INSERT INTO system_settings(setting_key,setting_value,updated_at,updated_by)
                VALUES ('runtime.disk_min_free_gb','0',clock_timestamp(),'test')
                ON CONFLICT(setting_key) DO UPDATE SET setting_value='0';
        """)
        panel.expect(panel.ingress("POST", "/api/lab/internal/workspace-cleanup", worker=owner), 200)
        own_root = Path(rows[0]["workspace_root"])
        self.assertTrue((own_root / ".hgsdlc/ready.json").exists())
        self.assertEqual("Keep startup input while the Run is retained", (own_root / ".hgsdlc/user_ctx/retained.md").read_text())
        self.assertEqual("3", panel.db.sql("worker_cluster", f"SELECT count(*) FROM run_launch_input WHERE run_id IN ({','.join(repr(r) for r in runs)})"))
        self.assertFalse((own_root / "app").exists())
        self.assertTrue((new / "app").exists())
        self.assertTrue(marker.exists())
        self.assertTrue((Path(rows[2]["workspace_root"]) / "app").exists())
        self.assertTrue(panel.db.rows("worker_cluster", f"SELECT cleared_at FROM runs WHERE id='{runs[0]}'")[0]["cleared_at"])
        self.assertIsNone(panel.db.rows("worker_cluster", f"SELECT cleared_at FROM runs WHERE id='{runs[1]}'")[0]["cleared_at"])
        panel.expect(panel.ingress("POST", "/api/lab/internal/workspace-cleanup", worker=foreign), 200)
        self.assertFalse((new / "app").exists())
        self.assertTrue((new / ".hgsdlc/ready.json").exists())
        self.assertTrue((new / ".hgsdlc/user_ctx/retained.md").exists())
        self.assertTrue(marker.exists())

        # The button's date-filtered dry run preserves both the original DB bytes and the workspace.
        purge = {"delete_before": "2026-01-01T00:00:00Z", "dry_run": True, "include_benchmark_runs": False}
        preview = panel.expect(panel.ingress("POST", "/api/runs/purge", purge), 200)
        self.assertEqual(2, preview["candidate_run_count"])
        self.assertTrue((own_root / ".hgsdlc/user_ctx/retained.md").exists())
        purge["dry_run"] = False
        panel.expect(panel.ingress("POST", "/api/runs/purge", purge), 200)
        until(lambda: not own_root.exists() and not new.exists(), 20)
        for run in runs[:2]:
            self.assertEqual("0", panel.db.sql("worker_cluster", f"SELECT count(*) FROM run_launch_input WHERE run_id='{run}'"))
        self.assertEqual("1", panel.db.sql("worker_cluster", f"SELECT count(*) FROM run_launch_input WHERE run_id='{protected}'"))

    def test_98_reset_keeps_pending_work_for_unavailable_worker(self):
        panel = self.panel
        run = panel.create(flow=self.flow("echo pending-purge"), user_files=[self.attachment("pending.md", b"pending purge")])["run_id"]
        panel.state(run, "completed")
        registry = panel.api.get("/lab/nodes")["registry"]
        offline = SECOND
        root = Path(next(r for r in registry if r["worker_id"] == offline)["workspace_root"]) / run
        (root / "assignment-7").mkdir(parents=True, exist_ok=True)
        (root / "assignment-7/old.txt").write_text("pending owner-local deletion")
        panel.arm("HEARTBEAT", offline)
        panel.db.sql("worker_cluster", f"UPDATE run_workers SET ready=false WHERE worker_id='{offline}'")
        try:
            status, body = panel.api.request("POST", "/lab/reset", {})
            self.assertEqual(409, status, body)
            self.assertTrue(root.exists())
            self.assertEqual("0", panel.db.sql("worker_cluster", f"SELECT count(*) FROM run_launch_input WHERE run_id='{run}'"))
            self.assertGreater(int(panel.db.sql("worker_cluster", "SELECT count(*) FROM lab_workspace_purge WHERE completed_at IS NULL")), 0)
        finally:
            panel.db.sql("worker_cluster", f"UPDATE run_workers SET ready=true WHERE worker_id='{offline}'")
            panel.release("HEARTBEAT", offline)
            until(lambda: all(r["available"] for r in panel.api.get("/lab/nodes")["registry"]), 15)
        until(lambda: not root.exists(), 20)
        self.assertEqual({"deleted_runs": 0}, panel.api.post("/lab/reset", {}))

    def test_99_reset_waits_for_each_worker_filesystem(self):
        panel = self.panel
        run = panel.create(flow=self.flow("echo purge"), user_files=[self.attachment("reset.md", b"reset purge")])["run_id"]
        panel.state(run, "completed")
        # Both a current assignment and an obsolete assignment on a different PVC.
        directories = []
        for row in panel.api.get("/lab/nodes")["registry"]:
            root = Path(row["workspace_root"]) / run
            (root / "assignment-9").mkdir(parents=True, exist_ok=True)
            (root / "assignment-9/obsolete.txt").write_text("old assignment")
            directories.append(root)
        count = int(panel.db.sql("worker_cluster", "SELECT count(*) FROM runs"))
        result = panel.api.post("/lab/reset", {})
        self.assertEqual({"deleted_runs": count}, result)
        self.assertTrue(all(not path.exists() for path in directories))
        self.assertEqual("0", panel.db.sql("worker_cluster", "SELECT count(*) FROM lab_workspace_purge"))
        self.assertEqual("0", panel.db.sql("worker_cluster", "SELECT count(*) FROM run_launch_input"))
