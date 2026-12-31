import httpx
import pytest
from mcp.shared.memory import create_connected_server_and_client_session

from hg_mcp.server import build_server


async def test_list_projects(mock_hg):
    calls = []
    data = {"items": [], "next_cursor": None}

    def handler(request):
        calls.append((request.method, request.url.path, dict(request.url.params)))
        return httpx.Response(200, json={"data": data})

    mock_hg(handler)
    server = build_server()
    async with create_connected_server_and_client_session(server) as session:
        projects = next(tool for tool in (await session.list_tools()).tools if tool.name == "list_projects")
        assert projects.annotations.readOnlyHint
        params = {"search": "tools + git", "limit": 1, "cursor": "abc_12"}
        result = await session.call_tool("list_projects", params)
        assert not result.isError
        assert result.structuredContent == data
        assert calls == [("GET", "/api/external/v1/projects", {**params, "limit": "1"})]

        result = await session.call_tool("list_projects", {})
        assert result.structuredContent == data
        assert calls[-1] == ("GET", "/api/external/v1/projects", {"limit": "25"})

        for limit in (0, 101):
            assert (await session.call_tool("list_projects", {"limit": limit})).isError
        assert len(calls) == 2

@pytest.mark.parametrize(("tool", "path", "name_field"), [
    ("list_flows", "/flows", "flow_canonical_name"),
    ("list_skills", "/skills", "canonical_name"),
    ("list_subagents", "/subagents", "canonical_name"),
])
async def test_global_catalog(tool, path, name_field, mock_hg):
    calls = []
    item = {
        name_field: "test",
        "title": "Test",
        "description": "Catalog sample",
        "status": "published",
        "version": "1.0.0",
        "tags": ["test"],
    }
    if tool == "list_flows":
        item["multirepository"] = True
    data = {"items": [item], "next_cursor": None}

    def handler(request):
        calls.append((request.method, request.url.path, dict(request.url.params)))
        if request.url.path.endswith("/projects"):
            return httpx.Response(200, json={"data": {"items": [], "next_cursor": None}})
        return httpx.Response(200, json={"data": data})

    mock_hg(handler)
    server = build_server()
    async with create_connected_server_and_client_session(server) as session:
        tools = {entry.name: entry for entry in (await session.list_tools()).tools}
        assert tool in tools
        assert set(tools[tool].inputSchema["properties"]) == {"search", "limit", "cursor"}
        assert tools[tool].annotations.readOnlyHint
        params = {"search": "test", "limit": 1, "cursor": "page2"}
        result = await session.call_tool(tool, params)
        assert not result.isError
        assert result.structuredContent == data
        assert calls == [
            ("GET", "/api/external/v1/projects", {"limit": "1"}),
            ("GET", "/api/external/v1" + path, {**params, "limit": "1"}),
        ]
