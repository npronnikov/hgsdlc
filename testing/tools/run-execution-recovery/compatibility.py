#!/usr/bin/env python3
"""Run the P2 Worker compatibility matrix on disposable production-JAR split stands."""

import argparse
import concurrent.futures
import json
from pathlib import Path
import select
import shutil
import subprocess
import sys
import urllib.error
import urllib.request
import uuid

HERE = Path(__file__).resolve().parent
BASELINE = HERE.parent / 'run-execution-baseline'
sys.path.insert(0, str(BASELINE))
from stand import Stand, artifact, require, uid, wait_for


RUN_STEP = 'ru.hgd.sdlc.application.execution.service.RunStepService'


class CompatibilityStand(Stand):
    def _common_env(self, username, password):
        env = super()._common_env(username, password)
        env['HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL'] = f'http://{self.api_names[0]}:8080'
        return env


def run_state(stand, run_id):
    return stand.db(f"""select row_to_json(r) from (
        select id, worker_id, workspace_root, status, current_node_id, resource_version,
               error_code, pending_gate_id, queued_gate_id, queued_reason, checkpoint_mode
          from runs where id='{uid(run_id)}') r""")


def gates(stand, run_id):
    return stand.db(f"""select coalesce(json_agg(g),'[]') from (
        select id, node_execution_id, node_id, gate_kind, status, resource_version,
               clarification_turn, payload_json, closed_at
          from gate_instances where run_id='{uid(run_id)}' order by opened_at,id) g""")


def external_gates(stand, run_id):
    return stand.db(f"""select coalesce(json_agg(g),'[]') from (
        select id, node_execution_id, binding_id, adapter_id, status, resource_version,
               dispatch_attempts, external_locator, completion_mode, route, terminal_exchange_id
          from external_gate_execution where run_id='{uid(run_id)}' order by started_at,id) g""")


def audit(stand, run_id):
    return stand.db(f"""select coalesce(json_agg(a),'[]') from (
        select id, sequence_no, event_type, node_execution_id, gate_id
          from audit_events where run_id='{uid(run_id)}' order by sequence_no) a""")


def finished_turns(stand, run_id, attempt_id):
    return stand.db(f"""select coalesce(json_agg((payload_json::jsonb ->> 'turn_no')::int order by sequence_no),'[]')
          from audit_events where run_id='{uid(run_id)}' and node_execution_id='{uid(attempt_id)}'
               and event_type='agent_invocation_finished'""")


def receipt(stand, key):
    return stand.db(f"""select coalesce(json_agg(r),'[]') from (
        select id, scope, request_hash, response_status, response_json, completed_at
          from idempotency_keys where idempotency_key='{uid(key)}') r""")


def count_events(events, kind, attempt_id=None):
    return sum(event['event_type'] == kind and
               (attempt_id is None or event['node_execution_id'] == attempt_id) for event in events)


def expect_one(rows, description):
    require(len(rows) == 1, f'{description}: expected exactly one, found {len(rows)}')
    return rows[0]


def wait_state(stand, run_id, expected):
    def reached():
        state = run_state(stand, run_id)
        require(state['status'] not in ('FAILED', 'CRASHED', 'CANCELLED'),
                f'{run_id} reached {state["status"]}, error={state["error_code"]}')
        return state if state['status'] == expected else None
    state = wait_for(f'{run_id} reaches {expected}', reached)
    require(stand.run(run_id)['status'].upper() == expected, 'REST and PostgreSQL state disagree')
    return state


def snapshot(stand, run_id):
    return {'state': run_state(stand, run_id), 'attempts': stand.attempts(run_id),
            'gates': gates(stand, run_id), 'external': external_gates(stand, run_id),
            'audit': audit(stand, run_id)}


def assert_waiting_unchanged(before, after):
    require(before == after, 'Waiting Run changed before a decision on its new Worker')


