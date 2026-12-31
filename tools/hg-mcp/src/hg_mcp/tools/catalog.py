from typing import Annotated, Any

from mcp.server.fastmcp import FastMCP
from mcp.types import ToolAnnotations
from pydantic import Field

from hg_mcp.client import HgClient

PageSize = Annotated[int, Field(ge=1, le=100)]


def register(server: FastMCP, client: HgClient) -> None:
    @server.tool(annotations=ToolAnnotations(readOnlyHint=True))
    async def list_projects(
        search: str | None = None, limit: PageSize = 25, cursor: str | None = None
    ) -> dict[str, Any]:
        """Find visible project IDs, repository aliases and suggested actions.

        For another page pass next_cursor with the same search. HG checks permissions
        again when you act on a project.
        """
        return await client.get_json("/projects", search=search, limit=limit, cursor=cursor)
