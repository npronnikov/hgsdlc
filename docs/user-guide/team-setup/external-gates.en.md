# Jenkins and GitLab CI external gates

An `external_gate` node starts a Jenkins job or GitLab CI pipeline, waits for its result, and follows `on_success`, `on_rework`, or `on_timeout`. Connection settings belong to the project; the Flow names only the provider type. [Русская версия](external-gates.md).

## Before you begin

1. Ensure the backend can reach Jenkins/GitLab and the selected job or pipeline can check the Run branch. HG SDLC pushes the working branch to the remote when entering the gate and passes its name to the external system.
2. Set the required `HGSDLC_SECRET_STORE_ENCRYPTION_KEY` so adapter secrets survive backend restarts encrypted in the database. Without it, the backend will not start. For `CALLBACK`, also set `HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL` to a URL the external system can reach. See [local installation](../getting-started/local-installation.md#настроить-external-gates) or [Docker Compose](../getting-started/docker-installation.md).
3. Prepare a Jenkins username and API token or a GitLab access token with access to the target project and pipeline. Enter the secret separately from YAML; it cannot be read back.

## Create and test an adapter

A member of the project's team (except `PRODUCT_OWNER`), an `ADMIN`, or a `FLOW_CONFIGURATOR` opens **project settings → External Gates**, adds an adapter, and selects **Jenkins** or **GitLab CI**. Enter a name, connection YAML, secret, completion mode, and timeout. For `POLLING`, also set the poll interval. Save the adapter and use **Test connection**. It must be `ACTIVE` to be selected for a Run.

Jenkins YAML example (the separate secret is the API token for `svc-hgsdlc`):

```yaml
connection:
  baseUrl: https://jenkins.example.internal
  username: svc-hgsdlc
job:
  path: folder/job-name
```

`job.path` is a job path, not a full URL. Put optional parameters in `job.parameters`; `HGSDLC_*` names are reserved.

GitLab CI YAML example (the separate secret is an access token):

```yaml
connection:
  baseUrl: https://gitlab.example.internal
project:
  id: group/project
  ref: main
```

`project.id` accepts a numeric ID or `namespace/project`. `project.ref` selects the pipeline configuration ref; use the supplied Run branch variables for the code under test instead. Optional variables go in `project.variables`, excluding reserved `HGSDLC_*` names.

## Add a node to the Flow

```yaml
- id: ci_check
  title: Check changes in CI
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

Replace `implement`, `done`, and `failed` with your Flow node IDs. All three transitions are required; `on_rework` targets an AI/command node. Do not put adapter IDs, secrets, or completion mode in Flow YAML. On launch, one active adapter of the required type in the project is selected automatically; with several, select one in the launch form. With none, no Run is created. A schedule pins its adapter choices when saved and rechecks them before every launch.

HG SDLC passes `HGSDLC_RUN_ID`, `HGSDLC_RUN_BRANCH`, and `HGSDLC_REPO_<ALIAS>_BRANCH`. Configure the job/pipeline to check out the supplied branch, or it may test `main` instead of the Run changes.
Declare the corresponding string job parameters in Jenkins; in `CALLBACK`, also declare `HGSDLC_GATE_ID` and `HGSDLC_CALLBACK_URL`. GitLab receives these as pipeline variables.

## Receive the result

| Mode | External system setup |
| --- | --- |
| `POLLING` | No callback is needed. HG SDLC polls the Jenkins queue/build or GitLab pipeline until a result or timeout. |
| `CALLBACK` | Store the adapter callback token shown once in Jenkins/GitLab secrets. In a final job/pipeline step, send the result to the supplied `HGSDLC_CALLBACK_URL` with `Authorization: Bearer hgdcb_…` and a unique `X-HGSDLC-Event-Id`. |

In `CALLBACK`, HG SDLC passes `HGSDLC_GATE_ID` and `HGSDLC_CALLBACK_URL` as Jenkins job parameters or GitLab pipeline variables. The token is not supplied at launch; the external system reads its stored secret. For the generic callback, send `{"status":"success","details":{}}` or `{"status":"failure","details":{}}`; see the [HTTP contract and response codes](../reference/api-and-webhooks.md#external-gate-callback). If the token is lost, rotate it in project settings and update the job/pipeline secret. Switching the completion mode of an active adapter can cause gates already waiting for a result to time out.

Example shell step for a Jenkins job or GitLab pipeline: inject `HGSDLC_CALLBACK_TOKEN` from Jenkins Credentials or a protected GitLab variable. `origin` must point to the Run repository; for multiple repositories, use the relevant `HGSDLC_REPO_<ALIAS>_BRANCH` variables and check out each repository. In `POLLING`, the callback block is skipped.

```bash
git fetch origin "$HGSDLC_RUN_BRANCH"
git checkout --detach FETCH_HEAD
set +e
./gradlew test
result=$?
set -e
if [ -n "${HGSDLC_CALLBACK_URL:-}" ]; then
  status=success
  [ "$result" -eq 0 ] || status=failure
  curl --fail-with-body -X POST "$HGSDLC_CALLBACK_URL" \
    -H "Authorization: Bearer $HGSDLC_CALLBACK_TOKEN" \
    -H "X-HGSDLC-Event-Id: ${HGSDLC_GATE_ID}:completed" \
    -H 'Content-Type: application/json' \
    -d "{\"status\":\"$status\",\"details\":{}}"
fi
exit "$result"
```

Success follows `on_success`. Jenkins `FAILURE`/`UNSTABLE` and GitLab `failed` follow `on_rework`; cancellation or an unknown result can be a technical failure routed to the failure node. `on_timeout` marks the Run `FAILED` even if it leads to a terminal node.

## Diagnose a problem

Open Run → External Gates for attempts and the HTTP exchange log with secrets redacted. For `AUTH_FAILURE`, check token and permissions; for `JOB_NOT_FOUND` or `PROJECT_NOT_FOUND`, check `job.path` or `project.id`; for connectivity errors, check the network and `baseUrl`. If trigger delivery is unknown (`DELIVERY_UNKNOWN`), first inspect the external system because the job/pipeline may have started, then use manual Retry dispatch. In `CALLBACK`, check callback URL reachability and the secret; in `POLLING`, check the interval and timeout.

[Team setup](README.md) · [Flow YAML](../reference/flow-yaml.md) · [Specification](../../spec/execution/external_gate/spec.md)
