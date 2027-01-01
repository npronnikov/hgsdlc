"""Only launched by ExternalMcpScenarioTest, against its disposable loopback instance."""
import asyncio
import json
import os
import runpy
import sys
import tempfile
import threading
import time
import traceback
from contextlib import AsyncExitStack, asynccontextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit
from uuid import uuid4

import httpx
from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client


def fixture(op, **fields):
    print(json.dumps({"op": op, **fields}), flush=True)
    assert json.loads(input())["ok"]


class Relay(BaseHTTPRequestHandler):
    """Drop replies only after HG has handled the request, without logging credentials."""

    def log_message(self, *args):
        pass

    def forward(self):
        size = int(self.headers.get("Content-Length", 0))
        data = self.rfile.read(size)
        headers = {k: v for k, v in self.headers.items() if k.lower() not in ("connection", "host", "accept-encoding")}
        headers["Accept-Encoding"] = "identity"
        with httpx.Client(timeout=40, trust_env=False) as client:
            response = client.request(self.command, self.server.origin + self.path, headers=headers, content=data)
        if self.command == "POST":
            self.server.writes.append((self.headers.get("Idempotency-Key"), data, response.status_code))
            if self.server.loss:
                self.server.loss -= 1
                return
        self.send_response(response.status_code)
        for key in ("Content-Type", "Content-Disposition"):
            if key in response.headers:
                self.send_header(key, response.headers[key])
        self.send_header("Content-Length", str(len(response.content)))
        self.end_headers()
        if self.server.interrupt and self.path.split("?")[0].endswith("/download"):
            self.wfile.write(response.content[:100])
        else:
            self.wfile.write(response.content)

    do_GET = do_POST = forward


@asynccontextmanager
async def connect(key, base, folder):
    config = StdioServerParameters(command=os.environ["HG_TEST_BIN"], env={
        "HG_BASE_URL": base, "HG_API_KEY": key, "HG_DOWNLOAD_DIR": folder,
    })
    async with stdio_client(config) as (read, write):
        async with ClientSession(read, write) as session:
            await session.initialize()
            yield session


async def call(client, name, *, error=None, **args):
    reply = await client.call_tool(name, args)
    code = (reply.structuredContent or {}).get("code", "ERROR") if reply.isError else "OK"
    if error:
        assert reply.isError and error == code, (name, error, code)
        return
    if reply.isError:
        raise AssertionError((name, code))
    return reply.structuredContent


async def transition(client, run_id, previous=None, *, finished=False):
    deadline = time.monotonic() + 180
    delay = 1
    while time.monotonic() < deadline:
        run = await call(client, "get_run", run_id=run_id)
        gate = (run["current_gate"] or {}).get("gate_id")
        if finished and run["status"] == "COMPLETED":
            assert not gate
            return run
        if not finished and gate and gate != previous and run["status"] == "WAITING_GATE":
            return await call(client, "get_gate", gate_id=gate)
        if run["status"] in {"FAILED", "CANCELLED", "COMPLETED", "CRASHED"}:
            break
        await asyncio.sleep(min(delay, max(0, deadline - time.monotonic())))
        delay = min(delay * 2, 5)
    raise AssertionError(("run_" + (run.get("current_node_id") or "end"), run["status"] + "_" + ((run.get("error") or {}).get("code") or "NONE")))


def version(card):
    return {"gate_id": card["gate_id"], "expected_gate_version": card["gate_version"]}


async def fill(client, run_id, gate, relay):
    contract = gate["input"]["contracts"][0]
    form = {"kind": "human-form", "title": "HG MCP", "version": "1",
            "fields": [{"id": "title", "type": "text", "label": "Title", "required": True, "value": "Ready"}]}
    relay.loss = 1
    await call(client, "submit_input", **version(gate), artifacts=[{
        "artifact_key": contract["artifact_key"], "scope": contract["scope"], "path": contract["path"],
        "text": json.dumps(form),
    }])
    first, replay = relay.writes[-2:]
    assert first == replay and first[0] and first[2] in {200, 202}
    for answers in json.loads(os.environ["HG_TEST_ANSWERS"]):
        gate = await transition(client, run_id, gate["gate_id"])
        assert "answer_clarification" in gate["allowed_actions"]
        await call(client, "answer_clarification", **version(gate), answers=answers)
    return await transition(client, run_id, gate["gate_id"])


