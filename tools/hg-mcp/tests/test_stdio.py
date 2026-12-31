import json
import subprocess
import sys
from pathlib import Path
from uuid import uuid4
from contextlib import asynccontextmanager

import httpx
import pytest
from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client
from mcp.server.fastmcp.exceptions import ToolError
from mcp.shared.memory import create_connected_server_and_client_session

from hg_mcp.client import HgClient
from hg_mcp.server import build_server


@asynccontextmanager
async def hg_session(key: str):
    params = StdioServerParameters(
        command=str(Path(sys.executable).with_name("hg-mcp")),
        env={"HG_BASE_URL": "http://127.0.0.1:1", "HG_API_KEY": key},
    )
    async with stdio_client(params) as (reader, writer):
        async with ClientSession(reader, writer) as session:
            await session.initialize()
            yield session


async def test_offline_listing():
    async with hg_session("fixture-key") as session:
        response = await session.list_tools()
        assert "list_projects" in {item.name for item in response.tools}
        assert len({item.name for item in response.tools}) == len(response.tools) == 23
        assert "fixture-key" not in response.model_dump_json()


async def test_missing_key():
    async with hg_session("") as session:
        assert (await session.list_tools()).tools
        result = await session.call_tool("list_projects", {})
        assert result.isError
        assert "CONFIG_MISSING" in result.content[0].text


async def test_artifact_protocol_never_uses_header_as_path(mock_hg, monkeypatch, tmp_path):
    root = tmp_path / "downloads"
    root.mkdir()
    monkeypatch.setenv("HG_DOWNLOAD_DIR", str(root))
    statuses = iter([409, 200])

    def handler(request):
        if request.url.path.endswith("/projects"):
            return httpx.Response(200, json={"data": {"items": [], "next_cursor": None}})
        status = next(statuses)
        if status == 409:
            return httpx.Response(409, json={"error": {"code": "ARTIFACT_VERSION_MISMATCH"}})
        return httpx.Response(200, content=b"raw bytes", headers={
            "Content-Disposition": "attachment; filename*=UTF-8''..%2F..%2F%D0%B4.bin",
        })

    mock_hg(handler)
    args = {
        "gate_id": str(uuid4()), "artifact_version_id": str(uuid4()),
        "expected_gate_version": 1, "mode": "download",
    }
    async with create_connected_server_and_client_session(build_server()) as session:
        denied = await session.call_tool("get_artifact", args)
        assert denied.isError and denied.structuredContent["code"] == "ARTIFACT_VERSION_MISMATCH"
        assert "get_gate" in denied.structuredContent["message"]
        assert not list(root.iterdir())
        saved = await session.call_tool("get_artifact", {**args, "expected_gate_version": 2})
        assert not saved.isError
        file = Path(saved.structuredContent["path"])
        assert file.parent.parent == root and file.name.endswith("д.bin")
        assert file.read_bytes() == b"raw bytes"
        assert "raw bytes" not in saved.model_dump_json()
        monkeypatch.delenv("HG_DOWNLOAD_DIR")
        disabled = await session.call_tool("get_artifact", args)
        assert disabled.isError and disabled.structuredContent["code"] == "DOWNLOAD_DIR_REQUIRED"


def test_stdout_contains_only_protocol_messages():
    messages = [
        {"id": 1, "method": "initialize", "params": {
            "protocolVersion": "2025-06-18", "capabilities": {},
            "clientInfo": {"name": "test", "version": "1"},
        }},
        {"method": "notifications/initialized"},
        {"id": 2, "method": "tools/list"},
    ]
    payload = "".join(json.dumps({"jsonrpc": "2.0", **msg}) + "\n" for msg in messages)
    process = subprocess.run(
        [str(Path(sys.executable).with_name("hg-mcp"))], input=payload, text=True,
        capture_output=True, timeout=20, check=True, env={},
    )
    replies = [json.loads(line) for line in process.stdout.splitlines()]
    assert [reply["id"] for reply in replies] == [1, 2]
    assert all(reply["jsonrpc"] == "2.0" for reply in replies)
    assert replies[1]["result"]["tools"]


async def test_data_and_headers(mock_hg):
    data = {"items": [{"name": "HG"}], "next_cursor": None}

    def handler(request):
        assert request.url.path == "/api/external/v1/projects"
        assert request.headers["Authorization"] == "ApiKey fixture-key"
        assert request.headers["Accept"] == "application/json"
        return httpx.Response(200, json={"data": data})

    mock_hg(handler)
    async with create_connected_server_and_client_session(build_server()) as session:
        result = await session.call_tool("list_projects", {})
        assert not result.isError
        assert result.structuredContent == data


@pytest.mark.parametrize(("status", "code"), [
    (401, "HG_HTTP_401"), (403, "USER_KEY_REQUIRED"), (502, "HG_HTTP_502"),
    (None, "HG_RESPONSE_ERROR"), (302, "HG_HTTP_302"),
])
async def test_safe_errors(status, code, mock_hg, capsys):
    def handler(request):
        if status is None:
            raise httpx.ReadTimeout("fixture-key", request=request)
        return httpx.Response(status, text="<html>fixture-key</html>", headers={"Location": "/other"})

    mock_hg(handler)
    async with create_connected_server_and_client_session(build_server()) as session:
        result = await session.call_tool("list_projects", {})
        assert result.isError
        assert code in result.content[0].text
        assert result.structuredContent["code"] == code
        assert result.structuredContent["retryable"] == (status is None)
        output = result.model_dump_json() + capsys.readouterr().err
        for forbidden in ("fixture-key", "Authorization", "<html>"):
            assert forbidden not in output


async def test_preflight_cached_only_for_verified_configuration(mock_hg, monkeypatch):
    requests = []

    def handler(request):
        requests.append(request.url.raw_path)
        if request.headers["Authorization"] == "ApiKey system":
            return httpx.Response(403)
        return httpx.Response(200, json={"data": {"items": []}})

    mock_hg(handler)
    client = HgClient()
    await client.get_json("/flows")
    await client.get_json("/flows")
    monkeypatch.setenv("HG_API_KEY", "system")
    with pytest.raises(ToolError, match="USER_KEY_REQUIRED"):
        await client.get_json("/flows")
    assert requests == [
        b"/api/external/v1/projects?limit=1",
        b"/api/external/v1/flows",
        b"/api/external/v1/flows",
        b"/api/external/v1/projects?limit=1",
    ]


async def test_reject_extra_arguments_without_logging_values(mock_hg, capsys):
    def reject_request(request):
        pytest.fail("validation must precede preflight")

    mock_hg(reject_request)
    async with create_connected_server_and_client_session(build_server()) as session:
        for arguments in ({"api_key": "sensitive-field"}, {"limit": "sensitive-field"}):
            result = await session.call_tool("list_projects", arguments)
            assert result.isError and result.structuredContent["code"] == "INVALID_ARGUMENT"
            assert "sensitive-field" not in result.model_dump_json() + capsys.readouterr().err
