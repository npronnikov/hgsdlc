import base64
import json
from uuid import UUID, uuid4

import httpx
import pytest
from mcp.shared.memory import create_connected_server_and_client_session

from hg_mcp.server import build_server
from hg_mcp.operations import command_payload
from hg_mcp.errors import HgError


def summary(kind="HUMAN_APPROVAL"):
    return {
        "gate_id": str(uuid4()), "run_id": str(uuid4()), "project_id": str(uuid4()),
        "gate_kind": kind, "gate_version": 7, "node_id": "input",
        "state": "AWAITING_DECISION" if kind == "HUMAN_APPROVAL" else "AWAITING_INPUT",
        "node_execution_id": str(uuid4()), "assigned_role": "DEVELOPER", "opened_at": "2026-12-31T12:00:00Z",
    }


def connected(handler, mock_hg):
    def handle(request):
        if request.url.path.endswith("/projects"):
            return httpx.Response(200, json={"data": {"items": [], "next_cursor": None}})
        return handler(request)

    mock_hg(handle)
    return create_connected_server_and_client_session(build_server())


async def test_visible_inbox_pagination(mock_hg):
    calls = []
    items = [summary(), summary("HUMAN_INPUT")]
    project = items[1]["project_id"] = items[0]["project_id"]

    def handler(request):
        calls.append((request.url.path, dict(request.url.params)))
        index = 1 if request.url.params.get("cursor") else 0
        data = {"items": [items[index]], "next_cursor": "older" if index == 0 else None}
        return httpx.Response(200, json={"data": data})

    async with connected(handler, mock_hg) as session:
        tools = {entry.name: entry for entry in (await session.list_tools()).tools}
        assert {"list_gate_inbox", "get_gate"} <= tools.keys()
        assert all(tools[name].annotations.readOnlyHint for name in ("list_gate_inbox", "get_gate"))
        arguments = {"project_id": project, "limit": 1}
        first = await session.call_tool("list_gate_inbox", arguments)
        assert not first.isError
        assert first.structuredContent["items"] == items[:1]
        second = await session.call_tool("list_gate_inbox", {
            **arguments, "cursor": first.structuredContent["next_cursor"],
        })
        assert not second.isError
        assert second.structuredContent == {"items": items[1:], "next_cursor": None}
        assert (await session.call_tool("list_gate_inbox", {"project_id": "foreign"})).isError
    assert calls == [
        ("/api/external/v1/gates/inbox", {"project_id": project, "limit": "1"}),
        ("/api/external/v1/gates/inbox", {"project_id": project, "limit": "1", "cursor": "older"}),
    ]


def approval_permissions():
    return {
        "can_approve": False, "can_rework": False, "can_start_review": False, "can_comment": False,
        "can_review_decide": False, "reviewer_role": None, "reviewer_slot_version": None,
    }


@pytest.mark.parametrize(("kind", "action", "card"), [
    ("HUMAN_INPUT", "submit_input", {
        "input": {"phase": "OPEN", "contracts": [{"artifact_key": "spec", "path": "spec.md", "scope": "run",
                                                  "required": True}],
                  "permissions": {"can_view_code": False, "can_submit": True, "can_rework": False, "can_comment": False}},
    }),
    ("AI_CLARIFICATION", "answer_clarification", {
        "clarification": {"turn_no": 1, "form_version": 1, "can_answer": True,
                          "original_form": {"retry": {"type": "boolean"}}, "filled_form": {"retry": False}},
    }),
    ("HUMAN_APPROVAL", "submit_review_decision", {
        "approval": {
            "discussion_version": "5", "phase": "REVIEW", "final_decision": None,
            "permissions": {**approval_permissions(), "can_review_decide": True,
                            "reviewer_role": "QA", "reviewer_slot_version": 0},
            "artifacts": [{"artifact_key": "spec", "filename": "spec.md", "size_bytes": 4,
                            "artifact_version_id": str(uuid4()), "node_execution_id": str(uuid4())}],
            "review": {"cycle_version": 7, "status": "ACTIVE", "initial_verdict": "APPROVE", "slots": [{
                "slot_id": str(uuid4()), "reviewer_role": "QA", "slot_version": 0, "status": "OPEN",
            }]},
        },
    }),
])
async def test_gate_projection(mock_hg, kind, action, card):
    visible = {
        **summary(kind), "allowed_actions": [action], "outcome": None, "closed_at": None, "artifacts": [],
        "input": None, "clarification": None, "approval": None, **card,
    }
    calls = []

    def handler(request):
        calls.append(str(request.url))
        return httpx.Response(200, json={"data": visible})

    async with connected(handler, mock_hg) as session:
        assert (await session.call_tool("get_gate", {"gate_id": "../gates"})).isError
        result = await session.call_tool("get_gate", {"gate_id": visible["gate_id"]})
        assert not result.isError and result.structuredContent == visible
        assert calls == [f"https://hg.example.org/api/external/v1/gates/{visible['gate_id']}"]


