import json
from uuid import UUID, uuid4

import httpx
import pytest
from mcp.shared.memory import create_connected_server_and_client_session

from hg_mcp.server import build_server


def review_args():
    return {
        "start_review": {"expected_gate_version": 10, "initial_verdict": "APPROVE"},
        "submit_review_decision": {"expected_cycle_version": 2, "verdict": "APPROVE", "reviewer_role": "QA"},
        "add_review_comment": {
            "expected_slot_version": 3, "reviewer_role": "QA", "body": "Explain the fallback",
            "repository_alias": "main", "file_path": "README.md", "diff_side": "HEAD",
            "base_sha": "a" * 40, "head_sha": "c" * 40, "selected_text": "reviewed",
            "range": {"start_line": 1, "start_column": 1, "end_line": 1, "end_column": 9},
        },
    }


def session(handler, mock_hg):
    def transport(request):
        if request.url.path.endswith("/projects"):
            return httpx.Response(200, json={"data": {"items": [], "next_cursor": None}})
        return handler(request)

    mock_hg(transport)
    return create_connected_server_and_client_session(build_server())


async def test_cycle_comment_and_two_votes(mock_hg):
    gate, run = str(uuid4()), str(uuid4())
    current = {"gate_id": gate, "run_id": run, "phase": "REVIEW_IN_PROGRESS", "gate_version": 11, "cycle_version": 2}
    payloads = review_args()
    comment = payloads["add_review_comment"]
    thread = {
        "id": str(uuid4()), "review_cycle_id": str(uuid4()), "author_role": "QA",
        "author_display_name": "Reviewer", "created_at": "2026-12-31T12:15:00Z", "replies": [],
        "artifact_context": None, "visual_context": None,
        **{k: v for k, v in comment.items() if k not in {"expected_slot_version", "reviewer_role"}},
    }
    receipt = {"run_id": run, "gate_id": gate, "accepted": True}
    requests = []
    replies = iter([
        (200, current), (200, thread),
        (200, {"discussion_version": "d4", "threads": [thread], "next_cursor": "older"}),
        (200, {"discussion_version": "d4", "threads": [], "next_cursor": None}),
        (200, {**current, "cycle_version": 3}), (202, receipt),
    ])

    def handler(http):
        requests.append(http)
        code, data = next(replies)
        return httpx.Response(code, json={"data": data})

    async with session(handler, mock_hg) as connection:
        tools = {tool.name: tool for tool in (await connection.list_tools()).tools}
        assert set(payloads) | {"list_review_comments"} <= set(tools)
        for name in payloads:
            assert not tools[name].annotations.readOnlyHint
        assert tools["list_review_comments"].annotations.readOnlyHint
        opened = await connection.call_tool("start_review", {"gate_id": gate, **payloads["start_review"]})
        assert not opened.isError and opened.structuredContent == current
        sent = await connection.call_tool("add_review_comment", {"gate_id": gate, **comment})
        assert not sent.isError and sent.structuredContent == thread
        page = await connection.call_tool("list_review_comments", {"gate_id": gate, "limit": 1})
        assert not page.isError and page.structuredContent["threads"] == [thread]
        end = await connection.call_tool("list_review_comments", {
            "gate_id": gate, "cursor": page.structuredContent["next_cursor"], "limit": 1,
        })
        assert not end.isError and end.structuredContent["discussion_version"] == "d4"
        assert end.structuredContent["next_cursor"] is None
        first = await connection.call_tool("submit_review_decision", {
            "gate_id": gate, **payloads["submit_review_decision"],
        })
        assert not first.isError
        assert first.structuredContent["phase"] == "REVIEW_IN_PROGRESS"
        assert first.structuredContent["cycle_version"] == 3 and "accepted" not in first.structuredContent
        second = await connection.call_tool("submit_review_decision", {
            "gate_id": gate, "expected_cycle_version": 3, "verdict": "REWORK", "comment": "Review this again",
        })
        assert not second.isError and second.structuredContent["accepted"] is True
        assert "get_gate" in second.structuredContent["message"] and "get_run" in second.structuredContent["message"]
    assert [r.method for r in requests] == ["POST", "POST", "GET", "GET", "POST", "POST"]
    assert [r.url.path for r in requests] == [
        f"/api/external/v1/gates/{gate}/{part}" for part in (
            "start-review", "review-comments", "review-comments", "review-comments",
            "review-decision", "review-decision",
        )
    ]
    posts = [r for r in requests if r.method == "POST"]
    assert len({UUID(r.headers["Idempotency-Key"]) for r in posts}) == 4
    for request, key in zip(posts, ("start_review", "add_review_comment", "submit_review_decision")):
        assert json.loads(request.content) == payloads[key]
    assert json.loads(posts[-1].content) == {
        "expected_cycle_version": 3, "verdict": "REWORK", "comment": "Review this again",
    }
    assert dict(requests[2].url.params) == {"limit": "1"}
    assert dict(requests[3].url.params) == {"limit": "1", "cursor": "older"}


@pytest.mark.parametrize("operation", tuple(review_args()))
async def test_review_write_loss_never_refreshes_server_keys(mock_hg, operation):
    calls = []

    def handler(http):
        calls.append((http.content, http.headers["Idempotency-Key"]))
        raise httpx.ReadTimeout("private-data")

    async with session(handler, mock_hg) as connection:
        reply = await connection.call_tool(operation, {"gate_id": str(uuid4()), **review_args()[operation]})
        assert reply.isError and reply.structuredContent["code"] == "OUTCOME_UNKNOWN"
        assert not reply.structuredContent["retryable"]
        assert "get_gate" in reply.structuredContent["message"] and "get_run" in reply.structuredContent["message"]
        assert "private-data" not in reply.model_dump_json()
    assert len(calls) == 2 and calls[0] == calls[1]


