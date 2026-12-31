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
