import json
from uuid import UUID, uuid4

import httpx
import pytest
from mcp.shared.memory import create_connected_server_and_client_session

from hg_mcp.server import build_server


def launch_request():
    return {"project_id": str(uuid4()), "flow_canonical_name": "fix", "feature_request": "Проверка"}


async def test_launch_preserves_optional_fields(mock_hg):
    request = {
        **launch_request(),
        "debug_mode": False,
        "publish_mode": "local",
        "gate_mode": "require_all_gates",
        "ai_session_mode": "isolated_attempt_sessions",
        "work_branch": "work",
        "env": {"TEST": False},
        "outbound_hooks": [{"hook_id": str(uuid4())}],
        "repository_aliases": [],
        "repository_alias_mapping": {},
        "flow_repository_alias": "main",
        "repository_branch_overrides": {"main": "release/1"},
        "run_model": "model",
        "external_gate_bindings": {},
    }
    data = {"run_id": str(uuid4()), "status": "RUNNING", "resource_version": 1}
    calls = []

    def handler(http):
        calls.append(http.method)
        if http.method == "GET":
            assert http.url.path == "/api/external/v1/projects"
            return httpx.Response(200, json={"data": {"items": [], "next_cursor": None}})
        assert http.url.path == "/api/external/v1/runs/launch"
        assert UUID(http.headers["Idempotency-Key"]).version == 4
        assert json.loads(http.content) == request
        return httpx.Response(201, json={"data": data})

    mock_hg(handler)
    async with create_connected_server_and_client_session(build_server()) as session:
        tools = {t.name: t for t in (await session.list_tools()).tools}
        assert "start_run" in tools
        launch = tools["start_run"]
        assert set(launch.inputSchema["properties"]) == set(request)
        assert set(launch.inputSchema["required"]) == set(launch_request())
        assert launch.annotations.readOnlyHint is False
        result = await session.call_tool("start_run", request)
        assert not result.isError and result.structuredContent == data
        assert calls == ["GET", "POST"]


async def test_launch_local_rejections(mock_hg, capsys):
    def handler(request):
        pytest.fail("No network calls for invalid parameters")

    mock_hg(handler)
    async with create_connected_server_and_client_session(build_server()) as session:
        for extra in (
            {"request_id": "foreign"}, {"idempotency_key": "user-controlled"},
            {"pr_commit_strategy": "auto"}, {"project_id": "not-a-uuid"},
            {"publish_mode": "invalid"}, {"outbound_hooks": [{"hook_id": str(uuid4()), "secret": "value"}]},
        ):
            result = await session.call_tool("start_run", {**launch_request(), **extra})
            assert result.isError and result.structuredContent["code"] == "INVALID_ARGUMENT"
            assert "user-controlled" not in result.model_dump_json() + capsys.readouterr().err
        result = await session.call_tool("list_flows", {"project_id": str(uuid4())})
        assert result.isError and result.structuredContent["code"] == "INVALID_ARGUMENT"


@pytest.mark.parametrize(("status", "code"), [
    (401, "HG_HTTP_401"), (403, "USER_KEY_REQUIRED"), (503, "HG_HTTP_503"),
])
async def test_first_launch_requires_verified_user(mock_hg, status, code):
    methods = []

    def handler(request):
        methods.append(request.method)
        assert request.url.path == "/api/external/v1/projects"
        assert dict(request.url.params) == {"limit": "1"}
        return httpx.Response(status)

    mock_hg(handler)
    async with create_connected_server_and_client_session(build_server()) as session:
        assert (await session.list_tools()).tools
        assert not methods
        result = await session.call_tool("start_run", launch_request())
        assert result.isError and result.structuredContent["code"] == code
    assert methods == ["GET"] * (3 if status == 503 else 1)


