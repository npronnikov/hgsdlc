import os
from urllib.parse import urlsplit

import httpx
from mcp.server.fastmcp.exceptions import ToolError


def configuration() -> tuple[str, str]:
    base = os.getenv("HG_BASE_URL", "").rstrip("/")
    key = os.getenv("HG_API_KEY", "").strip()
    if not base or not key or not key.isascii() or not key.isprintable():
        raise ToolError("CONFIG_MISSING")
    try:
        url = urlsplit(base)
        local = url.scheme == "http" and url.hostname in {"localhost", "127.0.0.1", "::1"}
        if (not url.hostname or url.username is not None or url.query or url.fragment
                or "\\" in base or url.port == 0 or (url.scheme != "https" and not local)):
            raise ToolError("INVALID_HG_URL")
    except ValueError:
        raise ToolError("INVALID_HG_URL") from None
    return base, key


class HgClient:
    def __init__(self) -> None:
        self._verified: tuple[str, str] | None = None

    async def get_json(self, path: str, **params: object) -> dict:
        base, key = configuration()
        headers = {"Authorization": f"ApiKey {key}", "Accept": "application/json"}
        query = {k: v for k, v in params.items() if v is not None}
        async with httpx.AsyncClient(
            base_url=base + "/api/external/v1/", headers=headers,
            timeout=20, follow_redirects=False, trust_env=False,
        ) as client:
            if self._verified != (base, key):
                self._verified = None
                if path == "/projects":
                    result = await self._read(client, path, query, preflight=True)
                    self._verified = (base, key)
                    return result
                await self._read(client, "/projects", {"limit": 1}, preflight=True)
                self._verified = (base, key)
            return await self._read(client, path, query, preflight=False)

    @staticmethod
    async def _read(client: httpx.AsyncClient, path: str, query: dict, *, preflight: bool) -> dict:
        try:
            response = await client.get(path, params=query)
            if preflight and response.status_code == 403:
                raise ToolError("USER_KEY_REQUIRED")
            response.raise_for_status()
            value = response.json()["data"]
            if not isinstance(value, dict):
                raise ToolError("HG_RESPONSE_ERROR")
            return value
        except httpx.HTTPStatusError as error:
            raise ToolError(f"HG_HTTP_{error.response.status_code}") from None
        except (httpx.RequestError, ValueError, KeyError, TypeError):
            raise ToolError("HG_RESPONSE_ERROR") from None