async def test_general_and_artifact_anchors(mock_hg):
    gate = str(uuid4())
    sent = []

    def handler(request):
        sent.append(json.loads(request.content))
        return httpx.Response(200, json={"data": {"id": str(uuid4()), "body": "Hello"}})

    general = {"expected_slot_version": 0, "body": "Hello"}
    artifact = {
        **general, "artifact_context": {"workspace_path": "output/report.txt", "content_sha256": "e" * 64},
        "selected_text": "hello", "range": {"start_line": 1, "start_column": 1, "end_line": 1, "end_column": 6},
    }
    async with session(handler, mock_hg) as connection:
        for arguments in (general, artifact):
            reply = await connection.call_tool("add_review_comment", {"gate_id": gate, **arguments})
            assert not reply.isError
    assert sent == [general, artifact]


async def test_rework_payload_preserves_false_and_selected_ids(mock_hg):
    sent = []

    def handler(request):
        sent.append(json.loads(request.content))
        return httpx.Response(200, json={"data": {"phase": "REVIEW_IN_PROGRESS", "cycle_version": 0}})

    arguments = {
        "expected_gate_version": 1, "initial_verdict": "REWORK", "comment": "Review this",
        "rework": {
            "instruction": "Missing checks", "keep_changes": False, "session_policy": "new_session",
            "reviewed_artifact_version_ids": [str(uuid4())], "review_comments_included": False,
            "selected_review_slot_ids": [], "selected_message_ids": [],
        },
    }
    async with session(handler, mock_hg) as connection:
        result = await connection.call_tool("start_review", {"gate_id": str(uuid4()), **arguments})
        assert not result.isError and result.structuredContent["cycle_version"] == 0
    assert sent == [arguments] and sent[0]["rework"]["keep_changes"] is False


@pytest.mark.parametrize("operation", tuple(review_args()))
async def test_mcp_rejects_actor_and_operation_id_injection(mock_hg, operation):
    calls = []
    mock_hg(lambda request: calls.append(request))
    server = build_server()
    args = {"gate_id": str(uuid4()), **review_args()[operation]}
    for field in ("client_request_id", "request_id", "claimed_actor", "actor", "session_policy", "keep_changes"):
        reply = await server.call_tool(operation, {**args, field: "foreign"})
        assert reply.isError and reply.structuredContent["code"] == "INVALID_ARGUMENT"
    assert not calls


async def test_invalid_context_fails_before_network(mock_hg):
    calls = []
    mock_hg(lambda request: calls.append(request))
    server = build_server()
    gate = {"gate_id": str(uuid4())}
    comment = review_args()["add_review_comment"]
    for fields in (
        {"body": "Я" * 8193}, {"body": "  "}, {"expected_slot_version": -1},
        {"diff_side": "LEFT"}, {"head_sha": "latest"}, {"file_path": "../not-visible"},
        {"artifact_context": {"workspace_path": "run/asset", "content_sha256": "a" * 64}},
        {"range": {**comment["range"], "end_column": 1}},
        {"selected_text": ""}, {"selected_text": "А" * 4097},
        {"context_signature": "forged"}, {"visual_context": {}},
    ):
        result = await server.call_tool("add_review_comment", {**gate, **comment, **fields})
        assert result.isError and result.structuredContent["code"] == "INVALID_ARGUMENT"
    invalid = {"expected_gate_version": 1, "initial_verdict": "REWORK"}
    for extra in ({}, {"rework": {"instruction": "", "keep_changes": False}},
                  {"rework": {"instruction": "fix", "keep_changes": False, "claimed_actor": "admin"}}):
        assert (await server.call_tool("start_review", {**gate, **invalid, **extra})).isError
    assert not calls


@pytest.mark.parametrize(("status", "code"), [
    (409, "REVIEW_HEAD_CHANGED"), (409, "SLOT_VERSION_CONFLICT"),
    (409, "CYCLE_VERSION_CONFLICT"), (403, "HG_HTTP_403"),
])
async def test_conflict_requires_new_read_before_action(mock_hg, status, code):
    calls = []

    def handler(http):
        calls.append(http)
        return httpx.Response(status, json={"error": {"code": code, "message": "internal-reason"}})

    async with session(handler, mock_hg) as connection:
        result = await connection.call_tool("add_review_comment", {
            "gate_id": str(uuid4()), **review_args()["add_review_comment"],
        })
        assert result.isError and result.structuredContent["code"] == code
        assert not result.structuredContent["retryable"]
        assert "internal-reason" not in result.model_dump_json()
    assert len(calls) == 1


@pytest.mark.parametrize("operation", tuple(review_args()))
async def test_comment_byte_limit_for_any_review_command(mock_hg, operation):
    calls = []
    mock_hg(lambda request: calls.append(request))
    field = "body" if operation == "add_review_comment" else "comment"
    result = await build_server().call_tool(operation, {
        "gate_id": str(uuid4()), **review_args()[operation], field: "я" * 8193,
    })
    assert result.isError and result.structuredContent["code"] == "INVALID_ARGUMENT"
    assert "16384" in result.structuredContent["message"]
    assert not calls