def check_final(stand, before, run_id):
    wait_state(stand, run_id, 'COMPLETED')
    after = snapshot(stand, run_id)
    require(after['state']['worker_id'] == before['state']['worker_id'], 'Owner changed across replacement')
    require(after['state']['workspace_root'] == before['state']['workspace_root'], 'Workspace changed across replacement')
    require(after['state']['resource_version'] > before['state']['resource_version'], 'Run fence did not advance')
    require(after['state']['pending_gate_id'] is None and after['state']['queued_gate_id'] is None,
            'Queued Gate references survived completion')
    require(after['audit'][:len(before['audit'])] == before['audit'], 'Existing audit order or identities changed')
    ids = {attempt['id'] for attempt in after['attempts']}
    require(all(attempt['id'] in ids for attempt in before['attempts']), 'Existing attempt replaced or removed')
    for saved in before['attempts']:
        current = next(attempt for attempt in after['attempts'] if attempt['id'] == saved['id'])
        for field in ('node_id', 'attempt_no', 'agent_session_id', 'pre_attempt_sha', 'checkpoint_ref', 'current_line'):
            require(current[field] == saved[field], f'Existing attempt changed {field}')
        if saved['checkpoint_ref']:
            sha = stand.docker('exec', stand.worker_name(0), 'git', '-C', before['state']['workspace_root'] + '/main',
                               'rev-parse', '--verify', saved['checkpoint_ref'] + '^{commit}')
            require(sha == saved['pre_attempt_sha'], 'Physical checkpoint does not match the stored SHA')
    for attempt in after['attempts']:
        require(count_events(after['audit'], 'node_execution_started', attempt['id']) == 1,
                'Duplicate/missing attempt-start audit')
    return after


def approval(stand, gate, key):
    return stand.api('POST', f"/api/gates/{gate['id']}/approve", {
        'expected_gate_version': gate['resource_version'], 'comment': 'Compatibility fixture approved',
        'reviewed_artifact_version_ids': []}, key=key)


def check_human_gate(stand, before, after, accepted):
    old_gate = expect_one(before['gates'], 'original Human Gate')
    new_gate = expect_one(after['gates'], 'final Human Gate')
    require(new_gate['id'] == old_gate['id'] and new_gate['node_execution_id'] == old_gate['node_execution_id'],
            'Human Gate recreated across versions')
    require(new_gate['closed_at'] is not None, 'Human Gate did not close')
    command = expect_one(json.loads(new_gate['payload_json'])['worker_commands'], 'Human Gate command history')
    require(command['command_id'] == accepted['command_id'] and command['status'] == 'APPLIED',
            'Human Gate command was lost or reapplied under a different identity')
    require(count_events(after['audit'], 'gate_opened', old_gate['node_execution_id']) == 1, 'Human Gate opened twice')
    require(count_events(after['audit'], 'gate_approval_accepted', old_gate['node_execution_id']) == 1,
            'Human Gate command accepted more than once')
    require(count_events(after['audit'], 'gate_approved', old_gate['node_execution_id']) == 1,
            'Human Gate approval applied more than once')
    require(sum(event['event_type'] == 'transition_applied' and event['gate_id'] == old_gate['id']
                for event in after['audit']) == 1,
            'Human Gate route applied more than once')
    attempt = expect_one([row for row in after['attempts'] if row['id'] == old_gate['node_execution_id']],
                         'Human Gate source attempt')
    require(attempt['status'] == 'SUCCEEDED', 'Human Gate attempt did not succeed')


def stale_wake(stand, run_id, old):
    request = urllib.request.Request(
        f'http://127.0.0.1:{stand.port(stand.worker_name(0))}/internal/worker/runs/{uid(run_id)}/wake',
        method='POST', headers={'Authorization': 'Bearer ' + stand.tokens[0], 'Content-Type': 'application/json'},
        data=json.dumps({'worker_id': old['worker_id'], 'incarnation_id': old['incarnation_id']}).encode())
    try:
        with urllib.request.urlopen(request, timeout=15) as result:
            raise AssertionError(f'Stale incarnation wake returned {result.status}, expected 409')
    except urllib.error.HTTPError as error:
        require(error.code == 409, f'Stale incarnation wake returned {error.code}, expected 409')
    stand.record('compatibility-stale-wake-rejected', run_id=run_id, old_incarnation=old['incarnation_id'], status=409)


