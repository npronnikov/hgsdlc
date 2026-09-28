---
key: capabilities/integrations/webhooks-external-api
title: External API and webhooks
group: Integrations
order: 25
status: implemented
last_updated: 2026-09-25
id: INT-001
domain: integrations
---

# External API and webhooks

Connect HG SDLC to CI or an issue tracker: the external system can launch Flows, and the platform can report progress back to it. API launches use access keys; event exchange uses webhooks.

## Who is involved

- An external system with an API key launches a Run through the External API.
- An external system calls a configured inbound webhook.
- HG SDLC sends events to configured outbound notification destinations.
- `ADMIN` manages API keys; authorized operators configure webhooks.

## External API

1. An administrator creates an API key and immediately saves the displayed secret.
2. The client includes the key in the launch request.
3. The system checks the key, project scope, and launch parameters.
4. A Run is created with the source `external_api`.
5. A revoked key no longer accepts new requests.

The secret is stored as a hash for verification and is not returned again after creation.

## Inbound webhooks

1. An operator creates a named inbound webhook configuration.
2. The external system calls `/api/webhooks/in/{name}` with the agreed data.
3. The system checks the configuration and performs the associated action.
4. The association between the webhook and the Run is saved for diagnostics.

## Outbound webhooks

1. An operator creates a recipient destination and selects events and authentication parameters.
2. When a Run event occurs, the system constructs an HTTP request.
3. The delivery result is recorded in the outbound notification history.
4. The user can view the Run's delivery history.

## Things to consider

- An invalid or revoked API key is rejected before the action executes.
- When launching through the External API, send the `Idempotency-Key` header. To retry the same request, reuse the original key and the same data; a new key indicates a separate request.
- A notification recipient's error does not change the Run status already recorded.
- Webhook/API secrets are not returned in plain text in ordinary read API responses.

## Where to find it

- External API: `POST /api/external/v1/runs/launch`.
- API keys: `/api/settings/api-keys`.
- Inbound event reception: `POST /api/webhooks/in/{name}`.
- Webhook configuration: `/api/webhooks/inbound`, `/api/webhooks/outbound`.

## Further reading

- [Launching a Flow](../execution/run-launch.md)
- [Run Lifecycle](../../../../spec/execution/run_lifecycle/spec.md)
- [API Keys](../../../../spec/api_keys/spec.md)
- [Webhooks](../../../../spec/webhooks/spec.md)
