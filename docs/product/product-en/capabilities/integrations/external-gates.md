---
key: capabilities/integrations/external-gates
title: Jenkins and GitLab CI external gates
group: Integrations
order: 27
status: implemented
last_updated: 2026-11-14
id: INT-003
domain: integrations
---

# Jenkins and GitLab CI external gates

Check Run changes in an external Jenkins job or GitLab CI pipeline and continue the Flow according to the result. An `external_gate` node starts the check, waits for completion, and routes the Run through `on_success`, `on_rework`, or `on_timeout`.

## Prepare the connection

A member of the project's team (except `PRODUCT_OWNER`), an `ADMIN`, or a `FLOW_CONFIGURATOR` creates an adapter in **project settings → External Gates**. Enter its provider, name, connection YAML, separate secret, and timeout. Jenkins requires `connection.baseUrl`, `connection.username`, `job.path`, and the user's API token. GitLab CI requires `connection.baseUrl`, `project.id`, `project.ref`, and an access token. Test the connection; the adapter must be `ACTIVE` for launch. The backend requires `HGSDLC_SECRET_STORE_ENCRYPTION_KEY`; adapter secrets are stored in the shared encrypted integration secret store. Existing External Gate references remain valid after upgrade with the original encryption key.

```yaml
# Jenkins
connection:
  baseUrl: https://jenkins.example.internal
  username: svc-hgsdlc
job:
  path: folder/job-name
```

```yaml
# GitLab CI
connection:
  baseUrl: https://gitlab.example.internal
project:
  id: group/project
  ref: main
```

Enter the secret in its own field, not in YAML. The platform no longer sends
Run parameters automatically: set their names, including `HGSDLC_*`, and
values explicitly in `request.parameters`. For `CALLBACK` mode, for example:

```yaml
request:
  parameters:
    - name: HGSDLC_RUN_ID
      value: '${run.id}'
      in: body
    - name: REPOSITORIES
      value: '${repositories}'
      in: body
    - name: HGSDLC_CALLBACK_URL
      value: '${gate.callback_url}'
      in: body
```

Parameters can be sent in the `body`, `header`, or `query`. Expressions can
use `run`, `env`, `repositories`, and `gate`. Existing `job.parameters` and
`project.variables` keep literal values: `${...}` is not evaluated there.
`POLLING` does not need a callback URL parameter.

## Configure the Flow and launch

```yaml
- id: ci_check
  title: Check the change
  type: external_gate
  adapter:
    type: gitlab # or jenkins
  on_success:
    transition: done
  on_rework:
    transition: implement
    max_loop_count: 2
    keep_changes: true
    session_policy: new_session
  on_timeout:
    transition: failed
```

Use actual node IDs from your Flow. The node declares the provider type, not a particular adapter ID or secret. One active adapter of that type in the project is selected automatically; several require a choice in the launch form. A schedule pins its adapters when saved and checks the bindings before every launch.

Before the external check, HG SDLC pushes the Run working branch. Pass the
branch references needed by the job/pipeline through `request.parameters`;
`${repositories}` contains `repo_url` and `work_branch` for each repository.
The job/pipeline must check out the indicated branch. GitLab `project.ref`
selects the pipeline launch ref; it does not replace checkout of the Run branch.

## Receive a result and diagnose failures

| Mode | Behavior |
| --- | --- |
| `POLLING` | The platform polls the Jenkins queue/build or GitLab pipeline until a result or timeout. Set a poll interval. |
| `CALLBACK` | The job/pipeline sends JSON with `status: success` or `failure` to a URL explicitly supplied through `${gate.callback_url}`. It needs the adapter callback token stored in the external system, `Authorization: Bearer hgdcb_…`, and a unique `X-HGSDLC-Event-Id`. |

For `CALLBACK`, set `HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL` to an address reachable from the external system. The callback token is shown once; rotate it if lost and update the job/pipeline secret. Success follows `on_success`, a business rejection follows `on_rework`, and a timeout follows `on_timeout` and marks the Run `FAILED`. Technical errors go to the failure node. If trigger delivery is unknown, inspect Jenkins/GitLab first, then use manual Retry dispatch.

Before upgrading active adapters, add every expected parameter to their
YAML and finish active Runs. Their settings snapshots are not rewritten;
an old callback snapshot without an explicit URL is rejected before dispatch.

Run → External Gates shows attempts and the HTTP exchange log with secrets redacted. Check token permissions, server address, job/project, and callback URL reachability when diagnosing errors.

## Further reading

- [Step-by-step guide and callback contract](../../../../user-guide/team-setup/external-gates.en.md)
- [External API and webhooks](webhooks-external-api.md)
- [External gate specification](../../../../spec/execution/external_gate/spec.md)