async def system_check(base, launch, key):
    contract = runpy.run_path(str(Path(__file__).with_name("test_contract.py")))
    expected, system = contract["EXPECTED"], contract["SYSTEM"]

    async with httpx.AsyncClient(base_url=base + "/api/external/v1/", trust_env=False,
                                 headers={"Authorization": "ApiKey " + key}, timeout=30) as http:
        op = {"Idempotency-Key": str(uuid4())}
        response = await http.post("runs/launch", json=launch, headers=op)
        assert response.status_code == 201
        created = response.json()["data"]
        assert set(created) == {"run_id"}
        run_id = created["run_id"]
        replay = await http.post("runs/launch", json=launch, headers=op)
        assert replay.json()["data"] == created
        status = await http.get(f"runs/{run_id}?include=artifacts")
        assert set(status.json()["data"]) == {"run_id", "status"}
        for name, (method, path) in expected.items():
            if name in system:
                continue
            route = path.format(project_id=launch["project_id"], run_id=run_id, gate_id=uuid4(),
                                artifact_version_id=uuid4(), node_execution_id=uuid4())
            denied = await http.request(method, route, content=b"{" if method == "POST" else None)
            assert denied.status_code == 403, (name, denied.status_code)
        return run_id

async def review(approver, qa, sa, gate):
    gate_id = gate["gate_id"]
    await call(approver, "start_review", **version(gate))
    changes = await call(qa, "list_gate_changes", gate_id=gate_id)
    repo = next(repo for repo in changes["repositories"] if repo["alias"] == "main")
    path = next(c["path"] for c in repo["changes"] if c["path"].endswith("/Alpha.txt"))
    diff = await call(qa, "get_gate_diff", gate_id=gate_id, path=path,
                      review_head_sha=repo["review_head_sha"], expected_gate_version=changes["gate_version"])
    assert "line one" in diff["patch"]
    assert diff["repository_alias"] == "main" and diff["file_path"] == "src/review/Alpha.txt"
    for role, client in [("QA", qa), ("SA", sa)]:
        card = await call(client, "get_gate", gate_id=gate_id)
        cycle = card["approval"]["review"]
        if role == "QA":
            slot = next(s for s in cycle["slots"] if s["reviewer_role"] == role)
            note = dict(gate_id=gate_id, expected_slot_version=slot["slot_version"], reviewer_role=role,
                        body="Checked the first line", repository_alias=diff["repository_alias"],
                        file_path=diff["file_path"], diff_side="HEAD", base_sha=diff["base_sha"],
                        head_sha=diff["head_sha"], range=dict(start_line=1, start_column=1,
                                                            end_line=1, end_column=9))
            await call(client, "add_review_comment", **note, selected_text="bad text", error="conflict")
            again = await call(client, "get_gate", gate_id=gate_id)
            assert again["approval"]["review"]["cycle_version"] == cycle["cycle_version"]
            await call(client, "add_review_comment", **note, selected_text="line one")
            notes = await call(client, "list_review_comments", gate_id=gate_id)
            assert "Checked the first line" in json.dumps(notes)
            cycle = (await call(client, "get_gate", gate_id=gate_id))["approval"]["review"]
        await call(client, "submit_review_decision", gate_id=gate_id, reviewer_role=role,
                   expected_cycle_version=cycle["cycle_version"], verdict="APPROVE")
        if role == "QA":
            assert (await call(client, "get_run", run_id=gate["run_id"]))["current_gate"]["gate_id"] == gate_id


async def workflow(user, approver, qa, sa, run_id, relay, folder):
    first = await transition(user, run_id)
    simple = await fill(user, run_id, first, relay)
    assert simple["node_id"] == "simple"
    assert "approve" not in simple["allowed_actions"]
    simple = await call(approver, "get_gate", gate_id=simple["gate_id"])
    files = simple["approval"]["artifacts"]
    ids = [f["artifact_version_id"] for f in files]
    assert ids
    await call(user, "approve", **version(simple), reviewed_artifact_version_ids=ids, error="HG_HTTP_403")
    await call(approver, "list_gate_inbox", project_id=simple["project_id"])
    for file in files:
        args = dict(**version(simple), artifact_version_id=file["artifact_version_id"])
        await call(approver, "get_artifact", **args)
        if file["size_bytes"] == 512001:
            relay.interrupt = True
            await call(approver, "get_artifact", **args, mode="download", error="INCOMPLETE_DOWNLOAD")
            assert not list(Path(folder).iterdir())
            relay.interrupt = False
        saved = await call(approver, "get_artifact", **args, mode="download")
        content = Path(saved["path"]).read_bytes()
        assert len(content) == file["size_bytes"]
        if file["size_bytes"] == 512001:
            assert content == b"A" * 512001
        if file["filename"] == "binary.dat":
            assert content == b"HG_MCP\x00DATA"
        Path(saved["path"]).unlink()
    assert any(f["size_bytes"] == 512001 for f in files)
    await call(approver, "request_rework", **version(simple), instruction="Update the report",
               keep_changes=False, session_policy="new_session", reviewed_artifact_version_ids=ids)
    reopened = await transition(approver, run_id, simple["gate_id"])
    assert reopened["node_id"] == "simple"
    assert "approve" not in (await call(approver, "get_gate", gate_id=simple["gate_id"]))["allowed_actions"]
    await call(approver, "get_artifact", **version(simple), artifact_version_id=ids[0], error="GATE_VERSION_CONFLICT")
    current = [f["artifact_version_id"] for f in reopened["approval"]["artifacts"]]
    assert current and set(current).isdisjoint(ids)
    await call(approver, "get_artifact", **version(reopened), artifact_version_id=current[0])
    snapshot = await call(user, "get_run", run_id=run_id)
    drafts = [row for row in snapshot["attempts"] if row["node_id"] == "draft"]
    assert {row["attempt_no"] for row in drafts} == {1, 2}
    for attempt in drafts:
        await call(user, "get_log", run_id=run_id, node_execution_id=attempt["node_execution_id"],
                   source="stderr" if attempt["attempt_no"] == 1 else "stdout")
    await call(approver, "approve", **version(reopened), reviewed_artifact_version_ids=current)
    final = await transition(approver, run_id, reopened["gate_id"])
    assert final["node_id"] == "review"
    await call(user, "start_review", **version(final), error="HG_HTTP_403")
    await review(approver, qa, sa, final)
    await transition(user, run_id, finished=True)
    assert (await call(user, "list_run_events", run_id=run_id))["items"]


