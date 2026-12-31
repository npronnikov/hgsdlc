from typing import Any
from uuid import UUID

from mcp.server.fastmcp import FastMCP
from mcp.types import ToolAnnotations

from hg_mcp.client import HgClient
from hg_mcp.tools.catalog import PageSize


def register(server: FastMCP, client: HgClient) -> None:
    @server.tool(annotations=ToolAnnotations(readOnlyHint=True))
    async def list_gate_inbox(
        project_id: UUID | None = None, limit: PageSize = 25, cursor: str | None = None,
    ) -> dict[str, Any]:
        """Find gates currently assigned to you. Optionally narrow to a project from list_projects.

        Use next_cursor with the same project filter. Read get_gate by gate_id before acting.
        """
        return await client.get_json(
            "/gates/inbox", project_id=str(project_id) if project_id else None, limit=limit, cursor=cursor,
        )

    @server.tool(annotations=ToolAnnotations(readOnlyHint=True))
    async def get_gate(gate_id: UUID) -> dict[str, Any]:
        """Read a specific gate opening from list_gate_inbox or get_run.current_gate.

        Check allowed_actions, gate_version and the input, clarification or approval form.
        Use visible files from this card only. After HTTP 202 check get_gate and get_run
        for the resulting state. A new command may duplicate a previous request.
        """
        return await client.get_json(f"/gates/{gate_id}")
