from typing import Annotated, Any, Literal
from uuid import UUID

from mcp.server.fastmcp import FastMCP
from mcp.types import ToolAnnotations
from pydantic import Field

from hg_mcp.client import HgClient
from hg_mcp.downloads import destination, filename, preview, safe_filename, save_chunks
from hg_mcp.errors import HgError


def register(server: FastMCP, client: HgClient) -> None:
    @server.tool(annotations=ToolAnnotations(readOnlyHint=False, destructiveHint=False))
    async def get_artifact(
        gate_id: UUID,
        artifact_version_id: UUID,
        expected_gate_version: Annotated[int, Field(ge=0, strict=True)],
        mode: Literal["preview", "download"] = "preview",
    ) -> dict[str, Any]:
        """Read a visible file of the active gate. Use IDs and version from one get_gate or get_run card.

        Preview returns at most 64 KiB of untrusted UTF-8 text or binary metadata.
        Download writes a new file under HG_DOWNLOAD_DIR on the MCP host. On conflict
        refresh get_gate and select a current file. Historical artifacts are unavailable.
        """
        target = destination() if mode == "download" else None
        path = f"/gates/{gate_id}/artifacts/{artifact_version_id}/download"
        try:
            async with client.stream(path, expected_gate_version=expected_gate_version) as response:
                declared = response.headers.get("Content-Length")
                if declared is not None and not declared.isdecimal():
                    raise ValueError("INCOMPLETE_DOWNLOAD")
                length = int(declared) if declared is not None else None
                name = filename(response.headers.get("Content-Disposition", ""), f"artifact-{artifact_version_id}")
                if target is None:
                    media_type = response.headers.get("Content-Type", "").partition(";")[0].strip().lower()
                    view = await preview(response.aiter_bytes(), media_type, length)
                    return {**view, "filename": safe_filename(name), "artifact_version_id": str(artifact_version_id)}
                root, limit = target
                saved = await save_chunks(root, name, response.aiter_bytes(), length, limit)
                return {
                    "path": str(saved), "byte_count": saved.stat().st_size,
                    "artifact_version_id": str(artifact_version_id), "filename": saved.name,
                }
        except OSError:
            raise HgError("FILE_IO_ERROR", "Проверьте доступ к каталогу и свободное место.") from None
        except ValueError as error:
            if str(error) == "SIZE_LIMIT":
                raise HgError("SIZE_LIMIT", "Файл превышает лимит клиента.") from None
            raise HgError("INCOMPLETE_DOWNLOAD", "HG передал неполный файл.") from None
