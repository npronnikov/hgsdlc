import asyncio
from pathlib import Path
from uuid import uuid4

import httpx
import pytest
from mcp.shared.memory import create_connected_server_and_client_session

from hg_mcp.downloads import filename, preview, safe_filename, save_chunks
from hg_mcp.server import build_server


def artifact_args():
    return {"gate_id": str(uuid4()), "artifact_version_id": str(uuid4()), "expected_gate_version": 7}


class Chunks(httpx.AsyncByteStream):
    def __init__(self, chunks):
        self.chunks = chunks
        self.closed = False
        self.read = 0

    async def __aiter__(self):
        for chunk in self.chunks:
            if isinstance(chunk, BaseException):
                raise chunk
            self.read += len(chunk)
            yield chunk

    async def aclose(self):
        self.closed = True


async def test_preview_and_download(mock_hg, monkeypatch, tmp_path):
    query = artifact_args()
    data = b"x" * 65535 + "Ё\r\nпосле".encode()
    streams = []
    calls = []

    def handler(request):
        calls.append(request)
        if request.url.path.endswith("/projects"):
            return httpx.Response(200, json={"data": {"items": [], "next_cursor": None}})
        stream = Chunks([data[:65536], data[65536:65537], data[65537:]])
        streams.append(stream)
        return httpx.Response(200, stream=stream, headers={
            "Content-Length": str(len(data)), "Content-Type": "application/octet-stream",
            "Content-Disposition": 'attachment; filename="../../x"',
        })

    monkeypatch.setenv("HG_DOWNLOAD_DIR", str(tmp_path))
    mock_hg(handler)
    async with create_connected_server_and_client_session(build_server()) as session:
        tools = {item.name: item for item in (await session.list_tools()).tools}
        assert "get_artifact" in tools
        schema = tools["get_artifact"].inputSchema
        assert set(schema["required"]) == set(query)
        assert set(schema["properties"]) == {*query, "mode"}
        preview = await session.call_tool("get_artifact", query)
        assert not preview.isError
        data_preview = preview.structuredContent
        assert not data_preview["binary"] and data_preview["truncated"]
        assert data_preview["content"].encode() == data[:65535]
        assert streams[0].closed and streams[0].read == 65537
        assert not list(tmp_path.iterdir())
        reply = await session.call_tool("get_artifact", {**query, "mode": "download"})
        assert not reply.isError
        result = reply.structuredContent
        assert set(result) == {"artifact_version_id", "path", "byte_count", "filename"}
        assert result["artifact_version_id"] == query["artifact_version_id"]
        target = Path(result["path"])
        assert target.is_relative_to(tmp_path)
        assert target.parent.parent == tmp_path
        assert target.name == result["filename"]
        assert target.read_bytes() == data and result["byte_count"] == len(data)
        assert streams[1].closed and not list(tmp_path.rglob(".part"))
    assert [r.method for r in calls] == ["GET", "GET", "GET"]
    for request in calls[1:]:
        assert request.url.path == (
            f"/api/external/v1/gates/{query['gate_id']}/artifacts/{query['artifact_version_id']}/download"
        )
        assert dict(request.url.params) == {"expected_gate_version": "7"}
        assert request.headers["Accept-Encoding"] == "identity"
        assert request.headers["Accept"] == "application/octet-stream"

async def content():
    yield bytes([0, 13])
    yield bytes([10, 255])


async def test_exact_bytes_and_no_overwrite(tmp_path):
    a = await save_chunks(tmp_path, "../../report.bin", content(), 4, 1024)
    b = await save_chunks(tmp_path, "../../report.bin", content(), 4, 1024)
    assert a != b
    assert a.is_relative_to(tmp_path) and b.is_relative_to(tmp_path)
    assert a.read_bytes() == b.read_bytes() == bytes([0, 13, 10, 255])
    assert not list(tmp_path.rglob(".part"))


@pytest.mark.parametrize("size,maximum,reason", [
    (5, 10, "INCOMPLETE_DOWNLOAD"),
    (None, 3, "SIZE_LIMIT"),
    (4, 3, "SIZE_LIMIT"),
])
async def test_discard_partial(tmp_path, size, maximum, reason):
    with pytest.raises(ValueError, match=reason):
        await save_chunks(tmp_path, "x.bin", content(), size, maximum)
    assert list(tmp_path.iterdir()) == []


@pytest.mark.parametrize("failure", [
    httpx.ReadTimeout("secret"), httpx.RemoteProtocolError("secret"), asyncio.CancelledError(),
])
async def test_abort_removes_unique_directory(tmp_path, failure):
    chunks = Chunks([b"abc", failure])
    with pytest.raises(type(failure)):
        await save_chunks(tmp_path, "same.bin", chunks, None, 100)
    assert not list(tmp_path.iterdir())


@pytest.mark.parametrize("chunk", [b"\x00", b"\xff", b"\xd0"])
async def test_binary_or_invalid_utf8(chunk):
    output = await preview(Chunks([chunk]), "text/plain", None)
    assert output == {"binary": True, "truncated": False}


async def test_media_type_and_partial_tail():
    assert (await preview(Chunks([b"%PDF"]), "application/pdf", 4))["binary"]
    data = b"a" * 65535 + "€".encode()
    assert await preview(Chunks([data]), "text/plain", len(data)) == {
        "binary": False, "truncated": True, "content": "a" * 65535,
    }
    assert await preview(Chunks([]), "", 0) == {"binary": False, "truncated": False, "content": ""}


