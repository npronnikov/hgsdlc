---
key: capabilities/integrations/webhooks-external-api
title: External API and webhooks
group: Integrations
order: 25
status: implemented
last_updated: 2026-12-31
id: INT-001
domain: integrations
---

# External API and webhooks

Connect HG SDLC to CI or an issue tracker: the external system can launch Flows, and the platform can report progress back to it. API launches use access keys; event notifications use outbound webhooks.

## Who is involved

- HG SDLC sends events to configured outbound notification destinations.
- `ADMIN` manages API keys; users who can edit project settings manage that project's webhooks.

## External API

Use a `SYSTEM` key for CI when the project and Flow are already known. Use a `USER` key for a coding agent or an HTTP client acting on someone's behalf.

1. In API key settings, enter a name, a future expiry and at least one project. For `USER` select an active user. Their current permissions and assignments limit actions within those projects. The shared catalog lists published Flows, skills, subagents and global rule templates (`kind=template`).
2. Save the secret in the client’s secret store as soon as it appears. Send `Authorization: ApiKey <secret>` over HTTPS. HG shows the secret once. Revoke the key to disable an integration. Issue another key to change its type or actor.
3. For MCP, install `hg-mcp` (Python 3.11+) and configure your client to run `hg-mcp` over stdio. Set `HG_BASE_URL` to the HG address without the API path and pass the `USER` secret in `HG_API_KEY`. You can list the tools offline. Call `list_projects` to verify access. [MCP setup](../../../../../tools/hg-mcp/README.md).

### Direct CI request

Set `PROJECT_ID` to the project UUID and `FLOW` to the canonical Flow name. Generate a UUID for `REQUEST_ID` once per operation and retain it until you know the outcome. This example uses `curl` and `jq`. Inject the secret from the CI secret store with command tracing disabled.

```sh
# HG_BASE_URL, HG_API_KEY, PROJECT_ID, FLOW, REQUEST_ID
payload=$(jq -nc --arg project "$PROJECT_ID" --arg flow "$FLOW" \
  '{project_id:$project,flow_canonical_name:$flow,feature_request:"Validate the release branch"}')
run_id=$(curl --fail-with-body --silent --show-error \
  -H "Authorization: ApiKey $HG_API_KEY" \
  -H "Idempotency-Key: $REQUEST_ID" -H 'Content-Type: application/json' \
  --data-binary "$payload" "$HG_BASE_URL/api/external/v1/runs/launch" | jq -er '.run_id') || exit 1
curl --fail-with-body --silent --show-error -H "Authorization: ApiKey $HG_API_KEY" \
  "$HG_BASE_URL/api/external/v1/runs/$run_id"
```

A `SYSTEM` launch response (201) contains only `run_id`. Given a Run ID in an allowed project, the status response contains `run_id` and `status`. A `USER` launch returns the usual creation response. Reading the Run also shows attempts and the current gate. The launch source is `external_api`. Check the actor, key ID and issuer in the Run audit and activity journal.

### Routes and access

MCP exposes 24 tools with a `USER` key. The Key column lists the key types for direct HTTP. See [OpenAPI](../../../../spec/external-api/openapi.yaml) for request and response schemas. Project operations require permission for the specific resource and action, including the assigned review role.

| MCP tool | HTTP under `/api/external/v1` | Key |
|---|---|---|
| `list_projects` | `GET /projects` | `USER` |
| `list_flows` | `GET /flows` | `USER` |
| `list_skills` | `GET /skills` | `USER` |
| `list_subagents` | `GET /subagents` | `USER` |
| `list_rules` | `GET /rules` | `USER` |
| `start_run` | `POST /runs/launch` | `USER`, `SYSTEM` |
| `list_runs` | `GET /projects/{project_id}/runs` | `USER` |
| `get_run` | `GET /runs/{run_id}` | `USER`, `SYSTEM` |
| `cancel_run` | `POST /runs/{run_id}/cancel` | `USER` |
| `list_run_events` | `GET /runs/{run_id}/events` | `USER` |
| `get_log` | `GET /runs/{run_id}/nodes/{node_execution_id}/log` | `USER` |
| `list_gate_inbox` | `GET /gates/inbox` | `USER` |
| `get_gate` | `GET /gates/{gate_id}` | `USER` |
| `get_artifact` | `GET /gates/{gate_id}/artifacts/{artifact_version_id}/download` | `USER` |
| `list_gate_changes` | `GET /gates/{gate_id}/changes` | `USER` |
| `get_gate_diff` | `GET /gates/{gate_id}/diff` | `USER` |
| `submit_input` | `POST /gates/{gate_id}/submit-input` | `USER` |
| `answer_clarification` | `POST /gates/{gate_id}/answer-clarification` | `USER` |
| `approve` | `POST /gates/{gate_id}/approve` | `USER` |
| `request_rework` | `POST /gates/{gate_id}/request-rework` | `USER` |
| `start_review` | `POST /gates/{gate_id}/start-review` | `USER` |
| `list_review_comments` | `GET /gates/{gate_id}/review-comments` | `USER` |
| `add_review_comment` | `POST /gates/{gate_id}/review-comments` | `USER` |
| `submit_review_decision` | `POST /gates/{gate_id}/review-decision` | `USER` |

