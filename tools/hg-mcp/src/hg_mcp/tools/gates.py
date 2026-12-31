from pathlib import PureWindowsPath
from typing import Annotated, Any
from urllib.parse import unquote
from uuid import UUID

from mcp.server.fastmcp import FastMCP
from mcp.types import ToolAnnotations
from pydantic import Field

from hg_mcp.client import HgClient
from hg_mcp.errors import HgError
from hg_mcp.tools.catalog import PageSize

Version = Annotated[int, Field(ge=0, strict=True)]


def check_workspace_path(path: str) -> None:
    for candidate in (path, unquote(path)):
        if (PureWindowsPath(candidate).anchor or "\\" in candidate or "\x00" in candidate
                or any(segment in {"", ".", ".."} for segment in candidate.split("/"))):
            raise HgError("INVALID_ARGUMENT", "Выберите относительный путь из list_gate_changes.")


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

    @server.tool(annotations=ToolAnnotations(readOnlyHint=True))
    async def list_gate_changes(
        gate_id: UUID, limit: PageSize = 25, cursor: str | None = None,
    ) -> dict[str, Any]:
        """List visible repository and run-scope changes for an opening from get_gate.

        Pass next_cursor to continue. Select the full workspace path and the matching
        repository's review_head_sha for get_gate_diff. Keep the gate_version for
        working tree files and run-scope changes.
        """
        return await client.get_json(f"/gates/{gate_id}/changes", limit=limit, cursor=cursor)

    @server.tool(annotations=ToolAnnotations(readOnlyHint=True))
    async def get_gate_diff(
        gate_id: UUID, path: str, review_head_sha: str, expected_gate_version: Version | None = None,
    ) -> dict[str, Any]:
        """Read a patch by exact path from list_gate_changes, including its repository prefix.

        Pass the selected repository's review_head_sha or an empty string for run scope.
        Include expected_gate_version for working tree or run-scope changes. On a conflict
        refresh list_gate_changes. A truncated patch is insufficient for an automatic vote.
        """
        check_workspace_path(path)
        if not review_head_sha and expected_gate_version is None:
            raise HgError("INVALID_ARGUMENT", "Для файла уровня Run укажите expected_gate_version.")
        return await client.get_json(
            f"/gates/{gate_id}/diff", path=path, review_head_sha=review_head_sha,
            expected_gate_version=expected_gate_version,
        )