@pytest.mark.parametrize("status", [403, 404])
async def test_gate_errors_do_not_echo_card_or_path(mock_hg, status):
    requests = []

    def handler(request):
        requests.append(request)
        return httpx.Response(status, json={"error": {
            "code": "forbidden", "message": "/private/file", "details": {"payload": "fixture-key"},
        }})

    async with connected(handler, mock_hg) as session:
        result = await session.call_tool("get_gate", {"gate_id": str(uuid4())})
        assert result.isError and result.structuredContent["code"] == f"HG_HTTP_{status}"
        assert "/private/file" not in result.model_dump_json()
        assert "fixture-key" not in result.model_dump_json()
    assert len(requests) == 1


async def test_closed_opening_is_not_replaced_by_new_opening(mock_hg):
    closed = {
        **summary(), "state": "APPROVED", "allowed_actions": [], "artifacts": [],
        "outcome": "APPROVED", "closed_at": "2026-12-31T12:15:00Z", "input": None, "clarification": None,
        "approval": {
            "artifacts": [], "final_decision": {"verdict": "APPROVE", "decided_at": "2026-12-31T12:15:00Z"},
            "phase": "APPROVED", "review": None, "permissions": approval_permissions(), "discussion_version": "1",
        },
    }
    reopened = {
        **closed, "gate_id": str(uuid4()), "state": "AWAITING_ASSIGNEE_DECISION", "allowed_actions": ["approve"],
        "outcome": None, "closed_at": None,
        "approval": {**closed["approval"], "phase": "REVIEW", "final_decision": None},
    }
    cards = {card["gate_id"]: card for card in (closed, reopened)}

    def handler(request):
        selected = request.url.path.split("/")[-1]
        return httpx.Response(200, json={"data": cards[selected]})

    async with connected(handler, mock_hg) as session:
        for expected in [reopened, closed]:
            result = await session.call_tool("get_gate", {"gate_id": expected["gate_id"]})
            assert not result.isError and result.structuredContent == expected


async def test_gate_diff_uses_list_path_and_head_in_the_query(mock_hg):
    gate = str(uuid4())
    path = "service/Анализ #1 + 2.py"
    head = "ab" * 20
    base = "cd" * 20
    calls = []
    changes = {
        "gate_id": gate, "run_id": str(uuid4()), "gate_version": 0, "review_head_sha": head,
        "review_base_head_sha": base, "repositories": [
            {
                "alias": alias, "review_head_sha": head, "review_base_head_sha": base, "working_tree": True,
                "changes": [{"path": f"{alias}/Анализ #1 + 2.py", "file_path": "Анализ #1 + 2.py",
                             "status": "MODIFIED", "binary": False, "added": 1, "removed": 1}],
            } for alias in ("ui", "service")
        ],
        "run_scope_changes": [], "next_cursor": None,
    }
    diff = {
        "gate_id": gate, "run_id": changes["run_id"], "gate_version": 0, "path": path,
        "repository_alias": "service", "file_path": "Анализ #1 + 2.py", "patch": "-a\n+b\n",
        "base_sha": base, "head_sha": head, "truncated": False, "binary": False, "deleted": False,
        "working_tree": True, "content_sha256": "a" * 64, "base_content_sha256": "b" * 64,
        "artifact_context": None,
    }

    def handler(request):
        calls.append(request)
        return httpx.Response(200, json={"data": changes if request.url.path.endswith("/changes") else diff})

    async with connected(handler, mock_hg) as session:
        page = await session.call_tool("list_gate_changes", {"gate_id": gate, "cursor": "page", "limit": 1})
        assert not page.isError and page.structuredContent == changes
        repository = page.structuredContent["repositories"][1]
        result = await session.call_tool("get_gate_diff", {
            "gate_id": gate, "path": repository["changes"][0]["path"],
            "review_head_sha": repository["review_head_sha"], "expected_gate_version": 0,
        })
        assert not result.isError and result.structuredContent == diff
    assert len(calls) == 2
    assert calls[0].url.path == f"/api/external/v1/gates/{gate}/changes"
    assert dict(calls[0].url.params) == {"cursor": "page", "limit": "1"}
    assert calls[1].url.path == f"/api/external/v1/gates/{gate}/diff"
    assert not calls[1].url.fragment
    assert b"%23" in calls[1].url.query and b"%2B" in calls[1].url.query
    assert dict(calls[1].url.params) == {"path": path, "review_head_sha": head, "expected_gate_version": "0"}