def await_owner_route(stand, run_id):
    def routed_read():
        try:
            data = stand.api('GET', f'/api/runs/{uid(run_id)}/file?path=main%2FREADME.md')
        except AssertionError as failure:
            if 'HTTP 503' not in str(failure):
                raise
            stand.record('compatibility-owner-route-refresh', run_id=run_id, http=503)
            return None
        require(data.get('content') == '# Tick acceptance fixture\n', 'Replacement workspace differs')
        return data
    wait_for('Control Plane routed a workspace read to the replacement', routed_read, timeout=90, interval=2)


def start_jenkins(stand):
    name = stand.prefix + '-jenkins'
    stand._launch(name, {'HOST': '0.0.0.0', 'PORT': '8089', 'PUBLIC_URL': 'http://jenkins-fixture:8089',
                         'EMULATOR_MODE': 'polling', 'MODE': 'success', 'AUTO_COMPLETE_MS': '0'},
                  ['--network-alias', 'jenkins-fixture', '-v', f'{stand.repo}/testing/tools:/tools:ro',
                   '--entrypoint', 'node', stand.runtime_image, '/tools/jenkins-emulator/server.js'])

    def state():
        result = stand.docker('exec', name, 'node', '-e',
                              'fetch("http://127.0.0.1:8089/__admin/state").then(r=>r.json()).then(x=>console.log(JSON.stringify(x)))',
                              check=False)
        return json.loads(result.stdout) if result.returncode == 0 else None

    wait_for('isolated Jenkins fixture ready', state, timeout=30)
    adapter = stand.api('POST', f'/api/projects/{stand.project}/external-gates/adapters', {
        'providerType': 'jenkins', 'displayName': 'Compatibility fixture', 'configYaml': json.dumps({
            'connection': {'baseUrl': 'http://jenkins-fixture:8089', 'username': 'fixture'},
            'job': {'path': 'e2e/gate-job'}, 'request': {'parameters': [
                {'name': 'RETURN_URL', 'value': '${gate.callback_url}', 'in': 'body'}]}}),
        'secretInput': 'disposable-fixture-token', 'activate': True,
        'completion_mode': 'callback', 'completion_timeout_seconds': 600})
    stand.redact.append(adapter['callback_token'])
    def finish_build():
        build = expect_one(state()['builds'], 'Jenkins physical build')
        result = stand.docker('exec', name, 'node', '-e',
            'fetch("http://127.0.0.1:8089/__admin/builds/"+process.argv[1]+"/complete",'
            '{method:"POST",body:"{}"}).then(async r=>{if(!r.ok)throw Error(r.status);console.log(await r.text())})',
            str(build['number']))
        require(json.loads(result)['result'] == 'SUCCESS', 'Isolated Jenkins did not finish its physical build')

    return adapter, state, finish_build


def callback(stand, run_id, external_id, token, event_id, expected_result):
    request = urllib.request.Request(
        f'{stand.urls[0]}/api/external-gates/callback/{uid(run_id)}/{uid(external_id)}', method='POST',
        headers={'Authorization': 'Bearer ' + token, 'Content-Type': 'application/json', 'X-HGSDLC-Event-Id': event_id},
        data=json.dumps({'status': 'success', 'details': {'fixture': 'cross-version'}}).encode())
    with urllib.request.urlopen(request, timeout=30) as result:
        require(result.status == 202, 'Jenkins callback did not return 202')
        body = json.load(result)
        stand.record('compatibility-external-callback', run_id=run_id, http=result.status, response=body)
        require(body['status'] == 'ok', 'Jenkins callback response envelope is not successful')
        require(body['data'] == {'accepted': True, 'result': expected_result, 'gate_id': external_id},
                'Jenkins callback response did not confirm the expected gate and deduplication result')


