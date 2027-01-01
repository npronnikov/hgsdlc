import asyncio
import base64
import difflib
import importlib
import json
import pkgutil
import sys
from pathlib import Path
from uuid import UUID, uuid4

import httpx
import pytest
import yaml
from jsonschema import Draft202012Validator, FormatChecker
from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client
from mcp.server.fastmcp import FastMCP
from mcp.shared.memory import create_connected_server_and_client_session
from openapi_spec_validator import validate

from hg_mcp import tools
from hg_mcp.client import HgClient
from hg_mcp.server import build_server

# Deliberately independent of the generator, SDK and HTTP spec. Change only with the v1 contract.
EXPECTED = {
    "list_projects": ("GET", "/projects"),
    "list_flows": ("GET", "/flows"),
    "list_skills": ("GET", "/skills"),
    "list_subagents": ("GET", "/subagents"),
    "list_rules": ("GET", "/rules"),
    "start_run": ("POST", "/runs/launch"),
    "cancel_run": ("POST", "/runs/{run_id}/cancel"),
    "list_runs": ("GET", "/projects/{project_id}/runs"),
    "get_run": ("GET", "/runs/{run_id}"),
    "get_log": ("GET", "/runs/{run_id}/nodes/{node_execution_id}/log"),
    "list_run_events": ("GET", "/runs/{run_id}/events"),
    "get_artifact": ("GET", "/gates/{gate_id}/artifacts/{artifact_version_id}/download"),
    "list_gate_inbox": ("GET", "/gates/inbox"),
    "get_gate": ("GET", "/gates/{gate_id}"),
    "list_gate_changes": ("GET", "/gates/{gate_id}/changes"),
    "get_gate_diff": ("GET", "/gates/{gate_id}/diff"),
    "submit_input": ("POST", "/gates/{gate_id}/submit-input"),
    "answer_clarification": ("POST", "/gates/{gate_id}/answer-clarification"),
    "approve": ("POST", "/gates/{gate_id}/approve"),
    "request_rework": ("POST", "/gates/{gate_id}/request-rework"),
    "start_review": ("POST", "/gates/{gate_id}/start-review"),
    "list_review_comments": ("GET", "/gates/{gate_id}/review-comments"),
    "add_review_comment": ("POST", "/gates/{gate_id}/review-comments"),
    "submit_review_decision": ("POST", "/gates/{gate_id}/review-decision"),
}
SYSTEM = {"start_run", "get_run"}
SPEC = Path(__file__).resolve().parents[3] / "docs/spec/external-api/openapi.yaml"
SNAPSHOT = Path(__file__).with_name("test_tools_snapshot.json")
PRIVATE = {"base_url", "api_key", "authorization", "client_request_id", "request_id", "idempotency_key",
           "destination", "download_dir", "actor", "actor_id", "claimed_actor", "host", "headers"}
VERBS = {"get", "post", "put", "patch", "delete", "head", "options", "trace"}


def operation_map(spec):
    registered = {}
    for route, item in spec["paths"].items():
        for method, operation in item.items():
            if method not in VERBS:
                continue
            operation_id = operation["operationId"]
            assert operation_id not in registered, operation_id
            assert EXPECTED[operation_id] == (method.upper(), route)
            registered[operation_id] = operation
    assert len(registered) == len(EXPECTED) == 24
    assert set(registered) == set(EXPECTED)
    assert all(operation["x-key-types"] == (
        ["USER", "SYSTEM"] if name in SYSTEM else ["USER"]
    ) for name, operation in registered.items())
    return registered


@pytest.fixture(scope="module")
def spec():
    document = yaml.safe_load(SPEC.read_text(encoding="utf-8"))
    validate(document)
    return document


@pytest.fixture(scope="module")
def operations(spec):
    return operation_map(spec)