async def cancel_at_gate(user, other, approver, relay, launch, neighbor):
    target = (await call(user, "start_run", **launch))["run_id"]
    assert target != neighbor
    await transition(user, target)
    before = (await call(user, "get_run", run_id=neighbor))["current_gate"]["gate_id"]
    await call(other, "cancel_run", run_id=target, error="HG_HTTP_404")
    await call(approver, "cancel_run", run_id=target, error="HG_HTTP_403")
    await call(user, "cancel_run", run_id=str(uuid4()), error="HG_HTTP_404")
    start = len(relay.writes)
    reply = await call(user, "cancel_run", run_id=target)
    assert len(relay.writes) == start + 1 and relay.writes[-1][2] == 202
    assert reply["run_id"] == target and reply["status"] == "STOPPING" and "get_run" in reply["message"]
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        current = await call(user, "get_run", run_id=target)
        if current["status"] == "CANCELLED":
            break
        assert current["status"] == "STOPPING", ("cancel_run", current["status"])
        await asyncio.sleep(0.5)
    else:
        raise AssertionError(("cancel_run", "TIMEOUT"))
    # Replay the original HTTP request after the worker finishes, using the same scoped receipt.
    operation, body, _ = relay.writes[-1]
    async with httpx.AsyncClient(trust_env=False) as http:
        replay = await http.post(f"{relay.origin}/api/external/v1/runs/{target}/cancel", content=body,
                                 headers={"Authorization": "ApiKey " + os.environ["HG_API_KEY"],
                                          "Idempotency-Key": operation, "Content-Type": "application/json"})
        assert replay.status_code == 202
        assert replay.json()["data"] == {"run_id": target, "status": "STOPPING"}
    assert await call(user, "cancel_run", run_id=target) == {"run_id": target, "status": "CANCELLED"}
    assert relay.writes[-1][2] == 200
    adjacent = await call(user, "get_run", run_id=neighbor)
    assert adjacent["status"] == "WAITING_GATE" and adjacent["current_gate"]["gate_id"] == before