def define_flows(stand):
    stand.save_flow('human', ['seed-shell', 'gate', 'done'])
    common = {'title': 'Cross-version fixture', 'failure_node_id': 'failed',
              'fail_on_missing_declared_output': False, 'fail_on_missing_expected_mutation': False}
    terminals = [{'id': node, 'title': node, 'type': 'terminal', 'execution_context': [],
                  'produced_artifacts': [], 'expected_mutations': []} for node in ('done', 'failed')]
    terminals[1]['terminal_status'] = 'failed'

    def ai_node(node, transition, **extra):
        return dict(id=node, title=node, type='ai', routing_type='static', execution_context=[],
                    instruction=f'TICK_FIXTURE_NODE={node}; Complete the deterministic fixture turn.',
                    produced_artifacts=[], expected_mutations=[], on_success={'transition': transition}, **extra)

    stand.save_flow_document('ai-clarify', dict(common, start_node_id='ai-clarify', nodes=[
        ai_node('ai-clarify', 'done', clarification={'enabled': True, 'assignee': 'PRODUCT_OWNER'}), *terminals]))
    stand.save_flow_document('ai-retry', dict(common, start_node_id='ai-retry', nodes=[
        ai_node('ai-retry', 'done', clarification={'enabled': True, 'assignee': 'PRODUCT_OWNER'},
                retry_policy={'attempts': 1, 'on_errors': ['AI_CLARIFICATION_INVALID']}), *terminals]))
    stand.save_flow_document('external', dict(common, start_node_id='ai-seed', nodes=[
        ai_node('ai-seed', 'external'), {'id': 'external', 'title': 'External', 'type': 'external_gate',
            'execution_context': [], 'adapter': {'type': 'jenkins'}, 'on_success': {'transition': 'done'},
            'on_rework': {'transition': 'ai-seed', 'max_loop_count': 2, 'keep_changes': True,
                          'session_policy': 'resume_previous_session'}, 'on_timeout': {'transition': 'failed'}}, *terminals]))


def wait_fixture_event(stand, run_id, event):
    return wait_for(f'{run_id}: {event}', lambda: next((row for row in stand.event_rows(run_id)
                                                       if row['event'] == event), None), timeout=120)


def barrier_line(barrier, expected, timeout=120):
    ready, _, _ = select.select([barrier.stdout], [], [], timeout)
    require(ready, f'JDWP timed out waiting for {expected}')
    line = barrier.stdout.readline().strip()
    require(line.startswith(expected), f'JDWP expected {expected}, received {line!r}')
    return line


def stop_with_queued_retry(stand, run_id, on_draining):
    held = wait_fixture_event(stand, run_id, 'retry-held')
    barrier = subprocess.Popen(['java', '--add-modules', 'jdk.jdi', str(HERE / 'WorkerBarrier.java'),
        '127.0.0.1', str(stand.port(stand.worker_name(0), 5005)), RUN_STEP, 'canContinueOwnedTick',
        'entry', run_id], stdout=subprocess.PIPE, stderr=subprocess.PIPE, stdin=subprocess.PIPE, text=True)
    try:
        stand.record('compatibility-retry-barrier', run_id=run_id, barrier=barrier_line(barrier, 'ARMED'))
        stand.release(run_id, 'release-retry')
        stand.record('compatibility-retry-barrier', run_id=run_id, barrier=barrier_line(barrier, 'HIT'))
        before = snapshot(stand, run_id)
        stand.record('compatibility-retry-barrier-snapshot', run_id=run_id, before=before)
        previous = expect_one(before['attempts'], 'queued retry source attempt')
        require(before['state']['status'] == 'QUEUED' and before['state']['current_node_id'] == 'ai-retry',
                'Retry was not queued at the barrier')
        require(previous['status'] == 'FAILED' and previous['error_code'] == 'AI_CLARIFICATION_INVALID' and
                previous['current_line'] is False, 'Queued retry did not record its first failure')
        require(previous['checkpoint_ref'] and previous['pre_attempt_sha'], 'Queued retry checkpoint missing')
        require(count_events(before['audit'], 'node_auto_retry_scheduled', previous['id']) == 1,
                'Retry scheduling not committed exactly once')
        require(count_events(before['audit'], 'workspace_rollback_applied', previous['id']) == 1,
                'Retry checkpoint restoration not committed')
        stand.docker('exec', stand.worker_name(0), 'test', '!', '-e', held['markerFile'])
        stand.record('compatibility-retry-queued', run_id=run_id, before=before)
        # The graceful preStop drain closes admission while the next tick is parked in canContinueOwnedTick.
        with concurrent.futures.ThreadPoolExecutor(max_workers=1) as pool:
            stop = pool.submit(stand.worker_stop, 0)
            try:
                wait_for('old Worker enters DRAINING before releasing retry', lambda: stand.sql(
                    f"select state from run_workers where worker_id='{stand.worker_id(0)}'") == 'DRAINING', timeout=20, interval=.1)
                pending = on_draining()
            finally:
                barrier.stdin.write('r')
                barrier.stdin.flush()
            require(barrier.wait(timeout=10) == 0, 'JDWP retry barrier did not release cleanly')
            old = stop.result(timeout=135)
        require(snapshot(stand, run_id) == before, 'Queued retry advanced during graceful Worker shutdown')
        return old, before, pending
    finally:
        if barrier.poll() is None:
            barrier.kill()
            barrier.wait(timeout=10)
        if barrier.returncode:
            stand.record('compatibility-retry-barrier-error', error=barrier.stderr.read())