def resolve(spec, schema):
    if "$ref" in schema:
        result = spec
        for key in schema["$ref"].split("/")[1:]:
            result = result[key]
        return resolve(spec, result)
    if "allOf" not in schema:
        return schema
    joined = {"type": "object", "properties": {}, "required": []}
    for ref in schema["allOf"]:
        part = resolve(spec, ref)
        joined["properties"].update(part.get("properties", {}))
        joined["required"].extend(part.get("required", []))
    return joined


def request_schema(spec, operation):
    fields, required = {}, set()
    for raw in operation.get("parameters", []):
        param = resolve(spec, raw)
        if param["in"] == "header":
            continue
        fields[param["name"]] = param["schema"]
        if param.get("required"):
            required.add(param["name"])
    body = operation.get("requestBody", {}).get("content", {}).get("application/json", {}).get("schema", {})
    body = resolve(spec, body)
    assert not fields.keys() & body.get("properties", {}).keys()
    fields.update(body.get("properties", {}))
    required.update(body.get("required", ()))
    return {"type": "object", "properties": fields, "required": sorted(required)}


def comparable(schema):
    # Optional None is an MCP omission marker. It is not sent as JSON null.
    variants = [item for item in schema.get("anyOf", [schema]) if item.get("type") != "null"]
    assert len(variants) == 1
    choice = variants[0]
    if "const" in choice:
        return {**choice, "enum": [choice["const"]]}
    return choice


def compare_types(api, mcp, wire, sdk, path):
    wire = comparable(resolve(api, wire))
    sdk = resolve(mcp, comparable(sdk))
    if "type" not in wire:
        assert not sdk.get("type"), path
        return
    assert wire["type"] == sdk.get("type"), path
    if wire.get("format") == "uuid":
        assert sdk.get("format") == "uuid", path
    for field in ("minimum", "maximum", "enum", "pattern"):
        if field in wire or field in sdk:
            assert wire.get(field) == sdk.get(field), (path, field, wire.get(field), sdk.get(field))
    if wire["type"] == "array":
        compare_types(api, mcp, wire["items"], sdk["items"], path + "[]")
    if wire["type"] != "object":
        return
    fields = dict(wire.get("properties", {}))
    if path == "submit_input.artifacts[]":
        # The local XOR form converts text to content_base64 at the HTTP boundary.
        assert "content_base64" in wire["required"] and "text" not in fields
        fields["text"] = {"type": "string"}
    required = set(wire.get("required", []))
    if path == "submit_input.artifacts[]":
        required.remove("content_base64")
    assert set(sdk.get("properties", {})) == set(fields), (path, sdk.get("properties", {}).keys() ^ fields.keys())
    assert set(sdk.get("required", [])) == required, path
    assert not set(fields) & PRIVATE
    for key, value in fields.items():
        compare_types(api, mcp, value, sdk["properties"][key], path + "." + key)
    additional = wire.get("additionalProperties")
    if isinstance(additional, dict):
        compare_types(api, mcp, additional, sdk["additionalProperties"], path + ".*")


def descriptor(tool):
    return {
        "name": tool.name, "description": tool.description,
        "annotations": tool.annotations.model_dump(mode="json", exclude_none=True),
        "inputSchema": tool.inputSchema,
    }


@pytest.fixture(scope="module")
def offline(tmp_path_factory):
    cwd = tmp_path_factory.mktemp("offline")
    params = StdioServerParameters(
        command=str(Path(sys.executable).with_name("hg-mcp")),
        cwd=cwd,
        env={"HG_BASE_URL": "http://127.0.0.1:1", "HG_API_KEY": ""},
    )

    async def probe():
        async with stdio_client(params) as (read, write):
            async with ClientSession(read, write) as session:
                await session.initialize()
                page = await session.list_tools()
                assert page.nextCursor is None
                return page.tools

    return asyncio.run(probe())


async def test_complete_registration_without_hg(offline, operations):
    assert set(operations) == {item.name for item in offline} == EXPECTED.keys()
    assert len(offline) == len(EXPECTED)
    contributions = []
    for folder in pkgutil.iter_modules(tools.__path__):
        module_name = folder.name
        module = importlib.import_module(f"{tools.__name__}.{module_name}")
        server = FastMCP("module test")
        module.register(server, HgClient())
        local = await server.list_tools()
        assert local, module_name
        contributions.extend(tool.name for tool in local)
    assert sorted(contributions) == sorted(EXPECTED)


