from typing import Any, Literal
from uuid import UUID

from mcp.server.fastmcp import FastMCP
from mcp.types import ToolAnnotations
from pydantic import BaseModel, ConfigDict, StrictBool

from hg_mcp.client import HgClient


class OutboundHook(BaseModel):
    model_config = ConfigDict(extra="forbid")
    hook_id: UUID


def register(server: FastMCP, client: HgClient) -> None:
    @server.tool(annotations=ToolAnnotations(readOnlyHint=False))
    async def start_run(
        project_id: UUID,
        flow_canonical_name: str,
        feature_request: str,
        publish_mode: Literal["branch", "direct_push", "pr", "local"] | None = None,
        gate_mode: Literal["skip_all_gates", "require_all_gates", "require_po_gates_only"] | None = None,
        ai_session_mode: Literal["shared_run_session", "isolated_attempt_sessions"] | None = None,
        work_branch: str | None = None,
        env: dict[str, Any] | None = None,
        outbound_hooks: list[OutboundHook] | None = None,
        debug_mode: StrictBool | None = None,
        repository_aliases: list[str] | None = None,
        repository_alias_mapping: dict[str, str] | None = None,
        flow_repository_alias: str | None = None,
        repository_branch_overrides: dict[str, str] | None = None,
        run_model: str | None = None,
        external_gate_bindings: dict[str, str] | None = None,
    ) -> dict[str, Any]:
        """Start a new run for a project from list_projects and a flow from list_flows.

        Describe the work in feature_request. Set publication mode, work branch, repository
        aliases and branch overrides for Git delivery. Gate and AI session modes control
        approvals and context. Use approved env values, outbound hook IDs, external gate
        bindings, run model and debug settings only when needed. A run can change Git,
        invoke agents and send hooks. If the reply is lost, check list_runs and get_run.
        A new call can create a duplicate. Never repeat it automatically.
        """
        body = {
            "project_id": str(project_id),
            "flow_canonical_name": flow_canonical_name,
            "feature_request": feature_request,
            "publish_mode": publish_mode,
            "gate_mode": gate_mode,
            "ai_session_mode": ai_session_mode,
            "work_branch": work_branch,
            "env": env,
            "outbound_hooks": [item.model_dump(mode="json") for item in outbound_hooks]
            if outbound_hooks is not None else None,
            "debug_mode": debug_mode,
            "repository_aliases": repository_aliases,
            "repository_alias_mapping": repository_alias_mapping,
            "flow_repository_alias": flow_repository_alias,
            "repository_branch_overrides": repository_branch_overrides,
            "run_model": run_model,
            "external_gate_bindings": external_gate_bindings,
        }
        return await client.send_command("/runs/launch", {k: v for k, v in body.items() if v is not None})