def test_international_name():
    header = """attachment; filename="fallback"; filename*=UTF-8''%D1%8F%20%D1%81.md"""
    assert safe_filename(filename(header, "default")) == "я_с.md"
    assert len(safe_filename("界" * 300).encode()) <= 255
    assert safe_filename("...") == "artifact.bin"


@pytest.mark.parametrize(("code", "reason"), [
    (403, "HG_HTTP_403"), (404, "HG_HTTP_404"), (409, "GATE_VERSION_CONFLICT"),
    (206, "INCOMPLETE_DOWNLOAD"),
])
async def test_status_before_file(code, reason, tmp_path, monkeypatch, mock_hg):
    monkeypatch.setenv("HG_DOWNLOAD_DIR", str(tmp_path))

    def handler(request):
        if request.url.path.endswith("/projects"):
            return httpx.Response(200, json={"data": {"items": []}})
        return httpx.Response(code, json={"error": {"code": "GATE_VERSION_CONFLICT", "message": "secret-body"}})

    mock_hg(handler)
    result = await build_server().call_tool("get_artifact", {**artifact_args(), "mode": "download"})
    assert result.isError and result.structuredContent["code"] == reason
    assert "secret-body" not in result.model_dump_json()
    if code == 409:
        assert "get_gate" in result.structuredContent["message"]
    assert not list(tmp_path.iterdir())


@pytest.mark.parametrize(("header", "limit", "reason"), [
    ("5", "10", "INCOMPLETE_DOWNLOAD"), (None, "3", "SIZE_LIMIT"), ("4", "3", "SIZE_LIMIT"),
    ("bad", "20", "INCOMPLETE_DOWNLOAD"),
])
async def test_download_size_check(header, limit, reason, tmp_path, monkeypatch, mock_hg):
    monkeypatch.setenv("HG_DOWNLOAD_DIR", str(tmp_path))
    monkeypatch.setenv("HG_MAX_DOWNLOAD_BYTES", limit)

    def handler(request):
        if request.url.path.endswith("/projects"):
            return httpx.Response(200, json={"data": {"items": []}})
        headers = {} if header is None else {"Content-Length": header}
        return httpx.Response(200, stream=Chunks([b"12", b"34"]), headers=headers)

    mock_hg(handler)
    result = await build_server().call_tool("get_artifact", {**artifact_args(), "mode": "download"})
    assert result.isError and result.structuredContent["code"] == reason
    assert not list(tmp_path.iterdir())


async def test_local_configuration_and_required_fields(mock_hg, monkeypatch):
    calls = []

    def handler(request):
        calls.append(request)
        return httpx.Response(403)

    monkeypatch.delenv("HG_DOWNLOAD_DIR", raising=False)
    mock_hg(handler)
    server = build_server()
    args = artifact_args()
    for missing in args:
        result = await server.call_tool("get_artifact", {k: v for k, v in args.items() if k != missing})
        assert result.isError
    for extra in ({"mode": "other"}, {"expected_gate_version": -1}, {"destination": "/tmp"}):
        assert (await server.call_tool("get_artifact", {**args, **extra})).isError
    result = await server.call_tool("get_artifact", {**args, "mode": "download"})
    assert result.isError and result.structuredContent["code"] == "DOWNLOAD_DIR_REQUIRED"
    assert calls == []


async def test_no_retry_after_first_streamed_bytes(tmp_path, monkeypatch, mock_hg):
    monkeypatch.setenv("HG_DOWNLOAD_DIR", str(tmp_path))
    opened = []

    def handler(request):
        if request.url.path.endswith("/projects"):
            return httpx.Response(200, json={"data": {"items": []}})
        stream = Chunks([b"secret-fragment", httpx.ReadTimeout("secret-reason")])
        opened.append(stream)
        return httpx.Response(200, stream=stream)

    mock_hg(handler)
    result = await build_server().call_tool("get_artifact", {**artifact_args(), "mode": "download"})
    assert result.isError and result.structuredContent["code"] == "INCOMPLETE_DOWNLOAD"
    assert "secret-" not in result.model_dump_json()
    assert len(opened) == 1 and opened[0].closed
    assert not list(tmp_path.iterdir())


async def test_publish_empty_and_binary_without_content_length(tmp_path, monkeypatch, mock_hg):
    monkeypatch.setenv("HG_DOWNLOAD_DIR", str(tmp_path))
    chunks = iter([[], [bytes([0, 13]), bytes([10, 255])]])

    def handler(request):
        if request.url.path.endswith("/projects"):
            return httpx.Response(200, json={"data": {"items": []}})
        return httpx.Response(200, stream=Chunks(next(chunks)))

    mock_hg(handler)
    server = build_server()
    params = {**artifact_args(), "mode": "download"}
    for expected in [b"", bytes([0, 13, 10, 255])]:
        result = await server.call_tool("get_artifact", params)
        assert not result.isError
        assert result.structuredContent["byte_count"] == len(expected)
        assert Path(result.structuredContent["path"]).read_bytes() == expected
    assert len(list(tmp_path.iterdir())) == 2