def test_operation_removed_from_openapi_breaks_contract(spec):
    paths = dict(spec["paths"])
    del paths[EXPECTED["get_gate"][1]]
    with pytest.raises(AssertionError):
        operation_map({**spec, "paths": paths})


def test_input_descriptors(spec, operations, offline):
    for tool in offline:
        assert tool.description and tool.description.strip()
        source = tool.inputSchema
        assert not set(source["properties"]) & PRIVATE
        wire = request_schema(spec, operations[tool.name])
        read = EXPECTED[tool.name][0] == "GET" and tool.name != "get_artifact"
        assert tool.annotations.readOnlyHint is read
        if tool.name in {"list_projects", "list_flows", "list_rules", "list_skills", "list_subagents"}:
            assert not {"project_id", "api_key", "destination", "request_id"} & source["properties"].keys()
        if tool.name == "get_artifact":
            assert set(source["required"]) == {"gate_id", "artifact_version_id", "expected_gate_version"}
            assert "run_id" not in source["properties"]
            assert source["properties"]["mode"]["enum"] == ["preview", "download"]
            wire["properties"]["mode"] = source["properties"]["mode"]
        if tool.name == "start_run":
            assert {"project_id", "flow_canonical_name", "feature_request"} <= set(source["required"])
        if tool.name == "cancel_run":
            assert all(key in tool.description for key in ("202", "STOPPING", "get_run", "OUTCOME_UNKNOWN"))
        elif EXPECTED[tool.name][0] == "POST" and tool.name != "start_run":
            assert all(key in tool.description for key in ("202", "get_gate", "get_run"))
        assert "get_gate_command" not in tool.description
        compare_types(spec, source, wire, source, tool.name)


def test_descriptor_snapshot_matches_manual_review(offline):
    actual = json.dumps(sorted((descriptor(tool) for tool in offline), key=lambda x: x["name"]),
                        indent=2, sort_keys=True, ensure_ascii=False) + "\n"
    expected = SNAPSHOT.read_text(encoding="utf-8")
    if expected != actual:
        diff = difflib.unified_diff(expected.splitlines(), actual.splitlines(), fromfile="snapshot", tofile="tools/list")
        pytest.fail("\n".join(diff))


RUN = "20000000-0000-4000-8000-000000000001"
PROJECT = "10000000-0000-4000-8000-000000000001"
GATE = "30000000-0000-4000-8000-000000000001"
SAMPLE_RUN = {
    "run_id": RUN, "project_id": PROJECT, "status": "RUNNING", "resource_version": 1,
    "current_node_id": "step", "current_gate": None, "attempts": [], "artifacts": [],
    "next_attempts_cursor": None, "next_artifacts_cursor": None, "external_gates": [], "error": None,
    "snapshot_changed": False,
}
SAMPLE_LAUNCH = {
    "run_id": RUN, "status": "RUNNING", "flow_canonical_name": "fix", "resource_version": 1,
    "ai_session_mode": "isolated_attempt_sessions", "run_session_id": None, "warnings": [], "model_resolution": None,
}


def validate_wire(spec, schema, value):
    Draft202012Validator({**schema, "components": spec["components"]}, format_checker=FormatChecker()).validate(value)


def test_cancel_status_matches_http_response(spec, operations):
    responses = operations["cancel_run"]["responses"]
    for status, states in [("200", ["CANCELLED", "FAILED", "COMPLETED"]), ("202", ["STOPPING"])]:
        schema = responses[status]["content"]["application/json"]["schema"]
        for state in states:
            validate_wire(spec, schema, {"data": {"run_id": RUN, "status": state}})
        invalid = "STOPPING" if status == "200" else "CANCELLED"
        assert not Draft202012Validator(schema).is_valid({"data": {"run_id": RUN, "status": invalid}})