@pytest.mark.parametrize("with_gate", [False, True])
async def test_run_filters_and_subpages(mock_hg, with_gate):
    calls = []
    project = str(uuid4())
    run = str(uuid4())
    data = {"items": [{"run_id": run}], "next_cursor": None}
    snapshot = {
        "run_id": run, "project_id": project, "resource_version": 1, "current_node_id": "build",
        "status": "RUNNING", "current_gate": None,
        "attempts": [{"node_id": "build", "node_execution_id": str(uuid4()), "attempt_no": n,
                      "status": "RUNNING", "current_line": n == 2, "started_at": None, "finished_at": None}
                     for n in (1, 2)],
        "next_attempts_cursor": None, "next_artifacts_cursor": None, "external_gates": [], "error": None,
        "artifacts": [], "snapshot_changed": False,
    }

    if with_gate:
        snapshot["current_gate"] = {
            "gate_id": str(uuid4()), "gate_version": 7, "kind": "HUMAN_APPROVAL", "state": "OPEN",
            "node_execution_id": snapshot["attempts"][1]["node_execution_id"],
            "approval": {"artifacts": [
                {"artifact_version_id": str(uuid4()), "filename": "report.md", "size_bytes": None},
                {"artifact_version_id": str(uuid4()), "filename": "empty", "size_bytes": 0},
            ]},
        }

    def handler(request):
        if request.url.path.endswith("/projects"):
            return httpx.Response(200, json={"data": {"items": [], "next_cursor": None}})
        calls.append((request.url.path, dict(request.url.params)))
        result = data if request.url.path.endswith("/runs") else snapshot
        return httpx.Response(200, json={"data": result if result is data else {**result, "env": "private"}})

    mock_hg(handler)
    filters = {"created_by": "me", "status": "RUNNING", "search": "build", "cursor": "page", "limit": 1}
    cursors = {"attempts_cursor": "older", "artifacts_cursor": "files"}
    async with create_connected_server_and_client_session(build_server()) as session:
        result = await session.call_tool("list_runs", {"project_id": project, **filters})
        assert not result.isError and result.structuredContent == data
        result = await session.call_tool("get_run", {"run_id": run, **cursors})
        assert not result.isError and result.structuredContent == snapshot
        invalid = await session.call_tool("list_runs", {"project_id": project, "created_by": "admin"})
        assert invalid.isError
        assert (await session.call_tool("get_run", {"run_id": "../projects"})).isError
    assert calls == [
        (f"/api/external/v1/projects/{project}/runs", {**filters, "limit": "1"}),
        (f"/api/external/v1/runs/{run}", cursors),
    ]


async def test_events_cursor_order_after_restart(mock_hg):
    calls = []
    project = str(uuid4())
    run = str(uuid4())
    identifiers = [str(uuid4()), str(uuid4())]

    def handler(request):
        path = request.url.path
        if path.endswith("/projects"):
            return httpx.Response(200, json={"data": {"items": [], "next_cursor": None}})
        calls.append((path, dict(request.url.params)))
        if path.endswith("/runs"):
            return httpx.Response(200, json={"data": {"items": [{"run_id": run}], "next_cursor": None}})
        index = 1 if request.url.params.get("cursor") else 0
        data = {"items": [{"event_id": identifiers[index]}], "next_cursor": None if index else "next"}
        return httpx.Response(200, json={"data": data})

    mock_hg(handler)
    async with create_connected_server_and_client_session(build_server()) as session:
        first = await session.call_tool("list_run_events", {"run_id": run, "limit": 1})
        assert not first.isError
        assert first.structuredContent["items"][0]["event_id"] == identifiers[0]
    async with create_connected_server_and_client_session(build_server()) as session:
        visible = await session.call_tool("list_runs", {"project_id": project, "created_by": "me"})
        assert not visible.isError
        selected = visible.structuredContent["items"][0]["run_id"]
        second = await session.call_tool("list_run_events", {
            "run_id": selected, "limit": 1, "cursor": first.structuredContent["next_cursor"],
        })
        assert not second.isError
        assert second.structuredContent == {"items": [{"event_id": identifiers[1]}], "next_cursor": None}
    assert calls == [
        (f"/api/external/v1/runs/{run}/events", {"limit": "1"}),
        (f"/api/external/v1/projects/{project}/runs", {"created_by": "me", "limit": "25"}),
        (f"/api/external/v1/runs/{run}/events", {"limit": "1", "cursor": "next"}),
    ]


