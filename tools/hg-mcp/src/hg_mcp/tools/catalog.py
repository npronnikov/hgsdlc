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

    @server.tool(annotations=ToolAnnotations(readOnlyHint=True))
    async def list_flows(
        search: str | None = None, limit: PageSize = 25, cursor: str | None = None
    ) -> dict[str, Any]:
        """Find published flows in the shared catalog. Use flow_canonical_name in start_run.

        Choose the project separately when launching. Pass next_cursor with the same search
        to continue browsing.
        """
        return await client.get_json("/flows", search=search, limit=limit, cursor=cursor)

    @server.tool(annotations=ToolAnnotations(readOnlyHint=True))
    async def list_skills(
        search: str | None = None, limit: PageSize = 25, cursor: str | None = None
    ) -> dict[str, Any]:
        """List current published skill versions in the shared catalog, without instruction bodies.

        Pass next_cursor with the same search to continue browsing.
        """
        return await client.get_json("/skills", search=search, limit=limit, cursor=cursor)

    @server.tool(annotations=ToolAnnotations(readOnlyHint=True))
    async def list_subagents(
        search: str | None = None, limit: PageSize = 25, cursor: str | None = None
    ) -> dict[str, Any]:
        """List current published subagent versions in the shared catalog, without instruction bodies.

        Pass next_cursor with the same search to continue browsing.
        """
        return await client.get_json("/subagents", search=search, limit=limit, cursor=cursor)

    @server.tool(annotations=ToolAnnotations(readOnlyHint=True))
    async def list_rules(
        search: str | None = None, limit: PageSize = 25, cursor: str | None = None
    ) -> dict[str, Any]:
        """Find global rule templates (kind=template) by provider and target file.

        Templates have no version and contain no project-specific rules. Pass next_cursor
        with the same search to continue browsing.
        """
        return await client.get_json("/rules", search=search, limit=limit, cursor=cursor)