@pytest.mark.parametrize(("name", "status", "user", "system"), [
    ("start_run", "201", SAMPLE_LAUNCH, {"run_id": RUN}),
    ("get_run", "200", SAMPLE_RUN, {"run_id": RUN, "status": "RUNNING"}),
])
def test_system_projection_is_minimal_and_unambiguous(spec, operations, name, status, user, system):
    success = operations[name]["responses"][status]["content"]["application/json"]["schema"]
    branches = success["properties"]["data"]["oneOf"]
    assert len(branches) == 2
    projections = [resolve(spec, branch) for branch in branches]
    assert all(b["additionalProperties"] is False for b in projections)
    assert {frozenset(b["properties"]) for b in projections} == {frozenset(system), frozenset(user)}
    for data in (user, system):
        validate_wire(spec, success, {"data": data})
    for extra in ({"env": {}}, {"current_gate": None}, {"permissions": []}, {"secret": "fixture"}):
        assert not Draft202012Validator({**success, "components": spec["components"]}).is_valid(
            {"data": {**system, **extra}}
        )


def test_operation_examples_define_effects(offline):
    descriptions = {entry.name: entry.description.lower() for entry in offline}
    assert "duplicate" in descriptions["start_run"] and "git" in descriptions["start_run"]
    assert "publication" in descriptions["approve"]
    assert "other" in descriptions["submit_review_decision"] and "run" in descriptions["submit_review_decision"]


def arguments_for(tool, *, full):
    schema = tool.inputSchema
    samples = {
        "project_id": PROJECT, "gate_id": GATE, "run_id": RUN,
        "flow_canonical_name": "fix", "feature_request": "Проверка", "debug_mode": False,
        "publish_mode": "local", "env": {"TEST": False}, "outbound_hooks": [{"hook_id": str(uuid4())}],
        "repository_aliases": [], "repository_alias_mapping": {}, "flow_repository_alias": "main",
        "repository_branch_overrides": {"main": "release/1"}, "external_gate_bindings": {},
        "search": "текст #проверка +", "cursor": "retry+page/#", "status": "RUNNING",
        "include_repo_urls": True,
        "offset": 0, "source": "stderr", "path": "main/docs/Отчёт + #.md", "review_head_sha": "b" * 40,
        "artifacts": [{"artifact_key": "spec", "path": "spec.md", "scope": "run", "text": "Я\n"}],
        "answers": {"retry": False, "delay": 0}, "initial_verdict": "REWORK",
        "rework": {"instruction": "Test", "keep_changes": False},
        "reviewed_artifact_version_ids": [str(uuid4())], "keep_changes": False, "instruction": "Update file",
        "selected_message_ids": [str(uuid4())], "selected_review_slot_ids": [],
        "expected_discussion_version": "v0", "reviewer_role": "QA", "verdict": "APPROVE",
        "diff_side": "HEAD", "repository_alias": "main", "file_path": "docs/Отчёт + #.md",
        "base_sha": "a" * 40, "head_sha": "b" * 40, "body": "Check the change", "selected_text": "text",
        "range": {"start_line": 1, "start_column": 1, "end_line": 1, "end_column": 5},
        "mode": "download", "review_comments_included": False,
    }
    # For repository selections the mutually exclusive artifact form is tested separately.
    values = {}
    for key in schema["properties"] if full else schema.get("required", []):
        if key == "artifact_context":
            continue
        prop = comparable(schema["properties"][key])
        if key in samples:
            value = samples[key]
        elif prop.get("format") == "uuid":
            value = str(uuid4())
        elif "enum" in prop:
            value = prop["enum"][0]
        elif prop["type"] == "integer":
            value = prop.get("minimum", 0)
        else:
            assert prop["type"] == "string", key
            value = "example"
        values[key] = value
    return values