@pytest.mark.parametrize("path", ["/root", "../private", "repo/../../path", r"C:\tmp", r"\\host\share",
                                  "repo/..\\cfg", "\x00", "", "a/%2e%2e/b"])
async def test_gate_diff_only_accepts_relative_paths(mock_hg, path):
    calls = []
    mock_hg(lambda request: calls.append(request))
    result = await build_server().call_tool("get_gate_diff", {
        "gate_id": str(uuid4()), "path": path, "review_head_sha": "f" * 40,
    })
    assert result.isError and result.structuredContent["code"] == "INVALID_ARGUMENT"
    assert not calls


@pytest.mark.parametrize(("binary", "deleted", "truncated"), [
    (True, False, False), (False, True, False), (False, False, True),
])
async def test_run_scope_diff_preserves_flags_and_context(mock_hg, binary, deleted, truncated):
    query = {"gate_id": str(uuid4()), "path": "output/report.md", "review_head_sha": ""}
    data = {
        "path": query["path"], "head_sha": None, "base_sha": None,
        "patch": "" if binary else "-removed\r\n", "binary": binary,
        "deleted": deleted, "truncated": truncated,
        "artifact_context": {"workspace_path": query["path"], "content_sha256": "b" * 64},
    }
    calls = []

    def handler(request):
        calls.append(dict(request.url.params))
        return httpx.Response(200, json={"data": data})

    async with connected(handler, mock_hg) as session:
        assert (await session.call_tool("get_gate_diff", query)).isError
        assert not calls
        result = await session.call_tool("get_gate_diff", {**query, "expected_gate_version": 1})
        assert not result.isError and result.structuredContent == data
    assert calls == [{"path": query["path"], "review_head_sha": "", "expected_gate_version": "1"}]


async def test_stale_review_head_never_substitutes_fresh_patch(mock_hg):
    calls = []

    def handler(request):
        calls.append(request)
        return httpx.Response(409, json={"error": {
            "code": "REVIEW_HEAD_CHANGED", "message": "internal details", "details": {"env": "secret-test-data"},
        }})

    async with connected(handler, mock_hg) as session:
        result = await session.call_tool("get_gate_diff", {
            "gate_id": str(uuid4()), "path": "repo/build.md", "review_head_sha": "a" * 40,
        })
        assert result.isError and result.structuredContent["code"] == "REVIEW_HEAD_CHANGED"
        assert not result.structuredContent["retryable"]
        assert "secret-test-data" not in result.model_dump_json()
    assert len(calls) == 1 and calls[0].method == "GET"


def human_input():
    return {
        "gate_id": str(uuid4()), "expected_gate_version": 3,
        "artifacts": [{"artifact_key": "spec", "scope": "run", "path": "spec.md", "text": "Перевод\r\n"}],
    }


