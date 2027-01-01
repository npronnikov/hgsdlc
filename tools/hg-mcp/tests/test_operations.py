import json
from pathlib import Path
from uuid import UUID, uuid4

import httpx
import pytest
from mcp.server.fastmcp.exceptions import ToolError
from mcp.shared.memory import create_connected_server_and_client_session

from hg_mcp.client import HgClient
from hg_mcp.operations import command_payload, command_result
from hg_mcp.server import build_server

LAUNCH = "/runs/launch"
PAYLOAD = {"feature_request": "Проверка", "env": {"test": "private-value"}}


def launch_server(handler):
    client = HgClient(transport=httpx.MockTransport(handler))
    server = build_server()

    @server.tool()
    async def launch_fixture() -> dict:
        return await client.send_command(LAUNCH, PAYLOAD)

    return server


def preflight(request):
    assert request.method == "GET"
    assert request.url.path == "/api/external/v1/projects"
    assert dict(request.url.params) == {"limit": "1"}
    return httpx.Response(200, json={"data": {"items": [], "next_cursor": None}})


async def test_lost_launch_response(mock_hg):
    sent = []
    created = {}

    def handler(request):
        if request.method == "GET":
            return preflight(request)
        assert request.url.path == "/api/external/v1/runs/launch"
        key = request.headers["Idempotency-Key"]
        assert UUID(key).version == 4
        sent.append((key, request.content, request.headers["Authorization"], request.url))
        run_id = created.setdefault(key, str(uuid4()))
        if len(sent) == 1:
            raise httpx.ReadTimeout("response lost", request=request)
        return httpx.Response(201, json={"data": {"run_id": run_id}})

    server = launch_server(handler)
    async with create_connected_server_and_client_session(server) as session:
        first = await session.call_tool("launch_fixture", {})
        assert not first.isError
        assert first.structuredContent == {"run_id": created[sent[0][0]]}
        assert len(sent) == 2 and sent[0] == sent[1]
        assert json.loads(sent[0][1]) == PAYLOAD
        assert sent[0][2] == "ApiKey fixture-key"
        second = await session.call_tool("launch_fixture", {})
        assert not second.isError
        assert second.structuredContent != first.structuredContent
        assert len(sent) == 3 and len(created) == 2


@pytest.mark.parametrize(("status", "code", "attempts"), [
    (400, "HG_HTTP_400", 1), (401, "HG_HTTP_401", 1), (403, "HG_HTTP_403", 1),
    (409, "GATE_VERSION_CONFLICT", 1), (201, "OUTCOME_UNKNOWN", 1),
    (503, "OUTCOME_UNKNOWN", 2), (None, "OUTCOME_UNKNOWN", 2),
])
async def test_safe_failure(mock_hg, status, code, attempts, capsys, caplog):
    sent = []

    def handler(request):
        if request.method == "GET":
            return preflight(request)
        sent.append((request.headers["Idempotency-Key"], request.content))
        if status is None:
            raise httpx.ReadTimeout("fixture-key", request=request)
        if status == 201:
            return httpx.Response(201, text="<html>fixture-key</html>")
        return httpx.Response(status, json={"error": {
            "code": "GATE_VERSION_CONFLICT", "message": "fixture-key",
            "details": {"env": "private-value", "field": "project_id"},
        }})

    async with create_connected_server_and_client_session(launch_server(handler)) as session:
        result = await session.call_tool("launch_fixture", {})
        assert result.isError
        error = result.structuredContent
        assert error["code"] == code
        assert error["retryable"] is False
        assert json.loads(result.content[0].text) == error
        if status == 400:
            assert "project_id" in error["message"]
        if code == "OUTCOME_UNKNOWN":
            assert "list_runs" in error["message"] and "get_run" in error["message"]
        output = result.model_dump_json() + capsys.readouterr().err + caplog.text
        for secret in ("fixture-key", "private-value", "<html>"):
            assert secret not in output
    assert len(sent) == attempts and len(set(sent)) == 1


async def test_accepted_command_is_never_polled_or_repeated(mock_hg):
    calls = []

    def handler(request):
        calls.append(request.method)
        if request.method == "GET":
            return preflight(request)
        return httpx.Response(202, json={"data": {"run_id": "r", "gate_id": "g"}})

    client = HgClient(transport=httpx.MockTransport(handler))
    result = await client.send_command("/gates/g/submit-input", {})
    assert result["gate_id"] == "g" and result["run_id"] == "r"
    assert result["accepted"]
    assert "get_gate" in result["message"] and "get_run" in result["message"]
    assert calls == ["GET", "POST"]


