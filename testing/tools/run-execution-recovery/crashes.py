#!/usr/bin/env python3
"""Exercise five real Worker termination windows against disposable packaged roles."""

import argparse
import json
import selectors
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
import uuid
from contextlib import contextmanager
from pathlib import Path

HERE = Path(__file__).resolve().parent
BASELINE = HERE.parent / 'run-execution-baseline'
sys.path.insert(0, str(BASELINE))
from stand import Stand, artifact, require, uid, wait_for

P1_SHA = 'b8882376a98abc7aa17ab1735233ae6cb1575a5c'
EXECUTION = 'ru.hgd.sdlc.application.execution.'
SERVICE = EXECUTION + 'service.'
SCENARIOS = ('prompt', 'retry', 'route', 'shell', 'clarification')


@contextmanager
def recovery_fixture():
    with tempfile.TemporaryDirectory(prefix='hgsdlc-p2-recovery-fixture-') as name:
        directory = Path(name)
        for source in (HERE / 'agent.cjs', HERE / 'shell.cjs', BASELINE / 'git.cjs'):
            shutil.copyfile(source, directory / source.name)
        subprocess.run(['javac', '--add-modules', 'jdk.jdi', '-d', str(directory),
                        str(HERE / 'WorkerBarrier.java')], check=True)
        yield directory