async def test_log_positions_are_opaque(mock_hg):
    run, execution = str(uuid4()), str(uuid4())
    queries = []
    parts = [
        {"content": "Шаг 1", "running": True, "next_offset": 11},
        {"content": "", "running": True, "next_offset": 11},
        {"content": "готов", "running": False, "next_offset": 26},
    ]

    def handler(request):
        if request.url.path.endswith("/projects"):
            return httpx.Response(200, json={"data": {"items": [], "next_cursor": None}})
        assert request.url.path == f"/api/external/v1/runs/{run}/nodes/{execution}/log"
        queries.append(dict(request.url.params))
        return httpx.Response(200, json={"data": parts[len(queries)-1]})

    mock_hg(handler)
    args = {"run_id": run, "node_execution_id": execution, "source": "stderr"}
    async with create_connected_server_and_client_session(build_server()) as session:
        for part in parts:
            result = await session.call_tool("get_log", args)
            assert not result.isError and result.structuredContent == part
            args["offset"] = result.structuredContent["next_offset"]
        for invalid in ({"source": "../workspace"}, {"offset": -1}, {"offset": True}):
            assert (await session.call_tool("get_log", {**args, **invalid})).isError
    assert queries == [{"source": "stderr", "offset": value} for value in ("0", "11", "11")]


async def test_invalid_cancel_id_never_reaches_hg(mock_hg):
    def unexpected(request):
        pytest.fail("invalid run_id reached HTTP")

    mock_hg(unexpected)
    async with create_connected_server_and_client_session(build_server()) as session:
        for args in ({}, {"run_id": "bad-id"}, {"run_id": str(uuid4()), "project_id": str(uuid4())}):
            reply = await session.call_tool("cancel_run", args)
            assert reply.isError and reply.structuredContent["code"] == "INVALID_ARGUMENT"


@pytest.mark.parametrize("state", ["CANCELLED", "FAILED", "COMPLETED"])
async def test_cancel_returns_actual_final_state(mock_hg, state):
    run_id = str(uuid4())
    data = {"run_id": run_id, "status": state}

    def handler(request):
        if request.url.path.endswith("/projects"):
            return httpx.Response(200, json={"data": {"items": [], "next_cursor": None}})
        assert request.url.path == f"/api/external/v1/runs/{run_id}/cancel"
        return httpx.Response(200, json={"data": data})

    mock_hg(handler)
    async with create_connected_server_and_client_session(build_server()) as session:
        reply = await session.call_tool("cancel_run", {"run_id": run_id})
        assert not reply.isError and reply.structuredContent == data


@pytest.mark.parametrize("failure", ["timeout", "503", "wrong_id", "missing_status", "wrong_status"])
async def test_cancel_uncertain_outcome_sends_one_post(mock_hg, failure):
    run_id = str(uuid4())
    sent = []

    def handler(request):
        if request.url.path.endswith("/projects"):
            return httpx.Response(200, json={"data": {"items": [], "next_cursor": None}})
        sent.append(request.method)
        if failure == "timeout":
            raise httpx.ReadTimeout("lost", request=request)
        if failure == "503":
            return httpx.Response(503)
        data = {"run_id": run_id, "status": "STOPPING"}
        if failure == "wrong_id":
            data["run_id"] = str(uuid4())
        elif failure == "missing_status":
            del data["status"]
        else:
            data["status"] = "CANCELLED"
        return httpx.Response(202, json={"data": data})

    mock_hg(handler)
    async with create_connected_server_and_client_session(build_server()) as session:
        reply = await session.call_tool("cancel_run", {"run_id": run_id})
        assert reply.isError and reply.structuredContent["code"] == "OUTCOME_UNKNOWN"
        assert not reply.structuredContent["retryable"]
        assert "get_run" in reply.structuredContent["message"]
    assert sent == ["POST"]