### Follow a Run through a decision

1. Use `id` from `list_projects` as `project_id` and `flow_canonical_name` from `list_flows`. Pass both and a task description in `feature_request` to `start_run`. Check `get_run`, then use `list_run_events` or call `get_log` with the relevant node execution ID.
2. Find an assignment in `list_gate_inbox` and open `get_gate`. Check `allowed_actions` and `gate_version`. For `submit_input` copy keys and paths from `input.contracts`, use `scope=run` and supply either `text` or `content_base64` per file. Match `answer_clarification` answers to `clarification.original_form`.
3. [Inspect the gate files](../artifacts/workspace-code-artifacts.md) before deciding. Supply `reviewed_artifact_version_ids` to `approve`, including `[]` when there are no files. Give `request_rework` an instruction and `keep_changes`. Setting it to `false` can discard edits.
4. For role review, `start_review` opens the cycle with an initial verdict. Select the path and repository’s `review_head_sha` from `list_gate_changes` for `get_gate_diff`. Use an empty SHA for Run files. Include `expected_gate_version` for working tree changes and Run files. Check the selection and slot version before commenting. Vote with the current cycle version and assigned role. Other roles may still need to vote after `submit_review_decision`.
5. For gate commands, `202 Accepted` confirms queue admission. The worker can still reject the command. Read `get_gate` and `get_run` again. A `200` on a comment, clarification answer or vote confirms that action. Check the resulting Run status separately.

### Retries and lost responses

Every external POST requires a UUID in `Idempotency-Key`. To retry within the receipt lifetime, reuse the API key, UUID, URL and request body. Use a fresh UUID for a different operation. On a version conflict, reload the gate and check the files and permissions again.

To stop one run, pass its UUID as `run_id` to `cancel_run`. The key must cover the project and its user must have permission to operate that run. HTTP 200 returns the actual status of `CANCELLED`, `COMPLETED` or `FAILED`. After HTTP 202 (`STOPPING`) or a lost response, check `get_run` with that ID. MCP sends cancellation once.

MCP can retry other commands once within the same invocation using the same UUID. On `OUTCOME_UNKNOWN` first check `list_runs`, `get_run`, `get_gate` or `list_review_comments`. Another MCP call creates a separate command. If the outcome is still uncertain, ask an operator to reconcile it.

### Moving to typed keys

Before upgrading, inventory integrations by key name and project. The migration revokes all old keys, including expired keys without a revocation date. It preserves existing revocation dates and historical Run authorship. After upgrading, sign in through the UI, issue keys of the appropriate type and replace the secrets in HTTP clients, CI and MCP. Verify project discovery with `USER`, test launch and status in an allowed project and match the actor and key ID in the journal. To remove MCP, delete its client entry and revoke its key. [Rollback procedure in Russian](../../../../spec/api_keys/design.md#rollback).

## Outbound webhooks

1. Open **Project Settings → Webhooks**, create a recipient destination, and select an event and authentication parameters.
2. Enable outbound webhooks for that project. They are disabled by default.
3. For each Run event, the platform sends requests only to matching destinations in that Run's project.
4. Delivery results appear in the Run history. Turning webhooks off stops notifications only; human and external gates keep working.

Destinations are selected by project and event when the notification is sent, including for existing Runs. You do not select them when launching a Flow.

## Things to consider

- An invalid or revoked API key is rejected before the action executes.
- A notification recipient's error does not change the Run status already recorded.
- Webhook/API secrets are not returned in plain text in ordinary read API responses.
- Upgrading to project settings deletes the old outbound webhook configurations and their delivery history.

## Where to find it

- API keys: `/api/settings/api-keys`.
- Webhook settings: `/api/projects/{projectId}/webhooks/settings` and `/api/projects/{projectId}/webhooks/outbound`.
- Run delivery history: `/api/runs/{runId}/outbound-records`.

## Further reading

- [Launching a Flow](../execution/run-launch.md)
- [Run Lifecycle](../../../../spec/execution/run_lifecycle/spec.md)
- [API Keys](../../../../spec/api_keys/spec.md)
- [Webhooks](../../../../spec/webhooks/spec.md)