def test_gate_acceptance_still_requires_gate_id():
    with pytest.raises(ToolError, match="OUTCOME_UNKNOWN"):
        command_result("/gates/g/approve", 202, {"run_id": str(uuid4()), "status": "STOPPING"})


async def test_revocation_between_attempts(mock_hg):
    calls = []

    def handler(request):
        if request.method == "GET":
            return preflight(request)
        calls.append(request.headers["Idempotency-Key"])
        if len(calls) == 1:
            raise httpx.ReadTimeout("committed")
        return httpx.Response(401, json={"data": {"run_id": "private-id"}})

    async with create_connected_server_and_client_session(launch_server(handler)) as session:
        result = await session.call_tool("launch_fixture", {})
        assert result.isError
        assert result.structuredContent["code"] == "HG_HTTP_401"
        assert "private-id" not in result.model_dump_json()
    assert len(calls) == 2 and calls[0] == calls[1]


async def test_restart_after_lost_tool_result_starts_no_command(mock_hg):
    calls = []

    def handler(request):
        if request.method == "GET":
            return preflight(request)
        calls.append(request.headers["Idempotency-Key"])
        return httpx.Response(201, json={"data": {"run_id": str(uuid4())}})

    async with create_connected_server_and_client_session(launch_server(handler)) as session:
        await session.call_tool("launch_fixture", {})  # Simulate the agent discarding the reply.
    assert len(calls) == 1
    async with create_connected_server_and_client_session(launch_server(handler)) as session:
        await session.list_tools()
        assert len(calls) == 1
        await session.call_tool("launch_fixture", {})
    assert len(calls) == 2 and calls[0] != calls[1]


async def test_unprotected_write_does_not_repeat(mock_hg):
    calls = []

    def handler(request):
        if request.method == "GET":
            return preflight(request)
        calls.append(request.method)
        raise httpx.ReadTimeout("response lost")

    client = HgClient(transport=httpx.MockTransport(handler))
    with pytest.raises(ToolError, match="OUTCOME_UNKNOWN"):
        await client.send_command(LAUNCH, PAYLOAD, protected=False)
    assert calls == ["POST"]


async def test_read_budget_and_retry_after(mock_hg, monkeypatch):
    sleeps = []

    async def record_sleep(delay):
        sleeps.append(delay)

    def handler(request):
        assert request.extensions["timeout"]["connect"] == 5
        assert request.extensions["timeout"]["read"] == 30
        return httpx.Response(503, headers={"Retry-After": "120"})

    monkeypatch.setattr("hg_mcp.client.asyncio.sleep", record_sleep)
    client = HgClient(transport=httpx.MockTransport(handler))
    with pytest.raises(ToolError, match="HG_HTTP_503"):
        await client.get_json("/projects")
    assert sleeps == [5, 5]


def test_transport_replay_does_not_change_operation():
    invocation = uuid4()
    assert command_payload(invocation, PAYLOAD) == command_payload(invocation, dict(reversed(list(PAYLOAD.items()))))
    assert command_payload(invocation, PAYLOAD) != command_payload(uuid4(), PAYLOAD)


@pytest.mark.parametrize("operation", [
    "start_run", "cancel_run", "submit_input", "answer_clarification", "approve", "request_rework",
    "start_review", "add_review_comment", "submit_review_decision",
])
async def test_system_is_rejected_before_first_command(operation, mock_hg):
    calls = []

    def handler(http):
        calls.append(http)
        return httpx.Response(403)

    descriptors = json.loads(Path(__file__).with_name("test_tools_snapshot.json").read_text(encoding="utf-8"))
    schema = next(tool["inputSchema"] for tool in descriptors if tool["name"] == operation)
    args = {
        "run_id": str(uuid4()), "project_id": str(uuid4()), "flow_canonical_name": "demo", "feature_request": "Test",
        "expected_gate_version": 1, "gate_id": str(uuid4()), "instruction": "Test",
        "artifacts": [{"artifact_key": "spec", "path": "spec.md", "scope": "run", "text": "Hi"}],
        "answers": {"confirm": False}, "reviewed_artifact_version_ids": [],
        "keep_changes": False, "expected_slot_version": 0, "body": "Check",
        "expected_cycle_version": 0, "verdict": "APPROVE",
    }
    mock_hg(handler)
    async with create_connected_server_and_client_session(build_server()) as session:
        refusal = await session.call_tool(operation, {field: args[field] for field in schema["required"]})
        assert refusal.isError and refusal.structuredContent["code"] == "USER_KEY_REQUIRED"
    assert [(req.method, req.url.path) for req in calls] == [("GET", "/api/external/v1/projects")]
