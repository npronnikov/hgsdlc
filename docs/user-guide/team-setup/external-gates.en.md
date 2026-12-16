# Jenkins and GitLab CI external gates

An `external_gate` node starts a Jenkins job or GitLab CI pipeline, waits for its result, and follows `on_success`, `on_rework`, or `on_timeout`. Connection settings belong to the project; the Flow names only the provider type. [Русская версия](external-gates.md).

## How the provider works

A **provider** (`jenkins` or `gitlab`) implements the CI protocol: it builds the trigger request, parses responses and statuses, fetches failure evidence, and assembles the reason. A **project adapter** stores the connection to a particular job/pipeline, its secret, and completion mode. Adapter YAML describes the connection, not arbitrary HTTP requests or response parsing rules.

On each gate entry:

1. HG SDLC pushes the Run working branch to the remote and creates a separate gate attempt. The Run enters `WAITING_EXTERNAL_GATE`.
2. The provider triggers CI with Run parameters. A successful trigger HTTP response means the job was accepted, not that the checks passed.
3. In `POLLING`, the backend polls CI. In `CALLBACK`, it waits for an incoming result and **does not poll status**. Both modes use the adapter timeout from gate opening, including queue and CI startup time.
4. The final status selects success or rework; for rework, the provider tries to fetch an artifact/report/log. HG SDLC stores a `step_summary` with the reason and applies the Flow transition.

After a backend restart, a waiting gate stays in `WAITING_EXTERNAL_GATE`: polling resumes, while callbacks are accepted until the deadline. Configure the CI job to retry callbacks while the backend is unavailable; if the result is not delivered by the deadline, `on_timeout` applies. If the backend stopped during the CI trigger POST and acceptance is unconfirmed, the attempt becomes `DELIVERY_UNKNOWN`: inspect the external job before manually retrying the trigger.

If the terminal result was already stored, `on_success` and `on_timeout` resume after restart. An interrupted `on_rework` leaves the Run `CRASHED`: inspect the workspace before manual recovery, because rollback may have started.

After rework, the Flow must return to this gate: the remote branch is updated, a new attempt is created, and a new CI check starts. This is not a redelivery of the previous callback.

## Before you begin