@contextmanager
def barrier(stand, run_id, index, class_name, method, phase, reason='-'):
    port = stand.port(stand.worker_name(index), 5005)
    process = subprocess.Popen(['java', '--add-modules', 'jdk.jdi', '-cp', str(stand.fixture), 'WorkerBarrier',
                                '127.0.0.1', str(port), class_name, method, phase, run_id, reason],
                               stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    def wait_line(prefix):
        with selectors.DefaultSelector() as selector:
            selector.register(process.stdout, selectors.EVENT_READ)
            require(selector.select(timeout=60), f'JDWP {prefix} timed out')
        line = process.stdout.readline().strip()
        require(line.startswith(prefix), f'JDWP expected {prefix}, got {line!r}')
        stand.record('debug-barrier', run_id=run_id, target=class_name + '.' + method, phase=phase, status=line)
    try:
        wait_line('ARMED')
        yield lambda: wait_line('HIT')
    finally:
        if process.poll() is None:
            process.kill()
        process.communicate(timeout=10)


def prepare_flows(stand):
    def save(name, node):
        terminals = [{'id': node_id, 'title': node_id, 'type': 'terminal', 'execution_context': [],
                      'expected_mutations': [], 'produced_artifacts': []} for node_id in ('done', 'failed')]
        terminals[1]['terminal_status'] = 'failed'
        stand.save_flow_document(name, {
            'title': name, 'start_node_id': node['id'], 'failure_node_id': 'failed',
            'nodes': [node, *terminals], 'fail_on_missing_declared_output': False,
            'fail_on_missing_expected_mutation': False
        })

    for name in ('ai-hold', 'ai-retry', 'ai-clarify'):
        node = {'id': name, 'title': name, 'type': 'ai', 'routing_type': 'static',
                'instruction': f'TICK_FIXTURE_NODE={name}; Complete this deterministic fixture turn.',
                'execution_context': [], 'produced_artifacts': [], 'expected_mutations': [],
                'on_success': {'transition': 'done'}}
        if name == 'ai-clarify':
            node['clarification'] = {'enabled': True}
        elif name == 'ai-retry':
            node['clarification'] = {'enabled': True}
            node['retry_policy'] = {'attempts': 1, 'on_errors': ['AI_CLARIFICATION_INVALID']}
        save(name, node)
    save('shell-crash', {'id': 'shell-crash', 'title': 'Shell crash', 'type': 'command',
                        'routing_type': 'static', 'instruction': 'node /fixture/shell.cjs',
                        'execution_context': [], 'expected_mutations': [], 'produced_artifacts': [],
                        'on_success': {'transition': 'done'}})


def snapshot(stand, run_id, label):
    run_id = uid(run_id)
    run = stand.db(f"select row_to_json(r) from (select id, worker_id, resource_version, status, "
                   f"current_node_id, workspace_root, queued_reason, queued_gate_id, error_code from runs "
                   f"where id='{run_id}') r")
    attempts = stand.db(f"select coalesce(json_agg(n),'[]') from (select id, node_id, status, attempt_no, "
                        f"error_code, checkpoint_ref, pre_attempt_sha, agent_session_id, current_line, resource_version "
                        f"from node_executions where run_id='{run_id}' order by started_at,id) n")
    gates = stand.db(f"select coalesce(json_agg(g),'[]') from (select id, node_execution_id, node_id, "
                     f"gate_kind, status, resource_version, clarification_turn from gate_instances "
                     f"where run_id='{run_id}' order by opened_at,id) g")
    audit = stand.db(f"select coalesce(json_agg(a),'[]') from (select sequence_no, event_type, "
                     f"node_execution_id, gate_id, payload_json from audit_events "
                     f"where run_id='{run_id}' order by sequence_no) a")
    events = stand.event_rows(run_id)
    stand.record('durable-snapshot', scenario=label, run=run, attempts=attempts, gates=gates, audit=audit,
                 physical_events=events)
    return run, attempts, gates, audit, events


def wait_event(stand, run_id, event):
    return wait_for(f'{run_id} fixture event {event}', lambda: next(
        (row for row in stand.event_rows(run_id) if row['event'] == event), None), timeout=90)


def wait_status(stand, run_id, status):
    def check():
        run = stand.run(run_id)
        if run['status'].upper() == status:
            return run
        if run['status'].upper() in {'COMPLETED', 'FAILED', 'CANCELLED', 'CRASHED'}:
            raise AssertionError(f'Run {run_id} reached {run["status"]}, expected {status}: {run.get("error_code")}')
        return None
    return wait_for(f'{run_id} {status}', check, timeout=150)


def count_events(snapshot_value, event, node=None):
    return sum(row['event'] == event and (node is None or row.get('node') == node)
               for row in snapshot_value[4])


def count_audit(snapshot_value, event, attempt=None):
    return sum(row['event_type'] == event and (attempt is None or row['node_execution_id'] == attempt)
               for row in snapshot_value[3])


def worker_index(stand, run):
    return next(i for i in range(stand.worker_count) if stand.worker_id(i) == run['worker_id'])


def replace_killed(stand, index, run_id):
    old = stand.worker_stop(index, kill=True)
    stand.worker_start(index, debug=True)
    current = stand.await_worker(index, old=old, confirm=True)
    require(old['worker_id'] == current['worker_id'] and old['incarnation_id'] != current['incarnation_id'],
            'replacement did not retain stable owner with a new incarnation')
    require(old['workspace_root'] == current['workspace_root'], 'replacement changed the owner workspace')
    path = f'/internal/worker/runs/{run_id}/wake'
    url = f'http://127.0.0.1:{stand.port(stand.worker_name(index))}{path}'
    request = urllib.request.Request(url, method='POST', headers={'Content-Type': 'application/json',
                                     'Authorization': 'Bearer ' + stand.tokens[0]},
                                     data=json.dumps({'worker_id': old['worker_id'],
                                                      'incarnation_id': old['incarnation_id']}).encode())
    try:
        with urllib.request.urlopen(request, timeout=10) as response:
            raise AssertionError(f'stale incarnation wake returned {response.status}')
    except urllib.error.HTTPError as error:
        require(error.code == 409, f'stale wake returned {error.code}, expected 409')
    stand.record('stale-incarnation-rejected', run_id=run_id, worker=old['worker_id'],
                 old_incarnation=old['incarnation_id'], new_incarnation=current['incarnation_id'], http=409)

    # The Control Plane intentionally does not replay a request against a new incarnation
    # after a stale route. Establish routing on a read before sending a recovery command.
    def routed_read():
        try:
            data = stand.api('GET', f'/api/runs/{run_id}/file?path=main%2FREADME.md')
        except AssertionError as failure:
            if 'HTTP 503' not in str(failure):
                raise
            stand.record('owner-route-refresh', run_id=run_id, http=503)
            return None
        require(data.get('content') == '# Tick acceptance fixture\n', 'replacement workspace differs')
        return data
    wait_for('Control Plane routed a workspace read to the replacement', routed_read, timeout=90, interval=2)


def check_active(before, run_id, node):
    run, attempts, _, _, _ = before
    require(run['id'] == run_id and run['status'] == 'RUNNING' and run['current_node_id'] == node,
            'expected an active fenced Run before crash')
    require(len(attempts) == 1 and attempts[0]['status'] == 'RUNNING' and attempts[0]['attempt_no'] == 1,
            'expected exactly one running first attempt')
    require(attempts[0]['checkpoint_ref'] and attempts[0]['pre_attempt_sha'], 'active checkpoint missing')
    require(count_audit(before, 'node_execution_succeeded') == 0, 'attempt outcome was already committed')


def verify_crashed_and_recover(stand, run_id, before, event, node=None, release=None):
    wait_status(stand, run_id, 'CRASHED')
    # Observe at least one full configured 2-second queue scanner interval before recovery.
    time.sleep(3)
    crashed = snapshot(stand, run_id, 'reconciled-crash')
    original = before[1][0]
    require(crashed[0]['error_code'] == 'RUNTIME_CRASHED', 'Run crash code differs')
    require(len(crashed[1]) == 1 and crashed[1][0]['id'] == original['id']
            and crashed[1][0]['status'] == 'CRASHED' and crashed[1][0]['error_code'] == 'RUNTIME_CRASHED',
            'crash reconciliation changed the source attempt or failed to record its crash')
    require(crashed[1][0]['checkpoint_ref'] == original['checkpoint_ref']
            and crashed[1][0]['pre_attempt_sha'] == original['pre_attempt_sha'], 'crash changed checkpoint')
    require(crashed[0]['resource_version'] > before[0]['resource_version'], 'crash did not advance resource version')
    require(count_events(crashed, event, node) == 1, 'physical execution repeated before explicit Recover')
    require(count_audit(crashed, 'node_auto_retry_scheduled') == 0, 'retry was unexpectedly scheduled')
    require(count_audit(crashed, 'run_crashed', original['id']) == 1, 'crash audit missing or duplicated')
    if release:
        stand.release(run_id, release)
    stand.api('POST', f'/api/runs/{run_id}/recover')
    wait_status(stand, run_id, 'COMPLETED')
    final = snapshot(stand, run_id, 'explicit-recover-completed')
    require(final[0]['worker_id'] == before[0]['worker_id'] and final[0]['workspace_root'] == before[0]['workspace_root'],
            'Recover changed owner/workspace')
    source_attempts = [a for a in final[1] if a['node_id'] == before[0]['current_node_id']]
    require(len(source_attempts) == 2 and source_attempts[0]['id'] == original['id']
            and source_attempts[1]['attempt_no'] == 2 and source_attempts[1]['status'] == 'SUCCEEDED',
            'Recover did not execute exactly one new source attempt')
    require(source_attempts[0]['current_line'] is False and source_attempts[1]['current_line'] is True,
            'Recover did not exclude the old attempt from the current line')
    require(source_attempts[0]['checkpoint_ref'] == original['checkpoint_ref']
            and source_attempts[0]['pre_attempt_sha'] == original['pre_attempt_sha'], 'Recover changed old checkpoint')
    require(count_audit(final, 'run_crashed', original['id']) == 1
            and count_audit(final, 'run_crash_recovery_requested', original['id']) == 1,
            'crash or Recover audit was repeated')
    require(count_events(final, event, node) == 2, 'Recover physical execution count differs')
    require(count_audit(final, 'node_execution_succeeded', original['id']) == 0,
            'stale original attempt committed a transition')
    return final


def crash_prompt(stand):
    run_id = stand.create_run('ai-hold', ai_session_mode='isolated_attempt_sessions')
    wait_event(stand, run_id, 'prompt-held')
    before = snapshot(stand, run_id, 'prompt-before-kill')
    check_active(before, run_id, 'ai-hold')
    replace_killed(stand, worker_index(stand, before[0]), run_id)
    final = verify_crashed_and_recover(stand, run_id, before, 'prompt-start', 'ai-hold', release='release-ai')
    checkpoint_observations = [e for e in final[4] if e['event'] == 'prompt-checkpoint']
    require(len(checkpoint_observations) == 2 and all(e['checkpointRestored'] for e in checkpoint_observations),
            'Recover did not restore the pre-prompt workspace')


def crash_retry(stand):
    run_id = stand.create_run('ai-retry', ai_session_mode='isolated_attempt_sessions')
    held = wait_event(stand, run_id, 'retry-held')
    initial = snapshot(stand, run_id, 'retry-dirty')
    index = worker_index(stand, initial[0])
    marker = held['markerFile']
    name = stand.worker_name(index)
    require(stand.docker('exec', name, 'test', '-f', marker, check=False).returncode == 0, 'dirty marker missing')
    with barrier(stand, run_id, index, EXECUTION + 'RunNodeTransitionTxService', 'queueOwnedRetry', 'entry') as hit:
        stand.release(run_id, 'release-retry')
        hit()
        before = snapshot(stand, run_id, 'retry-restored-before-commit')
        check_active(before, run_id, 'ai-retry')
        require(count_audit(before, 'node_auto_retry_scheduled') == 0, 'retry committed before barrier')
        require(stand.docker('exec', name, 'test', '!', '-e', marker, check=False).returncode == 0,
                'workspace had not been restored at retry commit boundary')
        replace_killed(stand, index, run_id)
    final = verify_crashed_and_recover(stand, run_id, before, 'prompt-start', 'ai-retry')
    require(count_events(final, 'retry-restored') == 1, 'recovery did not observe the restored workspace')


def crash_route(stand, original):
    run_id = stand.create_run('ai-hold', ai_session_mode='isolated_attempt_sessions')
    wait_event(stand, run_id, 'prompt-held')
    initial = snapshot(stand, run_id, 'route-running')
    index = worker_index(stand, initial[0])
    owner = SERVICE + ('RunStepService' if original else 'OwnedStepTransitions')
    with barrier(stand, run_id, index, owner, 'completeOwnedNode', 'exit') as hit:
        stand.release(run_id, 'release-ai')
        hit()
        before = snapshot(stand, run_id, 'route-committed-before-return')
        require(before[0]['status'] == 'QUEUED' and before[0]['current_node_id'] == 'done', 'route was not committed')
        require(len(before[1]) == 1 and before[1][0]['status'] == 'SUCCEEDED', 'source attempt is not succeeded')
        source = before[1][0]['id']
        require(before[0]['resource_version'] > initial[0]['resource_version'], 'route version did not advance')
        require(count_audit(before, 'node_execution_succeeded', source) == 1, 'source transition audit missing or duplicated')
        require(count_audit(before, 'transition_applied', source) == 1, 'source route audit missing or duplicated')
        replace_killed(stand, index, run_id)
    wait_status(stand, run_id, 'COMPLETED')
    final = snapshot(stand, run_id, 'route-continuation-completed')
    require(final[1][0]['id'] == source and len(final[1]) == 2 and final[1][1]['node_id'] == 'done',
            'replacement repeated source route or skipped terminal')
    require(count_events(final, 'prompt-start', 'ai-hold') == 1, 'source ACP prompt repeated after committed route')
    require(count_audit(final, 'node_execution_succeeded', source) == 1, 'source transition audit repeated')
    require(count_audit(final, 'transition_applied', source) == 1, 'source route audit repeated')
    require(final[3][:len(before[3])] == before[3], 'committed source audit history changed')
    require(final[1][0]['checkpoint_ref'] == before[1][0]['checkpoint_ref']
            and final[1][0]['pre_attempt_sha'] == before[1][0]['pre_attempt_sha'], 'source checkpoint changed')


def crash_shell(stand):
    run_id = stand.create_run('shell-crash')
    wait_event(stand, run_id, 'crash-shell-held')
    initial = snapshot(stand, run_id, 'shell-running')
    index = worker_index(stand, initial[0])
    with barrier(stand, run_id, index, SERVICE + 'OwnedCommandNodeExecutionService', 'invokeOwned', 'exit') as hit:
        stand.release(run_id, 'release-crash-shell')
        hit()
        before = snapshot(stand, run_id, 'shell-exited-before-transition')
        check_active(before, run_id, 'shell-crash')
        require(count_events(before, 'crash-shell-complete') == 1, 'physical shell did not finish')
        require(count_audit(before, 'command_invocation_finished') == 1, 'shell completion audit was not committed')
        replace_killed(stand, index, run_id)
    final = verify_crashed_and_recover(stand, run_id, before, 'crash-shell-start')
    require(count_events(final, 'crash-shell-complete') == 2, 'shell did not execute exactly one recovery attempt')
    require(all(row['checkpointRestored'] for row in final[4] if row['event'] == 'crash-shell-start'),
            'Recover did not restore the pre-command checkpoint')


def crash_clarification(stand):
    run_id = stand.create_run('ai-clarify', ai_session_mode='isolated_attempt_sessions')
    wait_event(stand, run_id, 'prompt-held')
    initial = snapshot(stand, run_id, 'clarification-running')
    index = worker_index(stand, initial[0])
    manager = 'ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager'
    with barrier(stand, run_id, index, manager, 'stop', 'entry', 'wait for AI clarification answer') as hit:
        stand.release(run_id, 'release-clarification')
        hit()
        before = snapshot(stand, run_id, 'clarification-committed-before-stop')
        require(before[0]['status'] == 'WAITING_GATE' and len(before[2]) == 1 and len(before[1]) == 1,
                'clarification gate was not atomically opened')
        gate = before[2][0]
        require(gate['node_execution_id'] == before[1][0]['id'] and gate['status'] == 'AWAITING_INPUT'
                and gate['clarification_turn'] == 1 and before[1][0]['status'] == 'WAITING_GATE',
                'clarification changed attempt, turn or waiting state')
        require(count_audit(before, 'gate_opened') == 1 and count_events(before, 'clarification-written') == 1,
                'clarification evidence missing or duplicated')
        replace_killed(stand, index, run_id)
    waiting = snapshot(stand, run_id, 'clarification-after-replacement')
    require(waiting[0]['status'] == 'WAITING_GATE' and waiting[2] == before[2], 'replacement changed committed gate')
    require(waiting[1] == before[1] and count_events(waiting, 'prompt-start', 'ai-clarify') == 1,
            'replacement modified or repeated the waiting attempt')
    stand.api('POST', f'/api/gates/{gate["id"]}/answer-clarification',
              {'expected_gate_version': gate['resource_version'], 'request_id': str(uuid.uuid4()),
               'answers': {'answer': 'keep'}})
    wait_status(stand, run_id, 'COMPLETED')
    final = snapshot(stand, run_id, 'clarification-resumed-completed')
    require(final[1][0]['id'] == before[1][0]['id'] and len(final[1]) == 2,
            'clarification resume started a new AI attempt')
    require(final[1][0]['status'] == 'SUCCEEDED'
            and final[1][0]['checkpoint_ref'] == before[1][0]['checkpoint_ref']
            and final[1][0]['pre_attempt_sha'] == before[1][0]['pre_attempt_sha'],
            'clarification continuation changed checkpoint or failed its original attempt')
    prompts = [e for e in final[4] if e['event'] == 'prompt-start' and e['node'] == 'ai-clarify']
    require(len(prompts) == 2 and prompts[0]['sessionId'] == prompts[1]['sessionId'] == final[1][0]['agent_session_id']
            and prompts[0]['launch'] != prompts[1]['launch'] and prompts[1]['resumed'],
            'clarification did not continue the original session in a new process')
    require(count_audit(final, 'gate_opened') == 1 and count_audit(final, 'gate_input_submitted') == 1,
            'clarification gate or answer was duplicated')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=HERE.parents[2])
    parser.add_argument('--api-jar', type=Path, required=True)
    parser.add_argument('--worker-jar', type=Path, required=True)
    parser.add_argument('--supervisor', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--scenario', choices=(*SCENARIOS, 'all'), default='all')
    args = parser.parse_args()
    original = artifact(args.worker_jar)['commit'] == P1_SHA
    with recovery_fixture() as fixture, Stand(args.repo, args.api_jar, args.worker_jar, args.supervisor,
                                             args.output, fixture=fixture, debug=True,
                                             worker_heartbeat_interval='2s', worker_queue_interval='2s',
                                             worker_route_interval='2s') as stand:
        stand.start().setup()
        prepare_flows(stand)
        cases = {'prompt': crash_prompt, 'retry': crash_retry, 'shell': crash_shell,
                 'route': lambda active: crash_route(active, original), 'clarification': crash_clarification}
        for name in (SCENARIOS if args.scenario == 'all' else [args.scenario]):
            stand.record('scenario-start', scenario=name)
            cases[name](stand)
            stand.record('scenario-pass', scenario=name)


if __name__ == '__main__':
    main()
