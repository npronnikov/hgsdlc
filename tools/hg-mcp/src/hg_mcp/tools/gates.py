from base64 import b64decode, b64encode
from pathlib import PureWindowsPath
from typing import Annotated, Any, Literal
from urllib.parse import unquote
from uuid import UUID

from mcp.server.fastmcp import FastMCP
from mcp.types import ToolAnnotations
from pydantic import BaseModel, ConfigDict, Field, StrictBool

from hg_mcp.client import HgClient
from hg_mcp.errors import HgError
from hg_mcp.tools.catalog import PageSize

Version = Annotated[int, Field(ge=0, strict=True)]
NonBlank = Annotated[str, Field(pattern=r"\S")]


class ReworkOptions(BaseModel):
    model_config = ConfigDict(extra="forbid")
    instruction: NonBlank
    keep_changes: StrictBool
    session_policy: Literal["new_session", "resume_previous_session"] | None = None
    reviewed_artifact_version_ids: list[UUID] | None = None
    review_comments_included: StrictBool | None = None
    expected_discussion_version: str | None = None
    manual_instruction: str | None = None
    selected_message_ids: list[UUID] | None = None
    selected_review_slot_ids: list[UUID] | None = None


class InputArtifact(BaseModel):
    model_config = ConfigDict(extra="forbid")

    artifact_key: str = Field(min_length=1)
    path: str = Field(min_length=1, description="Target path from input.contracts, relative to the HG workspace.")
    scope: Literal["run"]
    text: str | None = Field(default=None, description="UTF-8 text instead of content_base64.")
    content_base64: str | None = Field(default=None, description="Base64 bytes instead of text.")

    def as_request(self) -> dict[str, str]:
        check_workspace_path(self.path)
        if not self.path.strip() or ":" in self.path:
            raise HgError("INVALID_ARGUMENT", "Укажите путь артефакта из input.contracts.")
        if (self.text is None) == (self.content_base64 is None) or not self.artifact_key.strip():
            raise HgError("INVALID_ARGUMENT", "Укажите ключ и ровно один из text или content_base64.")
        if self.text is not None:
            encoded = b64encode(self.text.encode("utf-8")).decode("ascii")
        else:
            encoded = self.content_base64
            try:
                b64decode(encoded, validate=True)
            except ValueError:
                raise HgError("INVALID_ARGUMENT", "Проверьте content_base64.") from None
        if not encoded:
            raise HgError("INVALID_ARGUMENT", "Укажите непустое содержимое файла.")
        return {
            "artifact_key": self.artifact_key, "path": self.path, "scope": self.scope,
            "content_base64": encoded,
        }


def check_workspace_path(path: str) -> None:
    for candidate in (path, unquote(path)):
        if (PureWindowsPath(candidate).anchor or "\\" in candidate or "\x00" in candidate
                or any(segment in {"", ".", ".."} for segment in candidate.split("/"))):
            raise HgError("INVALID_ARGUMENT", "Укажите допустимый относительный путь из карточки или списка изменений.")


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

    @server.tool(annotations=ToolAnnotations(readOnlyHint=False, destructiveHint=False))
    async def submit_input(
        gate_id: UUID,
        expected_gate_version: Version,
        artifacts: Annotated[list[InputArtifact], Field(min_length=1)],
        comment: str | None = None,
    ) -> dict[str, Any]:
        """Submit human input files for an open gate. May write files and resume execution.

        Use gate_id and gate_version from get_gate and exactly the keys, target paths and
        scopes in input.contracts. Provide either text or content_base64 for each file.
        After HTTP 202 check get_gate and get_run for the actual transition. The worker
        can still reject the command. A new call may duplicate the original action.
        """
        if (len({file.artifact_key.strip() for file in artifacts}) != len(artifacts)
                or len({file.path for file in artifacts}) != len(artifacts)):
            raise HgError("INVALID_ARGUMENT", "Проверьте дубликаты artifact_key и path.")
        payload = {
            "expected_gate_version": expected_gate_version,
            "artifacts": [file.as_request() for file in artifacts],
        }
        if comment is not None:
            payload["comment"] = comment
        return await client.send_command(f"/gates/{gate_id}/submit-input", payload)

    @server.tool(annotations=ToolAnnotations(readOnlyHint=False, destructiveHint=False))
    async def answer_clarification(
        gate_id: UUID, expected_gate_version: Version, answers: dict[str, Any],
    ) -> dict[str, Any]:
        """Answer a clarification once, recording the decision and potentially resuming the run.

        Use gate_id and gate_version from get_gate. Follow clarification.original_form for
        answer keys and JSON types. Keep false and zero answers. If the reply is lost or
        HTTP 202 is received, check get_gate and get_run before any further action.
        A new call is a separate command.
        """
        return await client.send_command(f"/gates/{gate_id}/answer-clarification", {
            "expected_gate_version": expected_gate_version, "answers": answers,
        })

    @server.tool(annotations=ToolAnnotations(readOnlyHint=False, destructiveHint=False))
    async def approve(
        gate_id: UUID,
        expected_gate_version: Version,
        reviewed_artifact_version_ids: list[UUID],
        comment: str | None = None,
    ) -> dict[str, Any]:
        """Approve the exact reviewed files. This can advance the run and trigger publication.

        Use the gate ID and version from get_gate with the version IDs you reviewed in
        approval.artifacts. If a role vote is required, use submit_review_decision instead.
        On conflict refresh get_gate and repeat the review before choosing an action.
        After HTTP 202 check get_gate and get_run. Do not retry a write as a new call.
        """
        body = {
            "expected_gate_version": expected_gate_version,
            "reviewed_artifact_version_ids": [str(item) for item in reviewed_artifact_version_ids],
        }
        if comment is not None:
            body["comment"] = comment
        return await client.send_command(f"/gates/{gate_id}/approve", body)

    @server.tool(annotations=ToolAnnotations(readOnlyHint=False, destructiveHint=True))
    async def request_rework(
        gate_id: UUID,
        expected_gate_version: Version,
        instruction: NonBlank,
        keep_changes: StrictBool,
        session_policy: Literal["new_session", "resume_previous_session"] | None = None,
        comment: str | None = None,
        reviewed_artifact_version_ids: list[UUID] | None = None,
        review_comments_included: StrictBool | None = None,
        expected_discussion_version: str | None = None,
        manual_instruction: str | None = None,
        selected_message_ids: list[UUID] | None = None,
        selected_review_slot_ids: list[UUID] | None = None,
    ) -> dict[str, Any]:
        """Request changes at a gate. Setting keep_changes=false can discard work.

        Use the gate version, permitted session policy and reviewed file IDs from get_gate.
        Enter a nonempty instruction. To include a discussion, use its version and IDs
        from list_review_comments. A new call can duplicate a request or restart a step.
        After HTTP 202 check get_gate and get_run. Review new versions before acting.
        """
        if not instruction.strip():
            raise HgError("INVALID_ARGUMENT", "Укажите непустое задание на доработку.")
        options = ReworkOptions(
            instruction=instruction, keep_changes=keep_changes, session_policy=session_policy,
            reviewed_artifact_version_ids=reviewed_artifact_version_ids,
            review_comments_included=review_comments_included,
            expected_discussion_version=expected_discussion_version, manual_instruction=manual_instruction,
            selected_message_ids=selected_message_ids, selected_review_slot_ids=selected_review_slot_ids,
        )
        body = options.model_dump(mode="json", exclude_none=True)
        body["expected_gate_version"] = expected_gate_version
        if comment is not None:
            body["comment"] = comment
        return await client.send_command(f"/gates/{gate_id}/request-rework", body)
