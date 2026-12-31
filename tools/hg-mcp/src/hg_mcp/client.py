import asyncio
import os
from contextlib import asynccontextmanager
from datetime import datetime, timezone
from email.utils import parsedate_to_datetime
from uuid import uuid4
from urllib.parse import urlsplit

import httpx
from hg_mcp.errors import HgError, http_error, unknown
from hg_mcp.operations import command_payload, command_result


def configuration() -> tuple[str, str]:
    base = os.getenv("HG_BASE_URL", "").rstrip("/")
    key = os.getenv("HG_API_KEY", "").strip()
    if not base or not key or not key.isascii() or not key.isprintable():
        raise HgError("CONFIG_MISSING", "Настройте HG_BASE_URL и HG_API_KEY.")
    try:
        url = urlsplit(base)
        local = url.scheme == "http" and url.hostname in {"localhost", "127.0.0.1", "::1"}
        if (not url.hostname or url.username is not None or url.query or url.fragment
                or "\\" in base or url.port == 0 or (url.scheme != "https" and not local)):
            raise HgError("INVALID_HG_URL", "Проверьте адрес HG.")
    except ValueError:
        raise HgError("INVALID_HG_URL", "Проверьте адрес HG.") from None
    return base, key


TRANSIENT = {429, 502, 503, 504}


def retry_delay(response: httpx.Response) -> float:
    value = response.headers.get("Retry-After")
    if not value or response.status_code not in {429, 503}:
        return 0
    try:
        if value.isdecimal():
            return min(5, int(value))
        delta = parsedate_to_datetime(value) - datetime.now(timezone.utc)
        return min(5, max(0, delta.total_seconds()))
    except (ValueError, TypeError, OverflowError):
        return 0


async def request_json(
    client: httpx.AsyncClient, method: str, path: str, *, attempts: int, preflight: bool = False,
    **kwargs: object,
) -> tuple[int, dict]:
    for attempt in range(attempts):
        try:
            response = await client.request(method, path, **kwargs)
        except httpx.TransportError:
            if attempt + 1 < attempts:
                continue
            if method == "POST":
                raise unknown(path) from None
            raise HgError("HG_RESPONSE_ERROR", "HG не ответил.", retryable=True) from None
        if response.status_code in TRANSIENT and attempt + 1 < attempts:
            await asyncio.sleep(retry_delay(response))
            continue
        if not response.is_success:
            if method == "POST" and response.status_code >= 500:
                raise unknown(path)
            raise http_error(response, preflight=preflight)
        try:
            data = response.json()["data"]
            if not isinstance(data, dict):
                raise TypeError
            return response.status_code, data
        except (ValueError, KeyError, TypeError):
            if method == "POST":
                raise unknown(path) from None
            raise HgError("HG_RESPONSE_ERROR", "HG вернул нечитаемый ответ.") from None


async def stream_error(response: httpx.Response) -> HgError:
    if response.status_code not in {400, 409, 422}:
        return http_error(response)
    prefix = bytearray()
    async for chunk in response.aiter_bytes():
        prefix.extend(memoryview(chunk)[:65536 - len(prefix)])
        if len(prefix) == 65536:
            break
    error = httpx.Response(response.status_code, request=response.request, content=bytes(prefix))
    failure = http_error(error)
    if response.status_code == 409:
        return HgError(failure.details["code"], "Обновите get_gate и заново выберите файл.")
    return failure


class HgClient:
    def __init__(self, *, transport: httpx.AsyncBaseTransport | None = None) -> None:
        self._verified: tuple[str, str] | None = None
        self._transport = transport

    @asynccontextmanager
    async def session(self, *, projects: bool = False):
        base, key = configuration()
        headers = {"Authorization": f"ApiKey {key}", "Accept": "application/json"}
        options = {"transport": self._transport} if self._transport is not None else {}
        async with httpx.AsyncClient(
            base_url=base + "/api/external/v1/", headers=headers,
            timeout=httpx.Timeout(30, connect=5), follow_redirects=False, trust_env=False,
            **options,
        ) as client:
            if self._verified != (base, key):
                self._verified = None
                if not projects:
                    await request_json(
                        client, "GET", "/projects", attempts=3, params={"limit": 1}, preflight=True,
                    )
                    self._verified = (base, key)
            yield client
            if projects:
                self._verified = (base, key)

    @asynccontextmanager
    async def stream(self, path: str, **params: object):
        headers = {"Accept": "application/octet-stream", "Accept-Encoding": "identity"}
        async with self.session() as client:
            for attempt in range(3):
                opened = False
                try:
                    async with client.stream("GET", path, params=params, headers=headers) as response:
                        if response.status_code in TRANSIENT and attempt < 2:
                            await asyncio.sleep(retry_delay(response))
                            continue
                        if not response.is_success:
                            raise await stream_error(response)
                        encoding = response.headers.get("Content-Encoding", "identity")
                        if response.status_code != 200 or encoding.lower() != "identity":
                            raise HgError("INCOMPLETE_DOWNLOAD", "Ожидается полный поток исходных байтов.")
                        opened = True
                        yield response
                        return
                except httpx.TransportError:
                    if not opened and attempt < 2:
                        continue
                    raise HgError("INCOMPLETE_DOWNLOAD", "Передача файла прервана.") from None

    async def get_json(self, path: str, /, **params: object) -> dict:
        query = {k: v for k, v in params.items() if v is not None}
        projects = path == "/projects"
        async with self.session(projects=projects) as client:
            _, data = await request_json(
                client, "GET", path, attempts=3, params=query, preflight=projects,
            )
            return data

    async def send_command(self, path: str, payload: dict, *, protected: bool = True) -> dict:
        try:
            headers, body = command_payload(uuid4(), payload)
        except (TypeError, ValueError):
            raise HgError("INVALID_ARGUMENT", "Проверьте данные команды.") from None
        async with self.session() as client:
            status, data = await request_json(
                client, "POST", path, attempts=2 if protected else 1, headers=headers, content=body,
            )
            return command_result(path, status, data)