async def test_submit_input_acknowledgement_is_not_completion(mock_hg):
    request = human_input()
    gate = request["gate_id"]
    run = str(uuid4())
    data = {"gate_id": gate, "run_id": run, "accepted": True}
    calls = []

    def handler(http):
        calls.append(http)
        if http.method == "POST":
            return httpx.Response(202, json={"data": data})
        if http.url.path.endswith(gate):
            return httpx.Response(200, json={"data": {"gate_id": gate, "gate_version": 3, "state": "AWAITING_INPUT"}})
        return httpx.Response(200, json={"data": {
            "run_id": run, "project_id": str(uuid4()), "status": "RUNNING", "resource_version": 12,
            "current_node_id": "build", "current_gate": None, "attempts": [], "artifacts": [],
            "next_attempts_cursor": None, "next_artifacts_cursor": None, "external_gates": [], "error": None,
            "snapshot_changed": False,
        }})

    async with connected(handler, mock_hg) as session:
        result = await session.call_tool("submit_input", request)
        assert not result.isError and result.structuredContent["accepted"] is True
        assert result.structuredContent["run_id"] == run and result.structuredContent["gate_id"] == gate
        assert set(result.structuredContent) == {"run_id", "gate_id", "accepted", "message"}
        assert "get_gate" in result.structuredContent["message"] and "get_run" in result.structuredContent["message"]
        assert len(calls) == 1
        pending = await session.call_tool("get_gate", {"gate_id": gate})
        assert pending.structuredContent["gate_version"] == 3
        current = await session.call_tool("get_run", {"run_id": run})
        assert current.structuredContent["status"] == "RUNNING"
    assert [r.method for r in calls] == ["POST", "GET", "GET"]
    assert calls[0].url.path == f"/api/external/v1/gates/{gate}/submit-input"
    assert UUID(calls[0].headers["Idempotency-Key"]).version == 4
    assert json.loads(calls[0].content) == {
        "expected_gate_version": 3, "artifacts": [{
            "artifact_key": "spec", "scope": "run", "path": "spec.md",
            "content_base64": base64.b64encode("Перевод\r\n".encode()).decode("ascii"),
        }],
    }


async def test_submit_input_accepts_binary_body_and_never_opens_model_path(mock_hg, monkeypatch):
    def no_local_read(*_args, **_kwargs):
        pytest.fail("artifact.path belongs to HG")

    request = human_input()
    item = request["artifacts"][0]
    del item["text"]
    item["content_base64"] = "AA0K/w=="
    request["comment"] = "ok"
    sent = []

    def handler(http):
        sent.append(json.loads(http.content))
        return httpx.Response(202, json={"data": {"gate_id": request["gate_id"], "run_id": str(uuid4()), "accepted": True}})

    async with connected(handler, mock_hg) as session:
        monkeypatch.setattr("pathlib.Path.read_bytes", no_local_read)
        result = await session.call_tool("submit_input", request)
        assert not result.isError
    assert sent == [{key: value for key, value in request.items() if key != "gate_id"}]


async def test_submit_input_rejects_bad_contract_fields_locally(mock_hg):
    calls = []
    mock_hg(lambda request: calls.append(request))
    server = build_server()
    request = human_input()
    item = request["artifacts"][0]
    without_text = {key: value for key, value in item.items() if key != "text"}
    for invalid in (
        [], [item, item], [item, {**item, "artifact_key": "other"}],
        [item, {**item, "artifact_key": item["artifact_key"] + " ", "path": "second.md"}],
        [{**item, "path": " "}], [{**item, "path": "test:main"}],
        [without_text], [{**item, "content_base64": "YQ=="}],
        [{**without_text, "content_base64": "bad!"}], [{**item, "scope": "project"}],
        [{**item, "path": "../data"}], [{**item, "path": "/tmp/input"}],
        [{**item, "text": ""}], [{**item, "author": "admin"}],
    ):
        result = await server.call_tool("submit_input", {**request, "artifacts": invalid})
        assert result.isError and result.structuredContent["code"] == "INVALID_ARGUMENT"
    assert not calls


async def test_submit_input_unknown_outcome(mock_hg):
    calls = []

    def handler(request):
        calls.append((request.content, request.headers["Idempotency-Key"]))
        raise httpx.ReadTimeout("sensitive")

    async with connected(handler, mock_hg) as session:
        result = await session.call_tool("submit_input", human_input())
        assert result.isError and result.structuredContent["code"] == "OUTCOME_UNKNOWN"
        assert not result.structuredContent["retryable"]
        assert "get_gate" in result.structuredContent["message"] and "get_run" in result.structuredContent["message"]
    assert len(calls) == 2 and calls[0] == calls[1]


def test_input_limits_include_encoded_http_json():
    # 32 MiB exactly before JSON envelope overhead and UTF-8 bytes.
    with pytest.raises(HgError, match="SIZE_LIMIT"):
        command_payload(uuid4(), {"artifacts": [{"content_base64": "A" * (32 * 1024 * 1024)}]})