async def exercise(relay, folder):
    base = relay.origin
    proxy = f"http://127.0.0.1:{relay.server_port}"
    a, b, c = (os.environ[f"HG_TEST_PROJECT_{p}"] for p in "ABC")
    key = os.environ["HG_API_KEY"]
    flow = os.environ["HG_TEST_FLOW"]
    launch = dict(project_id=a, flow_canonical_name=flow, feature_request="Check review", publish_mode="local",
                  gate_mode="require_all_gates", ai_session_mode="isolated_attempt_sessions")
    async with AsyncExitStack() as stack:
        async def open_as(role):
            return await stack.enter_async_context(connect(os.environ[f"HG_TEST_{role}_KEY"], proxy, folder))

        other = await open_as("L")
        approver = await open_as("V")
        qa = await open_as("QA")
        sa = await open_as("SA")
        system = await open_as("S")
        await call(system, "start_run", **launch, error="USER_KEY_REQUIRED")
        assert not relay.writes
        async with connect(key, proxy, folder) as original:
            assert len((await original.list_tools()).tools) == 24
            assert {p["id"] for p in (await call(original, "list_projects"))["items"]} == {a, b}
            assert {p["id"] for p in (await call(other, "list_projects"))["items"]} == {c}
            for session in (original, other):
                assert flow in [item["flow_canonical_name"] for item in (await call(session, "list_flows"))["items"]]
                for operation in ("list_skills", "list_subagents", "list_rules"):
                    assert "items" in await call(session, operation)
            await call(original, "list_runs", project_id=c, error="HG_HTTP_404")
            relay.loss = 1
            run_id = (await call(original, "start_run", **launch))["run_id"]
            assert len(relay.writes) == 2 and relay.writes[0] == relay.writes[1]
            assert relay.writes[0][0] and relay.writes[0][2] == 201
            await transition(original, run_id)
            relay.loss = 2
            probe = dict(launch, project_id=b, flow_canonical_name=os.environ["HG_TEST_PROBE_FLOW"], feature_request="Recover lost response")
            await call(original, "start_run", **probe, error="OUTCOME_UNKNOWN")
            assert len(relay.writes) == 4 and relay.writes[-1] == relay.writes[-2]
            assert relay.writes[-1][2] == 201
        user = await stack.enter_async_context(connect(key, proxy, folder))
        extra = (await call(user, "list_runs", project_id=b, created_by="me"))["items"]
        assert len(extra) == 1
        await transition(user, extra[0]["run_id"], finished=True)
        await call(other, "get_run", run_id=run_id, error="HG_HTTP_404")
        repeated = (await call(user, "start_run", **probe))["run_id"]
        assert repeated != extra[0]["run_id"] and relay.writes[-1][0] != relay.writes[-2][0]
        assert len((await call(user, "list_runs", project_id=b, created_by="me"))["items"]) == 2
        await transition(user, repeated, finished=True)
        await cancel_at_gate(user, other, approver, relay, dict(launch, project_id=b), run_id)
        ci_run_id = await system_check(base, dict(launch, project_id=b), os.environ["HG_TEST_S_KEY"])
        ci_gate = await transition(user, ci_run_id)
        ci_approval = await fill(user, ci_run_id, ci_gate, relay)
        assert "approve" in (await call(approver, "get_gate", gate_id=ci_approval["gate_id"]))["allowed_actions"]
        await workflow(user, approver, qa, sa, run_id, relay, folder)
        fixture("verify", run_id=run_id, ci_run_id=ci_run_id)
        assert await call(user, "cancel_run", run_id=run_id) == {"run_id": run_id, "status": "COMPLETED"}
        writes = len(relay.writes)
        relay.loss = 1
        await call(user, "cancel_run", run_id=ci_run_id, error="OUTCOME_UNKNOWN")
        assert len(relay.writes) == writes + 1 and relay.writes[-1][2] == 202
        assert (await call(user, "get_run", run_id=ci_run_id))["status"] in {"STOPPING", "CANCELLED"}
        fixture("revoke")
        assert len((await user.list_tools()).tools) == 24
        await call(user, "list_projects", error="HG_HTTP_401")
        fixture("delete_user")
        await call(other, "list_projects", error="HG_HTTP_401")
        async with httpx.AsyncClient(trust_env=False) as http:
            check = await http.get(f"{base}/api/external/v1/runs/{ci_run_id}",
                                   headers={"Authorization": "ApiKey " + os.environ["HG_TEST_S_KEY"]})
            assert check.status_code == 200 and set(check.json()["data"]) == {"run_id", "status"}
    fixture("done")


def main():
    origin = os.getenv("HG_BASE_URL", "")
    target = urlsplit(origin)
    if (os.getenv("HG_MCP_TEST") != "true" or not target.port
            or origin != f"http://127.0.0.1:{target.port}" or not __debug__):
        raise RuntimeError("Requires the disposable loopback instance")
    with ThreadingHTTPServer(("127.0.0.1", 0), Relay) as relay, tempfile.TemporaryDirectory() as folder:
        relay.origin = origin
        relay.loss = 0
        relay.interrupt = False
        relay.writes = []
        server = threading.Thread(target=relay.serve_forever, daemon=True)
        server.start()
        try:
            asyncio.run(exercise(relay, folder))
        finally:
            relay.shutdown()
            server.join()


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:
        def diagnostic(error):
            if isinstance(error, BaseExceptionGroup):
                return diagnostic(error.exceptions[0])
            if isinstance(error, AssertionError) and error.args and isinstance(error.args[0], tuple):
                record = error.args[0]
                if isinstance(record[0], str) and record[0].isidentifier() and isinstance(record[-1], str):
                    print("step", record[0], record[-1].upper(), file=sys.stderr, flush=True)
                    return
            frame = traceback.extract_tb(error.__traceback__)[-1]
            print("step", f"line_{frame.lineno}", type(error).__name__.upper(), file=sys.stderr, flush=True)
        diagnostic(exc)
        raise SystemExit(1) from None
