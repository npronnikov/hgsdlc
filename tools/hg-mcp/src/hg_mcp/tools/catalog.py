from typing import Any

from mcp.server.fastmcp import FastMCP

from hg_mcp.client import HgClient


def register(server: FastMCP, client: HgClient) -> None:
    @server.tool()
    async def list_projects(
        search: str | None = None, limit: int = 25, cursor: str | None = None
    ) -> dict[str, Any]:
        """List projects visible to this key and available actions for each project."""
        return await client.get_json("/projects", search=search, limit=limit, cursor=cursor)
