"""Operation acceptance and replay across independent cluster JVMs."""
import concurrent.futures
import contextlib
import json
from pathlib import Path
import tempfile
import unittest
import uuid

import runtime_cluster_features_test as features
from runtime_cluster_test import FIRST, SECOND, Panel, PanelTestCase, until


class OperationGatewayTest(PanelTestCase):
    direct = features.ClusterServicesTest.direct
    traced = features.ClusterServicesTest.traced
    command_flow = features.ClusterServicesTest.command_flow

    @classmethod
    def setUpClass(cls):
        cls.resources = contextlib.ExitStack()
        cls.addClassCleanup(cls.resources.close)
        folder = cls.resources.enter_context(tempfile.TemporaryDirectory(prefix="worker-gateway-", dir="/tmp"))
        cls.root = Path(folder).resolve()
        cls.panel = Panel(cls.resources, cls.root)

    def approval(self):
        panel = self.panel
        run = panel.create()["run_id"]
        panel.answer(panel.gate(run, "ai_clarification"))
        panel.expect(panel.upload(panel.gate(run, "human_input")), 202)
        gate = panel.gate(run, "human_approval")
        owner = panel.observe(run)["runs"][0]["worker_id"]
        other = SECOND if owner == FIRST else FIRST
        return run, gate, owner, other

    def comment(self, gate, text="An immutable accepted comment"):
        key = str(uuid.uuid4())
        return f"/api/runtime/gates/{gate['gate_id']}/review-comments", {"body": text, "client_request_id": key}

    def test_01_committed_comment_replays_while_owner_is_offline(self):
        panel = self.panel
        run, gate, owner, other = self.approval()
        path, body = self.comment(gate)
        # Discard the original response as if it were lost after commit.
        original = panel.expect(self.direct(other).request("POST", path, body, body["client_request_id"]), 200)
        panel.api.post("/lab/nodes/stop", {"worker": owner, "crash": True})
        try:
            reply = self.direct(other).request("POST", path, body, body["client_request_id"])
            self.assertEqual(200, reply[0], reply)
            self.assertEqual(original, panel.expect(reply, 200))
            self.assertEqual("1", panel.db.sql("worker_cluster", f"SELECT count(*) FROM gate_review_comments WHERE gate_id='{gate['gate_id']}'"))
        finally:
            panel.api.post("/lab/nodes/start", {"worker": owner})
            panel.wait_worker(owner)
            panel.expect(panel.ingress("POST", f"/api/runs/{run}/cancel"), 202)
            panel.state(run, "cancelled")

    def test_02_payload_conflict_and_replay_after_gate_closes(self):
        panel = self.panel
        run, gate, owner, other = self.approval()
        api = self.direct(other)
        path, body = self.comment(gate)
        original = panel.expect(api.request("POST", path, body, body["client_request_id"]), 200)
        panel.expect(panel.act(gate, "approve", {}), 202)
        panel.state(run, "completed")
        self.assertEqual(original, panel.expect(api.request("POST", path, body, body["client_request_id"]), 200))
        changed = {**body, "body": "A different command"}
        self.assertEqual(409, api.request("POST", path, changed, body["client_request_id"])[0])

    def test_03_concurrent_duplicates_commit_one_comment_and_receipt(self):
        panel = self.panel
        run, gate, owner, other = self.approval()
        path, body = self.comment(gate)
        apis = [self.direct(owner), self.direct(other)]
        panel.arm("OPERATION_RESERVED", owner)
        try:
            with concurrent.futures.ThreadPoolExecutor() as threads:
                first = threads.submit(apis[0].request, "POST", path, body, body["client_request_id"])
                panel.reached("OPERATION_RESERVED", owner)
                second = threads.submit(apis[1].request, "POST", path, body, body["client_request_id"])
                until(lambda: int(panel.db.sql("worker_cluster", "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='Lock'")) > 0, 3)
                panel.release("OPERATION_RESERVED", owner)
                one, two = panel.expect(first.result(), 200), panel.expect(second.result(), 200)
                self.assertEqual(one, two)
            row, = panel.db.rows("worker_cluster", f"SELECT c.xmin::text comment_tx,r.xmin::text receipt_tx,r.response_status FROM gate_review_comments c JOIN idempotency_keys r ON r.idempotency_key=c.client_request_id::text WHERE c.gate_id='{gate['gate_id']}'")
            self.assertEqual(row["comment_tx"], row["receipt_tx"])
            self.assertEqual(200, row["response_status"])
        finally:
            panel.release("OPERATION_RESERVED", owner)
            panel.expect(panel.ingress("POST", f"/api/runs/{run}/cancel"), 202)
            panel.state(run, "cancelled")

    def test_04_rollback_releases_the_key_for_a_waiting_duplicate(self):
        panel = self.panel
        run, gate, owner, other = self.approval()
        path, body = self.comment(gate)
        key = body["client_request_id"]
        panel.db.sql("worker_cluster", f"""
            CREATE SEQUENCE gateway_fail_once;
            CREATE FUNCTION gateway_fail_once() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN
                IF NEW.client_request_id='{key}' AND nextval('gateway_fail_once')=1 THEN
                    RAISE EXCEPTION 'Injected rollback before comment persistence';
                END IF;
                RETURN NEW;
            END $$;
            CREATE TRIGGER gateway_fail_once BEFORE INSERT ON gate_review_comments
                FOR EACH ROW EXECUTE FUNCTION gateway_fail_once();
            """)
        apis = [self.direct(owner), self.direct(other)]
        panel.arm("OPERATION_RESERVED", owner)
        try:
            with concurrent.futures.ThreadPoolExecutor() as threads:
                first = threads.submit(apis[0].request, "POST", path, body, key)
                panel.reached("OPERATION_RESERVED", owner)
                second = threads.submit(apis[1].request, "POST", path, body, key)
                until(lambda: int(panel.db.sql("worker_cluster", "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='Lock'")) > 0, 3)
                panel.release("OPERATION_RESERVED", owner)
                self.assertEqual(500, first.result()[0])
                panel.expect(second.result(), 200)
            self.assertEqual("1", panel.db.sql("worker_cluster", f"SELECT count(*) FROM gate_review_comments WHERE client_request_id='{key}'"))
            self.assertEqual("1", panel.db.sql("worker_cluster", f"SELECT count(*) FROM idempotency_keys WHERE idempotency_key='{key}' AND completed_at IS NOT NULL"))
        finally:
            panel.release("OPERATION_RESERVED", owner)
            panel.db.sql("worker_cluster", "DROP TRIGGER gateway_fail_once ON gate_review_comments; DROP FUNCTION gateway_fail_once(); DROP SEQUENCE gateway_fail_once")
            panel.expect(panel.ingress("POST", f"/api/runs/{run}/cancel"), 202)
            panel.state(run, "cancelled")

    def test_05_revoked_access_is_checked_before_offline_replay(self):
        panel = self.panel
        run, gate, owner, other = self.approval()
        team = panel.db.sql("worker_cluster", f"SELECT team_id FROM projects WHERE id='{panel.project}'")
        name, password = "gateway_" + uuid.uuid4().hex[:8], uuid.uuid4().hex
        panel.expect(self.direct(other).request("POST", "/api/admin/users", {"username": name, "password": password,
            "display_name": "Gateway actor", "team_role": "TEAM_MEMBER", "team_id": team}), 201)
        actor = self.direct(other, name, password)
        path, body = self.comment(gate)
        panel.expect(actor.request("POST", path, body, body["client_request_id"]), 200)
        panel.db.sql("worker_cluster", f"UPDATE users SET team_id=NULL WHERE username='{name}'")
        panel.api.post("/lab/nodes/stop", {"worker": owner, "crash": True})
        try:
            self.assertEqual(403, actor.request("POST", path, body, body["client_request_id"])[0])
        finally:
            panel.db.sql("worker_cluster", f"UPDATE users SET team_id='{team}' WHERE username='{name}'")
            panel.api.post("/lab/nodes/start", {"worker": owner})
            panel.wait_worker(owner)
            panel.expect(panel.ingress("POST", f"/api/runs/{run}/cancel"), 202)
            panel.state(run, "cancelled")

    def test_06_gate_acceptance_and_replay_do_not_need_the_owner(self):
        panel = self.panel
        run = panel.create()["run_id"]
        gate = panel.gate(run, "ai_clarification")
        owner = panel.observe(run)["runs"][0]["worker_id"]
        other = SECOND if owner == FIRST else FIRST
        api = self.direct(other)
        key = str(uuid.uuid4())
        path = f"/api/gates/{gate['gate_id']}/answer"
        body = {"expected_gate_version": gate["resource_version"], "text": "Continue with the accepted bytes"}
        panel.api.post("/lab/nodes/stop", {"worker": owner, "crash": True})
        try:
            original = panel.expect(api.request("POST", path, body, key), 202)
            self.assertEqual(original, panel.expect(api.request("POST", path, body, key), 202))
            row = panel.observe(run)["runs"][0]
            self.assertEqual(("QUEUED", owner), (row["status"], row["worker_id"]))
            self.assertEqual("1", panel.db.sql("worker_cluster", f"SELECT count(*) FROM run_gate_request WHERE run_id='{run}' AND action='ANSWER'"))
        finally:
            panel.api.post("/lab/nodes/start", {"worker": owner})
            panel.wait_worker(owner)
            panel.expect(panel.ingress("POST", f"/api/runs/{run}/cancel"), 202)
            panel.state(run, "cancelled")