async def test_submit_input_rechecks_visibility_before_acceptance(mock_hg):
    request = human_input()
    calls = []

    def handler(http):
        calls.append(http)
        return httpx.Response(409, json={"error": {
            "code": "GATE_VERSION_CONFLICT", "message": "sensitive-comment",
        }})

    async with connected(handler, mock_hg) as session:
        result = await session.call_tool("submit_input", request)
        assert result.isError and result.structuredContent["code"] == "GATE_VERSION_CONFLICT"
        assert not result.structuredContent["retryable"]
        assert "get_gate" in result.structuredContent["message"]
        assert "sensitive-comment" not in result.model_dump_json()
    assert len(calls) == 1 and calls[0].method == "POST"


async def test_clarification_keeps_false_zero_and_form_structure(mock_hg):
    gate = str(uuid4())
    answers = {"retry": False, "delay": 0, "selection": [], "comment": "", "items": [{"id": "x", "value": 0}]}
    payload = {"expected_gate_version": 0, "answers": answers}
    response = {"gate_id": gate, "decision_id": str(uuid4()), "run_status": "QUEUED"}
    writes = []

    def handler(http):
        writes.append(http)
        return httpx.Response(200, json={"data": response})

    async with connected(handler, mock_hg) as session:
        tools = {item.name: item for item in (await session.list_tools()).tools}
        assert "answer_clarification" in tools
        tool = tools["answer_clarification"]
        assert set(tool.inputSchema["properties"]) == {"gate_id", "expected_gate_version", "answers"}
        assert set(tool.inputSchema["required"]) == set(tool.inputSchema["properties"])
        assert tool.inputSchema["properties"]["answers"]["type"] == "object"
        reply = await session.call_tool("answer_clarification", {"gate_id": gate, **payload})
        assert not reply.isError and reply.structuredContent == response
    assert len(writes) == 1 and writes[0].method == "POST"
    assert writes[0].url.path == f"/api/external/v1/gates/{gate}/answer-clarification"
    assert UUID(writes[0].headers["Idempotency-Key"]).version == 4
    body = json.loads(writes[0].content)
    assert body == payload
    assert body["answers"]["retry"] is False
    assert type(body["answers"]["delay"]) is int and body["answers"]["delay"] == 0


async def test_clarification_request_id_and_actor_are_server_owned(mock_hg):
    calls = []
    mock_hg(lambda request: calls.append(request))
    server = build_server()
    arguments = {"gate_id": str(uuid4()), "expected_gate_version": 4, "answers": {"retry": False}}
    for extra in (
        {"request_id": str(uuid4())}, {"client_request_id": str(uuid4())}, {"actor": "admin"},
        {"answers": []}, {"answers": False}, {"answers": None}, {"expected_gate_version": True},
    ):
        result = await server.call_tool("answer_clarification", {**arguments, **extra})
        assert result.isError and result.structuredContent["code"] == "INVALID_ARGUMENT"
    assert not calls


async def test_clarification_lost_response_has_one_key_and_no_new_decision(mock_hg):
    gate = str(uuid4())
    writes = []

    def handler(request):
        writes.append((request.content, request.headers["Idempotency-Key"]))
        raise httpx.ReadTimeout("private-answer")

    async with connected(handler, mock_hg) as session:
        failure = await session.call_tool("answer_clarification", {
            "gate_id": gate, "expected_gate_version": 1, "answers": {"reason": "private-answer"},
        })
        assert failure.isError and failure.structuredContent["code"] == "OUTCOME_UNKNOWN"
        assert not failure.structuredContent["retryable"]
        assert "get_gate" in failure.structuredContent["message"] and "get_run" in failure.structuredContent["message"]
        assert "private-answer" not in failure.model_dump_json()
    assert len(writes) == 2 and writes[0] == writes[1]


