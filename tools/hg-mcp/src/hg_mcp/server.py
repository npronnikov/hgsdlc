import json
import logging

import httpx
from mcp.server.fastmcp import FastMCP
from mcp.server.fastmcp.exceptions import ToolError
from mcp.types import CallToolResult, TextContent

from hg_mcp.client import HgClient
from hg_mcp.errors import HgError
from hg_mcp.tools import artifacts, catalog, gates, review, runs


def result(data: dict, *, error: bool = False) -> CallToolResult:
    text = json.dumps(data, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
    return CallToolResult(
        isError=error, structuredContent=data, content=[TextContent(type="text", text=text)],
    )


class HgServer(FastMCP):
    async def call_tool(self, name: str, arguments: dict) -> CallToolResult:
        # FastMCP's default argument model silently drops extra top-level fields.
        tool = self._tool_manager.get_tool(name)
        invalid = HgError("INVALID_ARGUMENT", "Проверьте параметры инструмента.")
        if tool is None or arguments.keys() - tool.parameters["properties"].keys():
            return result(invalid.details, error=True)
        try:
            data = await self._tool_manager.call_tool(name, arguments, context=self.get_context())
            return result(data)
        except ToolError as error:
            # FastMCP wraps domain and validation failures, including potentially sensitive values.
            if isinstance(error.__cause__, HgError):
                return result(error.__cause__.details, error=True)
            return result(invalid.details, error=True)


def build_server(*, transport: httpx.AsyncBaseTransport | None = None) -> FastMCP:
    server = HgServer("HG SDLC", log_level="WARNING")
    client = HgClient(transport=transport)
    catalog.register(server, client)
    runs.register(server, client)
    artifacts.register(server, client)
    gates.register(server, client)
    review.register(server, client)
    return server


def main() -> None:
    logging.getLogger("httpx").setLevel(logging.WARNING)
    build_server().run(transport="stdio")


if __name__ == "__main__":
    main()
