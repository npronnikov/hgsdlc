from functools import partial

import httpx
import pytest


@pytest.fixture
def mock_hg(monkeypatch):
    monkeypatch.setenv("HG_BASE_URL", "https://hg.example.org")
    monkeypatch.setenv("HG_API_KEY", "fixture-key")
    async_client = httpx.AsyncClient

    def install(handler):
        transport = httpx.MockTransport(handler)
        monkeypatch.setattr(httpx, "AsyncClient", partial(async_client, transport=transport))

    return install
