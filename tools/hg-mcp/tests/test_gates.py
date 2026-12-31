from uuid import uuid4

import httpx
import pytest
from mcp.shared.memory import create_connected_server_and_client_session

from hg_mcp.server import build_server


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