def http_body(name, arguments):
    body = {key: value for key, value in arguments.items() if key != "gate_id"}
    if name == "cancel_run":
        return {}
    if name == "start_review":
        body.setdefault("initial_verdict", "APPROVE")
    if name == "submit_input":
        artifact = body["artifacts"][0].copy()
        artifact["content_base64"] = base64.b64encode(artifact.pop("text").encode()).decode("ascii")
        body["artifacts"] = [artifact]
    return body


@pytest.mark.parametrize("name", sorted(EXPECTED))
@pytest.mark.parametrize("full", [False, True], ids=["required", "all"])
async def test_minimum_and_full_call(name, full, mock_hg, monkeypatch, tmp_path, operations, offline, spec):
    method, route = EXPECTED[name]
    operation = operations[name]
    tool = next(item for item in offline if item.name == name)
    args = arguments_for(tool, full=full)
    Draft202012Validator(tool.inputSchema, format_checker=FormatChecker()).validate(args)
    path_fields = {key: args[key] for key in tool.inputSchema["properties"] if "{" + key + "}" in route}
    expected_path = "/api/external/v1" + route.format(**path_fields)
    query = {}
    for ref in operation.get("parameters", []):
        param = resolve(spec, ref)
        if param["in"] == "query":
            key = param["name"]
            value = args.get(key, tool.inputSchema["properties"][key].get("default"))
            if value is not None:
                query[key] = str(value).lower() if isinstance(value, bool) else str(value)
                validate_wire(spec, param["schema"], value)
    sent = []
    statuses = [int(code) for code in operation["responses"] if code.startswith("2")]
    status = statuses[-1] if full else statuses[0]

    def handler(request):
        if request.url.path.endswith("/projects") and name != "list_projects":
            assert not sent and dict(request.url.params) == {"limit": "1"}
            return httpx.Response(200, json={"data": {"items": [], "next_cursor": None}})
        sent.append(request)
        if name == "get_artifact":
            return httpx.Response(200, content=b"preview", headers={"Content-Type": "application/octet-stream"})
        data = {"items": [], "next_cursor": None}
        if name == "get_run":
            data = SAMPLE_RUN
        if name == "start_run":
            data = SAMPLE_LAUNCH
        if name == "cancel_run":
            data = {"run_id": RUN, "status": "STOPPING" if status == 202 else "CANCELLED"}
            schema = operation["responses"][str(status)]["content"]["application/json"]["schema"]
            validate_wire(spec, schema, {"data": data})
        elif status == 202:
            data = {"accepted": True, "gate_id": GATE, "run_id": RUN}
        return httpx.Response(status, json={"data": data})

    monkeypatch.setenv("HG_DOWNLOAD_DIR", str(tmp_path))
    mock_hg(handler)
    async with create_connected_server_and_client_session(build_server()) as connection:
        reply = await connection.call_tool(name, args)
        assert not reply.isError, (name, reply.structuredContent)
        assert reply.structuredContent == json.loads(reply.content[0].text)
        if name == "cancel_run":
            assert reply.structuredContent["run_id"] == RUN
            assert reply.structuredContent["status"] == ("STOPPING" if full else "CANCELLED")
            if full:
                assert "get_run" in reply.structuredContent["message"]
        if name.startswith("list_"):
            assert reply.structuredContent["next_cursor"] is None
        if name == "get_artifact":
            if full:
                assert Path(reply.structuredContent["path"]).read_bytes() == b"preview"
            else:
                assert reply.structuredContent["content"] == "preview"
    assert len(sent) == 1
    request = sent[0]
    assert request.method == method and request.url.path == expected_path
    assert request.url.host == "hg.example.org"
    assert dict(request.url.params) == query
    assert request.headers["Authorization"] == "ApiKey fixture-key"
    if method == "POST":
        assert UUID(request.headers["Idempotency-Key"]).version == 4
        payload = json.loads(request.content)
        assert payload == http_body(name, args)
        schema = operation["requestBody"]["content"]["application/json"]["schema"]
        validate_wire(spec, schema, payload)
    else:
        assert not request.content and "Idempotency-Key" not in request.headers