@pytest.mark.parametrize(("command", "route", "arguments"), [
    ("approve", "approve", {
        "reviewed_artifact_version_ids": [str(uuid4()), str(uuid4())], "comment": "Reviewed both",
    }),
    ("request_rework", "request-rework", {"instruction": "Attach a report", "keep_changes": False}),
    ("request_rework", "request-rework", {
        "instruction": "Update validation", "keep_changes": False, "session_policy": "new_session",
        "reviewed_artifact_version_ids": [str(uuid4())], "comment": "See review",
        "review_comments_included": True, "expected_discussion_version": "v7", "manual_instruction": "Recheck",
        "selected_message_ids": [str(uuid4())], "selected_review_slot_ids": [str(uuid4())],
    }),
])
async def test_gate_command_preserves_selected_versions_and_false(mock_hg, command, route, arguments):
    args = {"gate_id": str(uuid4()), "expected_gate_version": 7, **arguments}
    receipt = {"run_id": str(uuid4()), "gate_id": args["gate_id"], "accepted": True}
    writes = []

    def handler(http):
        writes.append(http)
        return httpx.Response(202, json={"data": receipt})

    async with connected(handler, mock_hg) as session:
        tools = {item.name: item for item in (await session.list_tools()).tools}
        assert command in tools and not tools[command].annotations.readOnlyHint
        result = await session.call_tool(command, args)
        assert not result.isError and result.structuredContent["accepted"] is True
        assert "get_gate" in result.structuredContent["message"] and "get_run" in result.structuredContent["message"]
        assert result.structuredContent["run_id"] == receipt["run_id"]
    assert len(writes) == 1 and writes[0].method == "POST"
    assert writes[0].url.path == f"/api/external/v1/gates/{args['gate_id']}/{route}"
    assert UUID(writes[0].headers["Idempotency-Key"]).version == 4
    command_body = json.loads(writes[0].content)
    assert command_body == {"expected_gate_version": 7, **arguments}
    if command == "request_rework":
        assert command_body["keep_changes"] is False


@pytest.mark.parametrize("command", ["approve", "request_rework"])
@pytest.mark.parametrize("code", ["ARTIFACT_VERSION_MISMATCH", "GATE_VERSION_CONFLICT"])
async def test_gate_version_conflict_includes_stable_code_and_no_replay(mock_hg, command, code):
    calls = []

    def handler(request):
        calls.append(request)
        return httpx.Response(409, json={"error": {
            "code": code, "message": "internal-secret",
        }})

    args = {
        "gate_id": str(uuid4()), "expected_gate_version": 4,
        "reviewed_artifact_version_ids": [str(uuid4())],
    }
    if command == "request_rework":
        args.update(instruction="Update report", keep_changes=False)
    async with connected(handler, mock_hg) as session:
        result = await session.call_tool(command, args)
        assert result.isError and result.structuredContent["code"] == code
        assert not result.structuredContent["retryable"]
        assert "get_gate" in result.structuredContent["message"]
        assert "internal-secret" not in result.model_dump_json()
    assert len(calls) == 1


@pytest.mark.parametrize("command", ["approve", "request_rework"])
async def test_gate_decision_network_loss(mock_hg, command):
    calls = []

    def handler(request):
        calls.append((request.content, request.headers["Idempotency-Key"]))
        raise httpx.ReadTimeout("private-data")

    args = {
        "gate_id": str(uuid4()), "expected_gate_version": 4,
        "reviewed_artifact_version_ids": [str(uuid4())],
    }
    if command == "request_rework":
        args.update(instruction="private-data", keep_changes=False)
    async with connected(handler, mock_hg) as session:
        result = await session.call_tool(command, args)
        assert result.isError and result.structuredContent["code"] == "OUTCOME_UNKNOWN"
        assert not result.structuredContent["retryable"]
        assert "private-data" not in result.model_dump_json()
    assert len(calls) == 2 and calls[0] == calls[1]


async def test_approval_and_rework_invalid_arguments_no_http(mock_hg):
    calls = []
    mock_hg(lambda request: calls.append(request))
    server = build_server()
    base = {"gate_id": str(uuid4()), "expected_gate_version": 4}
    for arguments in ({}, {"reviewed_artifact_version_ids": ["latest"]},
                      {"reviewed_artifact_version_ids": [], "actor": "admin"}):
        assert (await server.call_tool("approve", {**base, **arguments})).isError
    rework = {**base, "instruction": "update", "keep_changes": True}
    for extra in (
        {"instruction": ""}, {"instruction": " \t"}, {"keep_changes": 0}, {"session_policy": "auto"},
        {"selected_message_ids": ["bad-id"]}, {"requested_by": "owner"},
    ):
        result = await server.call_tool("request_rework", {**rework, **extra})
        assert result.isError and result.structuredContent["code"] == "INVALID_ARGUMENT"
    assert not calls
