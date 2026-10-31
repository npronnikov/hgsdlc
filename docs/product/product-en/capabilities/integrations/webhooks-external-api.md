---
key: capabilities/integrations/webhooks-external-api
title: External API and webhooks
group: Integrations
order: 25
status: implemented
last_updated: 2026-10-31
id: INT-001
domain: integrations
---

# External API and webhooks

Connect HG SDLC to CI or an issue tracker: the external system can launch Flows, and the platform can report progress back to it. API launches use access keys; event notifications use outbound webhooks.

## Who is involved

- An external system with an API key launches a Run through the External API.
- HG SDLC sends events to configured outbound notification destinations.
- `ADMIN` manages API keys; users who can edit project settings manage that project's webhooks.

## External API

1. An administrator creates an API key and immediately saves the displayed secret.
2. The client includes the key in the launch request.
3. The system checks the key, project scope, and launch parameters.
4. A Run is created with the source `external_api`.
5. A revoked key no longer accepts new requests.

The secret is stored as a hash for verification and is not returned again after creation.

## Outbound webhooks

1. Open **Project Settings → Webhooks**, create a recipient destination, and select an event and authentication parameters.
2. Enable outbound webhooks for that project. They are disabled by default.
3. For each Run event, the platform sends requests only to matching destinations in that Run's project.
4. Delivery results appear in the Run history. Turning webhooks off stops notifications only; human and external gates keep working.

Destinations are selected by project and event when the notification is sent, including for existing Runs. You do not select them when launching a Flow.

## Things to consider

- An invalid or revoked API key is rejected before the action executes.
- When launching through the External API, send the `Idempotency-Key` header. To retry the same request, reuse the original key and the same data; a new key indicates a separate request.
- A notification recipient's error does not change the Run status already recorded.
- Webhook/API secrets are not returned in plain text in ordinary read API responses.
- Upgrading to project settings deletes the old outbound webhook configurations and their delivery history.

## Where to find it

- External API: `POST /api/external/v1/runs/launch`.
- API keys: `/api/settings/api-keys`.
- Webhook settings: `/api/projects/{projectId}/webhooks/settings` and `/api/projects/{projectId}/webhooks/outbound`.
- Run delivery history: `/api/runs/{runId}/outbound-records`.

## Further reading

- [Launching a Flow](../execution/run-launch.md)
- [Run Lifecycle](../../../../spec/execution/run_lifecycle/spec.md)
- [API Keys](../../../../spec/api_keys/spec.md)
- [Webhooks](../../../../spec/webhooks/spec.md)