1. Ensure the backend can reach Jenkins/GitLab and the selected job or pipeline can check the Run branch. HG SDLC pushes the working branch to the remote when entering the gate. Configure the repository URL and branch parameters in the adapter YAML as shown below.
2. Set the required `HGSDLC_SECRET_STORE_ENCRYPTION_KEY` so adapter secrets survive backend restarts encrypted in the database. Without it, the backend will not start. For `CALLBACK`, also set `HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL` to a URL the external system can reach. See [local installation](../getting-started/local-installation.md#настроить-callback-для-external-gates) or [Docker Compose](../getting-started/docker-installation.md).
3. Prepare a Jenkins username and API token or a GitLab access token with access to the target project and pipeline. Enter the secret separately from YAML; it cannot be read back.

## Create and test an adapter

A member of the project's team (except `PRODUCT_OWNER`), an `ADMIN`, or a `FLOW_CONFIGURATOR` opens **project settings → External Gates**, adds an adapter, and selects **Jenkins** or **GitLab CI**. Enter a name, connection YAML, secret, completion mode, and timeout. For `POLLING`, the form shows the shared interval between polling rounds. Save the adapter and use **Test connection**. It must be `ACTIVE` to be selected for a Run.

Jenkins YAML example (the separate secret is the API token for `svc-hgsdlc`):

```yaml
connection:
  baseUrl: https://jenkins.example.internal
  username: svc-hgsdlc
job:
  path: folder/job-name
```

`job.path` is a job path, not a full URL. Legacy `job.parameters` remain literal,
including `${...}` strings. Parameter names, including `HGSDLC_*`, are configured explicitly.

### Explicit Jenkins and GitLab parameters

In the outbound tab, add parameters directly to the YAML. Below the editor,
a single “YAML example and available variables” section is collapsed by default.
It contains a `request.parameters` example for `body`, `header` and `query`
and the `run`/`env` reference. Values accept text,
placeholders or both.

![Jenkins additional parameter settings](../../images/external-gates/jenkins-request-parameters.en.png)

```yaml
request:
  parameters:
    - name: ENVIRONMENT
      value: '${env.ENVIRONMENT!"staging"}'
      in: body
    - name: X-Run-Id
      value: '${run.id}'
      in: header
    - name: label
      value: 'build-${run.id}'
      in: query
```

Place `request` alongside `connection` and `job` (Jenkins) or `project` (GitLab). Available variables are
`run.id`, `run.flow`, `run.target_branch`, `run.feature_request`, `run.created_by`
and `${env.NAME}` / `${env["KEY"]}`. The separate `${repositories}` list contains
`{repo_url, work_branch}` for each selected Run repository without internal aliases.
`${gate.id}` and `${gate.callback_url}` identify the current attempt. Step history is unavailable. Launch, Debug and schedule forms show env fields for
the selected adapter. Missing values reject launch unless a fallback such
as `!"staging"` is provided.

If an existing env value is a list or object, `${env.OPTIONS}` sends compact
JSON as one parameter. The request body stays form-urlencoded. JSON text
remains a string; collections cannot be embedded in composite text.
Headers require printable ASCII. Managed headers (including PRIVATE-TOKEN), duplicates
and crumb collisions are rejected. New parameters apply only to trigger
requests and their values are masked in the request journal.

Retries evaluate the same saved run/env and binding configuration. Editing
an adapter affects new Runs. Current time and executable directives are
unavailable; env contents are never evaluated a second time. No schema or
data migration is needed. Connection credentials remain in the separate secret field.

### GitLab CI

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

No parameters are sent automatically. This example explicitly provides the
values used by the shell snippets below. Names can be changed to match the job;
only a parameter whose value is `${gate.callback_url}` is required in CALLBACK.

```yaml
request:
  parameters:
    - name: HGSDLC_RUN_ID
      value: '${run.id}'
      in: body
    - name: REPOSITORIES
      value: '${repositories}'
      in: body
    - name: HGSDLC_RUN_BRANCH
      value: '${repositories[0].work_branch}'
      in: body
    - name: HGSDLC_GATE_ID
      value: '${gate.id}'
      in: body
    - name: HGSDLC_CALLBACK_URL
      value: '${gate.callback_url}'
      in: body
```

`REPOSITORIES` is a JSON string, for example
`[{"repo_url":"ssh://git@example.com/backend.git","work_branch":"run/123"}]`.
The job must parse it and check out each URL/branch; Jenkins does not do this
implicitly. The example's `HGSDLC_RUN_BRANCH` takes the first repository branch
for the single-repository shell snippet below.
Declare string job parameters in Jenkins. GitLab receives `in: body` as pipeline
variables; header/query entries remain HTTP request parameters.

When upgrading, explicitly configure the required values in existing adapters.
Finish active Runs before upgrading: their YAML snapshots are not rewritten.
An old callback snapshot without an explicit URL is rejected before sending.

## Receive the result

| Mode | External system setup |
| --- | --- |
| `POLLING` | No callback is needed. HG SDLC polls the Jenkins queue/build or GitLab pipeline until a result or timeout. |
| `CALLBACK` | Store the adapter callback token shown once in Jenkins/GitLab secrets. In a final job/pipeline step, send the result to the supplied `HGSDLC_CALLBACK_URL` with `Authorization: Bearer hgdcb_…` and a unique `X-HGSDLC-Event-Id`. |

Selecting `CALLBACK` adds `HGSDLC_CALLBACK_URL` with value `${gate.callback_url}` to the YAML. Its name and placement can be changed; removing the expression prevents saving. The generic callback does not need a separate gate ID because the URL already includes it. The token is not supplied at launch; the external system reads its stored secret. For the generic callback, send `{"status":"success","details":{}}` or `{"status":"failure","details":{}}`; see the [HTTP contract and response codes](../reference/api-and-webhooks.md#external-gate-callback). If the token is lost, rotate it in project settings and update the job/pipeline secret. Switching the completion mode of an active adapter can cause gates already waiting for a result to time out.

### Expected CI API responses in POLLING

Jenkins/GitLab return these responses themselves; your job does not need to generate them.

| Stage | Jenkins | GitLab CI |
| --- | --- | --- |
| Authentication | Basic: `connection.username` + API token | `PRIVATE-TOKEN`: adapter access token |
| Trigger | `POST <job URL>/buildWithParameters`, form parameters; expects HTTP `200`/`201` with a queue `Location` header | `POST /api/v4/projects/<project>/pipeline`, JSON with `ref` and a `variables: [{key, value}]` array; expects `200`/`201` with a positive pipeline `id` |
| Wait | `GET <queue URL>/api/json` until `executable.number/url` appears, then the build API until `building: false` and a non-null `result` | `GET /api/v4/projects/<project>/pipelines/<id>` with `status`; `created`, `waiting`, `waiting_for_resource`, `preparing`, `pending`, `running`, `manual`, and `scheduled` keep the gate waiting |

Jenkins `connection.crumb` defaults to `AUTO`: the backend tries to fetch a CSRF crumb and add it to the trigger; `OFF` skips that request. Do not strip Jenkins `Location` at a reverse proxy. GitLab `manual` is not rework: if the pipeline never completes, for example because a manual job has not been started, the gate eventually times out.

| Final result | Route |
| --- | --- |
| Jenkins `SUCCESS`; GitLab `success` | `on_success` |
| Jenkins `FAILURE`/`UNSTABLE`; GitLab `failed` | `on_rework` |
| Jenkins cancellation **in the queue** (`cancelled: true`) | `on_rework`, reason `JENKINS_BUILD_CANCELLED` |
| Jenkins `ABORTED`/`NOT_BUILT` or unknown result; GitLab `canceled`/`skipped` or unknown status | Technical failure → `failure_node_id`, not rework |
| Timeout expires | `on_timeout`; the Run ends as `FAILED` even when targeting a terminal node |

Authentication errors, invalid API responses, and lost queue/build/pipeline locators are technical failures, not code-fixing tasks. Do not add `on_failure` to an `external_gate`: it uses the Flow's common `failure_node_id`.

### Generic callback: send the Run to rework

The supplied `HGSDLC_CALLBACK_URL` is the **generic** route `/api/external-gates/callback/{runId}/{gateId}`. It accepts `status`, not a Jenkins `result`:

```json
{
  "status": "failure",
  "details": {
    "message": "OrderServiceTest.rejectsInvalidOrder failed",
    "report_url": "https://ci.example.internal/report/42"
  }
}
```

`success`/`succeeded`/`ok` select `on_success`; `failure`/`failed`/`error` select `on_rework`. Other non-empty values are only recorded: for example, `running` does not complete the gate. Use a different `X-HGSDLC-Event-Id` for each event and preserve it when redelivering that event.

**Limitation:** `details` are stored in the callback log, not copied into `step_summary.reason` or turned into an AI instruction. Adding `details.code`, `details.message`, or build IDs inside `details` does not change this. The generic callback does not supply a build/pipeline number to the provider for evidence collection. To tell the rework node **what failed**, rather than just select rework, use polling or the provider-specific callback below with a published artifact.

Example shell step for a Jenkins job or GitLab pipeline: inject `HGSDLC_CALLBACK_TOKEN` from Jenkins Credentials or a protected GitLab variable. `origin` must point to the Run repository; for multiple repositories, parse the explicitly supplied `REPOSITORIES` list and check out each URL/branch. In `POLLING`, the callback block is skipped.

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

### Provider-specific callback: identify the CI execution

To collect evidence in callback mode, send the result to a **separate** public backend route, not `HGSDLC_CALLBACK_URL`:

- Jenkins: `POST /api/external-gates/callback/jenkins`.
- GitLab: `POST /api/external-gates/callback/gitlab`.

Use the same headers: `Authorization: Bearer <adapter callback token>`, `Content-Type: application/json`, and `X-HGSDLC-Event-Id`. Set `gate_id` from `HGSDLC_GATE_ID`. Jenkins body example:

```json
{
  "gate_id": "00000000-0000-0000-0000-000000000001",
  "building": false,
  "result": "FAILURE",
  "build_number": 42,
  "build_url": "https://jenkins.example.internal/job/folder/job/job-name/42/"
}
```

GitLab body example:

```json
{
  "gate_id": "00000000-0000-0000-0000-000000000001",
  "building": false,
  "result": "failed",
  "pipeline_id": 123,
  "pipeline_url": "https://gitlab.example.internal/group/project/-/pipelines/123"
}
```

Replace the values with those of the current CI attempt. Supply Jenkins `build_number` (or a build URL on the configured Jenkins); GitLab needs a numeric `pipeline_id` to find jobs and download artifacts. Do not use GitLab `failure` instead of `failed`: these are different contracts. `building: true` is a progress event without a transition. Final `result` values follow the table above.

**Publish artifacts and reports before sending the callback:** the backend fetches evidence while processing the result and does not wait for files to appear. In GitLab, final artifacts may not yet be available from a running job: use a final notifier after publication or `POLLING`. Do not send both generic and provider-specific terminal callbacks: the first accepted result completes the gate.

## Tell the rework node what failed

### 1. Create and publish the reason

The preferred source is **`hgsdlc-gate-result.json` at the root of the build/job artifacts**:

```json
{
  "code": "ORDER_VALIDATION_TEST_FAILED",
  "message": "OrderServiceTest.rejectsInvalidOrder: expected HTTP 400, got 500",
  "failures": [
    {
      "test": "OrderServiceTest.rejectsInvalidOrder",
      "file": "src/test/java/example/OrderServiceTest.java",
      "message": "Expected 400 but was 500"
    }
  ]
}
```

A non-empty `code` is required for recognition; `message` provides a short description (the provider supplies a generic one if empty). Other fields are your team's arbitrary JSON: the example `failures` array is not a required schema. The entire object is stored in `reason.contract`; `code`/`message` also become `reason.code`/`reason.message`. Do not include secrets or multi-megabyte logs.

The artifact **does not select the route**: CI must first finish with Jenkins `FAILURE`/`UNSTABLE` or GitLab `failed`. An artifact cannot turn a successful build into rework. A wrapper that writes JSON after a failed test must preserve the check's non-zero exit code.

Jenkins: archive the file even on failure and publish JUnit XML. Example Declarative Pipeline block:

```groovy
post {
  always {
    junit testResults: '**/build/test-results/test/*.xml', allowEmptyResults: true
    archiveArtifacts artifacts: 'hgsdlc-gate-result.json', allowEmptyArchive: true
  }
}
```

GitLab: add artifact publication to the checking job, including on failure (your check script must create the file):

```yaml
artifacts:
  when: always
  paths:
    - hgsdlc-gate-result.json
```

The GitLab provider selects the first `failed` job in the returned pipeline jobs list and downloads the artifact and trace **from that job**. It does not merge all failed jobs' reasons: publish diagnostics in the checking jobs and account for the single-job selection.

### 2. Let the provider fetch diagnostics

Use `POLLING` or a provider-specific callback with the CI execution ID. The backend uses the adapter's outbound secret, which needs permission to read builds/jobs, artifacts, reports, and logs.

| Provider | Reason source priority |
| --- | --- |
| Jenkins | `hgsdlc-gate-result.json` → Test Report API (counts and failed tests) → console excerpt → generic `JENKINS_BUILD_FAILED` |
| GitLab | Pipeline jobs → selected job's artifact → trace → generic `GITLAB_PIPELINE_FAILED` |

Without a contract artifact, Jenkins produces `JENKINS_TEST_FAILURE` if its Test Report contains failures: `reason.tests.failures` includes up to 20 tests with `class_name`, `test_name`, and `message` (up to 4096 bytes per test message). Console evidence uses the last 100 lines of the response read; GitLab trace uses up to 100 lines and approximately 8 KiB. These are bounded excerpts, not full CI logs. A missing/invalid contract artifact does not prevent rework: other sources are used.

### 3. Include the reason in the rework instruction

The gate's `step_summary` stores the route and reason. AI/command instructions can access the latest successful node attempt as `step.<node_id>`; a processed negative CI verdict also has a summary with `status: done`, but `route: on_rework`.

Add a FreeMarker block to the `implement` node's `instruction` (for gate ID `ci_check` and the example artifact):

```yaml
instruction: |
  Implement the changes and fix CI findings, if present.
  <#if (step.ci_check.reason)??>
  <#if step.ci_check.route == "on_rework">
  CI: ${step.ci_check.reason.code}: ${step.ci_check.reason.message}
  <#list (step.ci_check.reason.contract.failures)![] as failure>
  - ${failure.test!""}: ${failure.message!""} (${failure.file!""})
  </#list>
  <#list (step.ci_check.reason.tests.failures)![] as failure>
  - ${failure.class_name!""}.${failure.test_name!""}: ${failure.message!""}
  </#list>
  ${(step.ci_check.reason.console_excerpt)!""}
  ${(step.ci_check.reason.trace_excerpt)!""}
  </#if>
  </#if>
```

The `??` guard is necessary because there is no CI result on the first visit to `implement`. Match `contract.failures` fields to your JSON. Do not rely solely on AI session history: with `session_policy: new_session`, explicitly include the reason in the new instruction.

Use `on_rework.keep_changes: true` to fix the current changes, as in the Flow example. `false` rolls the workspace back to the target node's checkpoint and invalidates subsequent results; it is not the usual “fix the current branch” mode. `max_loop_count` bounds returns: exhaustion produces `MAX_LOOP_COUNT_EXCEEDED` and routes to `failure_node_id` rather than endless rework. The rework node's success transition must return to `ci_check`.

## Diagnose a problem

Open Run → External Gates for attempts and the HTTP exchange log with secrets redacted. For `AUTH_FAILURE`, check token and permissions; for `JOB_NOT_FOUND` or `PROJECT_NOT_FOUND`, check `job.path` or `project.id`; for connectivity errors, check the network and `baseUrl`. If trigger delivery is unknown (`DELIVERY_UNKNOWN`), first inspect the external system because the job/pipeline may have started, then use manual Retry dispatch. In `CALLBACK`, check callback URL reachability and the secret; in `POLLING`, check the interval and timeout.

If rework happens but the AI has no reason, check whether you used a generic callback with only `details`, whether the artifact was available before the callback, whether the build/pipeline number was supplied, whether the summary has `reason.contract` or `reason.tests`, and whether the target node's `instruction` uses these fields. `Retry dispatch` repeats the CI trigger after a delivery problem; it does not send failed tests to rework.

[Team setup](README.md) · [Flow YAML](../reference/flow-yaml.md) · [Specification](../../spec/execution/external_gate/spec.md)