def run_direction(args, source, target, direction):
    output = args.output / direction
    with CompatibilityStand(args.repo, args.api_jar, source, args.supervisor, output, worker_count=1, api_count=1,
                            debug=True, fixture=args.fixture, settings_poll_interval='2s',
                            worker_heartbeat_interval='2s', worker_queue_interval='2s',
                            worker_route_interval='2s') as stand:
        stand.start().setup()
        define_flows(stand)
        adapter, jenkins_state, finish_jenkins_build = start_jenkins(stand)
        human_wait = stand.create_run('human')
        wait_state(stand, human_wait, 'WAITING_GATE')
        human_pending = stand.create_run('human')
        wait_state(stand, human_pending, 'WAITING_GATE')
        clarification = stand.create_run('ai-clarify', ai_session_mode='isolated_attempt_sessions')
        wait_fixture_event(stand, clarification, 'prompt-held')
        stand.release(clarification, 'release-clarification')
        wait_state(stand, clarification, 'WAITING_GATE')
        external = stand.create_run('external', external_gate_bindings={'external': adapter['id']})
        wait_state(stand, external, 'WAITING_EXTERNAL_GATE')
        wait_for('External Gate dispatch persists WAITING', lambda: next((g for g in external_gates(stand, external)
                  if g['status'] == 'WAITING' and g['dispatch_attempts'] == 1), None))
        require(len(jenkins_state()['builds']) == 1, 'External Gate trigger not unique before upgrade')
        before = {run_id: snapshot(stand, run_id) for run_id in (human_wait, human_pending, clarification, external)}
        pending_gate = expect_one(before[human_pending]['gates'], 'pending-decision Human Gate')
        pending_key = str(uuid.uuid4())

        def accept_pending_during_drain():
            # The old Worker JVM is still alive and holds the parked retry writer, but its
            # admission is closed. No version can consume the command until replacement.
            accepted = approval(stand, pending_gate, pending_key)
            saved_receipt = expect_one(receipt(stand, pending_key), 'pending approval receipt')
            require(saved_receipt['response_status'] == 202, 'Pending approval receipt status changed')
            saved = snapshot(stand, human_pending)
            require(saved['state']['status'] == 'QUEUED' and saved['state']['pending_gate_id'] == pending_gate['id'],
                    'Approval not durably pending while the old Worker is draining')
            command = expect_one(json.loads(saved['gates'][0]['payload_json'])['worker_commands'],
                                 'pending approval command')
            require(command['status'] == 'ACCEPTED' and command['command_id'] == accepted['command_id'],
                    'Pending approval command not preserved')
            stand.record('compatibility-command-accepted-while-draining', run_id=human_pending, before=saved,
                         receipt=saved_receipt)
            return accepted, saved_receipt, saved

        retry = stand.create_run('ai-retry', ai_session_mode='isolated_attempt_sessions')
        old, retry_before, pending = stop_with_queued_retry(stand, retry, accept_pending_during_drain)
        accepted_pending, pending_receipt, before_pending = pending
        require(snapshot(stand, human_pending) == before_pending, 'Pending Gate command changed during graceful exit')
        before[retry] = retry_before
        before[human_pending] = before_pending
        stand.record('compatibility-before-replacement', direction=direction, old=old, scenarios=before,
                     pending_receipt=pending_receipt)

        stand.worker_start(0, target)
        new = stand.await_worker(0, old=old, confirm=True)
        require(new['incarnation_id'] != old['incarnation_id'] and new['worker_id'] == old['worker_id'],
                'Worker replacement did not create a new incarnation for the same owner')
        require(new['workspace_root'] == old['workspace_root'], 'Worker replacement changed its workspace root')
        for run_id in before:
            stale_wake(stand, run_id, old)
        for run_id in (human_wait, clarification, external):
            assert_waiting_unchanged(before[run_id], snapshot(stand, run_id))
        await_owner_route(stand, human_wait)

        waiting_gate = expect_one(before[human_wait]['gates'], 'waiting approval')
        waiting_key = str(uuid.uuid4())
        accepted_wait = approval(stand, waiting_gate, waiting_key)
        clarification_gate = expect_one(before[clarification]['gates'], 'waiting clarification')
        require(clarification_gate['clarification_turn'] == 1, 'Clarification turn before upgrade is not one')
        require(finished_turns(stand, clarification, clarification_gate['node_execution_id']) == [1],
                'Unexpected persisted turn before clarification reply')
        answer = {'expected_gate_version': clarification_gate['resource_version'], 'request_id': str(uuid.uuid4()),
                  'answers': {'answer': 'keep'}}
        stand.api('POST', f"/api/gates/{clarification_gate['id']}/answer-clarification", answer)
        external_gate = expect_one(before[external]['external'], 'waiting External Gate')
        finish_jenkins_build()
        callback_id = 'p2-compatibility-' + str(uuid.uuid4())
        callback(stand, external, external_gate['id'], adapter['callback_token'], callback_id, 'accepted')
        callback(stand, external, external_gate['id'], adapter['callback_token'], callback_id, 'duplicate')

        for run_id, key, gate, accepted in ((human_wait, waiting_key, waiting_gate, accepted_wait),
                                            (human_pending, pending_key, pending_gate, accepted_pending)):
            after = check_final(stand, before[run_id], run_id)
            check_human_gate(stand, before[run_id], after, accepted)
            require(approval(stand, gate, key) == accepted, 'Gate receipt replay changed after Worker replacement')
            actual_receipt = expect_one(receipt(stand, key), 'final receipt')
            require(actual_receipt['response_status'] == 202, 'Final receipt status changed')
            if run_id == human_pending:
                require(actual_receipt == pending_receipt, 'Pending command receipt changed on application')
            require(len([row for row in after['attempts'] if row['node_id'] == 'gate']) == 1,
                    'Human Gate attempt duplicated')
            require(sum(event['event'] == 'shell-start' for event in stand.event_rows(run_id)) == 1,
                    'Source Command physically repeated after replacement')
            stand.record('compatibility-pass', direction=direction, scenario='human-pending' if run_id == human_pending
                         else 'human-waiting', run_id=run_id, after=after)

        after = check_final(stand, before[clarification], clarification)
        final_gate = expect_one(after['gates'], 'clarification history')
        require(final_gate['id'] == clarification_gate['id'] and
                final_gate['node_execution_id'] == clarification_gate['node_execution_id'] and final_gate['closed_at'],
                'Clarification reopened or original attempt lost')
        ai_attempt = expect_one([row for row in after['attempts'] if row['node_id'] == 'ai-clarify'], 'clarification attempt')
        require(ai_attempt['status'] == 'SUCCEEDED', 'Clarification attempt did not succeed')
        prompts = [event for event in stand.event_rows(clarification) if event['event'] == 'prompt-start']
        require(len(prompts) == 2 and prompts[0]['sessionId'] == prompts[1]['sessionId'] == ai_attempt['agent_session_id']
                and prompts[0]['attempt'] == prompts[1]['attempt'] == 1 and prompts[0]['launch'] != prompts[1]['launch']
                and prompts[1]['resumed'], 'Clarification did not continue its persisted session and attempt in the new process')
        require(count_events(after['audit'], 'gate_opened', ai_attempt['id']) == 1 and
                count_events(after['audit'], 'gate_input_submitted', ai_attempt['id']) == 1 and
                count_events(after['audit'], 'transition_applied', ai_attempt['id']) == 1,
                'Clarification Gate or route duplicated')
        require(finished_turns(stand, clarification, ai_attempt['id']) == [1, 2],
                'Clarification continuation did not commit exactly the next turn')
        stand.record('compatibility-pass', direction=direction, scenario='ai-clarification', run_id=clarification,
                     after=after, physical_prompts=prompts)

        after = check_final(stand, before[retry], retry)
        retry_attempts = [row for row in after['attempts'] if row['node_id'] == 'ai-retry']
        require([(row['attempt_no'], row['status']) for row in retry_attempts] == [(1, 'FAILED'), (2, 'SUCCEEDED')],
                'Queued retry did not produce exactly one succeeding attempt')
        require(count_events(after['audit'], 'node_auto_retry_scheduled') == 1 and
                count_events(after['audit'], 'workspace_rollback_applied') == 1, 'Retry finalization duplicated')
        prompts = [event for event in stand.event_rows(retry) if event['event'] == 'prompt-start']
        require(len(prompts) == 2 and [event['attempt'] for event in prompts] == [1, 2], 'Retry prompt duplicated')
        require(sum(event['event'] == 'retry-restored' for event in stand.event_rows(retry)) == 1,
                'Replacement did not use restored checkpoint')
        stand.record('compatibility-pass', direction=direction, scenario='queued-retry', run_id=retry,
                     after=after, physical_prompts=prompts)

        after = check_final(stand, before[external], external)
        resolved = expect_one(after['external'], 'final External Gate')
        require(resolved['id'] == external_gate['id'] and resolved['node_execution_id'] == external_gate['node_execution_id']
                and resolved['binding_id'] == external_gate['binding_id'] and resolved['status'] == 'RESOLVED'
                and resolved['dispatch_attempts'] == 1 and resolved['route'] == 'on_success',
                'External Gate was recreated, retriggered or incorrectly resolved')
        require(len(jenkins_state()['builds']) == 1, 'External Gate created a second physical Jenkins build')
        require(count_events(after['audit'], 'external_gate_opened') == 1 and
                count_events(after['audit'], 'transition_applied', resolved['node_execution_id']) == 1,
                'External Gate open or route duplicated')
        callbacks = stand.db(f"select count(*) from external_gate_callback where execution_id='{uid(resolved['id'])}'")
        require(callbacks == 1, f'External Gate callback persisted {callbacks} times')
        stand.record('compatibility-pass', direction=direction, scenario='external-gate', run_id=external, after=after)
        stand.record('compatibility-direction-pass', direction=direction, source=artifact(source), target=artifact(target),
                     old_incarnation=old['incarnation_id'], new_incarnation=new['incarnation_id'], scenarios=5)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=HERE.parents[2])
    parser.add_argument('--api-jar', type=Path, required=True)
    parser.add_argument('--baseline-worker', type=Path, required=True)
    parser.add_argument('--candidate-worker', type=Path, required=True)
    parser.add_argument('--supervisor', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--characterize-baseline', action='store_true',
                        help='Exercise the harness with the same P1 JAR before candidate exists (no cross-version claim)')
    args = parser.parse_args()
    args.output = args.output.resolve()
    args.output.mkdir(mode=0o700, parents=True, exist_ok=True)
    args.fixture = args.output / 'fixture'
    args.fixture.mkdir(mode=0o700, exist_ok=True)
    for fixture in ('git.cjs', 'shell.cjs'):
        shutil.copyfile(BASELINE / fixture, args.fixture / fixture)
    shutil.copyfile(HERE / 'agent.cjs', args.fixture / 'agent.cjs')
    p1, p2 = artifact(args.baseline_worker), artifact(args.candidate_worker)
    if args.characterize_baseline:
        require(p1['sha256'] == p2['sha256'], 'Baseline characterization requires the same worker artifact')
        run_direction(args, args.baseline_worker, args.candidate_worker, 'baseline-characterization')
    else:
        require(p1['commit'] != p2['commit'], 'Upgrade/rollback requires two distinct actual Worker revisions')
        run_direction(args, args.baseline_worker, args.candidate_worker, 'upgrade')
        run_direction(args, args.candidate_worker, args.baseline_worker, 'rollback')


if __name__ == '__main__':
    main()
