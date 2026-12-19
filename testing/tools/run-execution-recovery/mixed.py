#!/usr/bin/env python3
"""Exercise real packaged Linux tick, prompt commit, resource handoff and saturated Stop boundaries."""

import argparse
import concurrent.futures
import json
import re
import selectors
import subprocess
import sys
import tempfile
import time
import urllib.request
import uuid
from collections import Counter
from pathlib import Path

HERE = Path(__file__).resolve().parent
BASELINE = HERE.parent / 'run-execution-baseline'
sys.path.insert(0, str(BASELINE))
from stand import Stand, artifact, require, uid, wait_for

TERMINAL = {'COMPLETED', 'FAILED', 'CANCELLED', 'CRASHED'}
WAITING = {'CREATED', 'QUEUED'}
MIXED_NODES = ['ai-1', 'ai-2', 'mixed-shell', 'ai-3', 'gate', 'shell-after-gate', 'done']


class MixedStand(Stand):
    def _start_app(self, name, jar, env, worker=False, debug=False):
        if worker:
            env = dict(env)
            settings = json.loads(env.get('SPRING_APPLICATION_JSON', '{}'))
            settings.setdefault('logging', {}).setdefault('level', {})[
                'ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses'] = 'DEBUG'
            env['SPRING_APPLICATION_JSON'] = json.dumps(settings, separators=(',', ':'))
        return super()._start_app(name, jar, env, worker, debug)


def owner_index(stand, worker_id):
    return next(i for i in range(stand.worker_count) if stand.worker_id(i) == worker_id)


def wait_status(stand, run_id, expected):
    def check():
        run = stand.run(run_id)
        status = run['status'].upper()
        if status == expected:
            return run
        require(status not in TERMINAL, f'Run {run_id} reached {status}, expected {expected}: {run.get("error_code")}')
        return None
    return wait_for(f'{run_id} {expected}', check, timeout=100, interval=.3)


def event_rows(stand, run_id, event, **match):
    return [row for row in stand.event_rows(run_id) if row['event'] == event
            and all(row.get(key) == value for key, value in match.items())]


def wait_event(stand, run_id, event, **match):
    return wait_for(f'{run_id} {event} {match}', lambda: next(iter(event_rows(stand, run_id, event, **match)), None),
                    timeout=65, interval=.2)


def selected_attempts(stand, run_id):
    return stand.db(f"""select coalesce(json_agg(n),'[]') from (
        select id,node_id,status,attempt_no,resource_version,pre_attempt_sha,checkpoint_ref,agent_session_id
        from node_executions where run_id='{uid(run_id)}' order by started_at,id) n""")


def audit_rows(stand, run_id):
    return stand.db(f"""select coalesce(json_agg(a),'[]') from (
        select sequence_no,event_type,node_execution_id,gate_id,payload_json
        from audit_events where run_id='{uid(run_id)}' order by sequence_no) a""")


def run_rows(stand, run_ids):
    members = ','.join("'" + uid(run_id) + "'" for run_id in run_ids)
    return stand.db(f"""select coalesce(json_agg(r),'[]') from (
        select id,worker_id,status,current_node_id,created_at,resource_version
        from runs where id in ({members}) order by created_at,id) r""")


def inspect_tasks(stand, run_id, worker_id):
    worker = stand.worker_name(owner_index(stand, worker_id))
    result = stand.docker('logs', worker, check=False)
    require(result.returncode == 0, 'Worker log read failed')
    logs = result.stdout + result.stderr
    launch_pattern = re.compile(r'process_task_launch task_id=([\da-f-]+) activity_id=' + re.escape(uid(run_id))
                                + r' launch_id=([\da-f-]+) worker_id=([^ ]+) incarnation_id=([\da-f-]+)')
    exits = set(re.findall(r'process_task_exit_confirmed task_id=[\da-f-]+ activity_id=' + re.escape(run_id)
                           + r' launch_id=([\da-f-]+)', logs))
    launches = [{'task': m.group(1), 'launch': m.group(2), 'worker_id': m.group(3), 'incarnation_id': m.group(4),
                 'exit_confirmed': m.group(2) in exits} for m in launch_pattern.finditer(logs)]
    tasks = {}
    nodes = []
    closed = []
    publish = None
    for line in logs.splitlines():
        thread = re.search(r'\[\s*(owned-run-\d+)\]', line)
        if not thread:
            continue
        thread = thread.group(1)
        started = re.search(r'Process task ([\da-f-]+) started on worker', line)
        if started:
            tasks[thread] = started.group(1)
        if ' run_id=' + run_id + ' ' in line and ' event_type=node_execution_started ' in line:
            payload = re.search(r'payload=(\{.*\})$', line)
            require(payload, 'node start log missing payload')
            nodes.append({'node': json.loads(payload.group(1))['node_id'], 'task': tasks.get(thread)})
        if ' run_id=' + run_id + ' ' in line and ' event_type=run_completed ' in line:
            publish = tasks.get(thread)
        ended = re.search(r'Process task ([\da-f-]+) closed on worker', line)
        if ended:
            closed.append(ended.group(1))
            tasks.pop(thread, None)
    return {'launches': launches, 'nodes': nodes, 'closed_tasks': closed, 'publish_task': publish}


def settled_tasks(stand, run_id, worker_id, node_count):
    def check():
        evidence = inspect_tasks(stand, run_id, worker_id)
        launches = evidence['launches']
        tasks = {n['task'] for n in evidence['nodes']}
        return evidence if (len(evidence['nodes']) == node_count and launches
                            and all(row['exit_confirmed'] for row in launches)
                            and tasks <= set(evidence['closed_tasks'])) else None
    return wait_for('native task/launch cleanup', check, timeout=30, interval=.2)


def approve(stand, gate):
    stand.api('POST', f"/api/gates/{uid(gate['gate_id'])}/approve", {
        'expected_gate_version': gate['resource_version'], 'comment': 'Mixed tick fixture approved',
        'reviewed_artifact_version_ids': []}, i=1, key=str(uuid.uuid4()))


def mixed_chain(stand):
    stand.save_flow('mixed-chain', MIXED_NODES)
    run_id = stand.create_run('mixed-chain', i=0, gate_mode='require_all_gates')
    parked = wait_status(stand, run_id, 'WAITING_GATE')
    worker_id, workspace = parked['worker_id'], parked['workspace_root']
    worker = stand.worker_name(owner_index(stand, worker_id))
    gate = require(parked.get('current_gate'), 'WAITING_GATE has no current Gate')
    state = wait_for('Run ACP slot released at Gate', lambda: status if (
        status := stand.api('GET', f'/api/runtime/acp/processes?worker_id={worker_id}'))['pool']['run_slots'] == 0 else None,
                     timeout=15, interval=.2)
    tasks = settled_tasks(stand, run_id, worker_id, 5)
    rows = stand.event_rows(run_id)
    prompts = [row for row in rows if row['event'] == 'prompt-start' and row.get('node')]
    require([p['node'] for p in prompts] == ['ai-1', 'ai-2', 'ai-3'], 'AI physical invocation sequence differs')
    require(prompts[0]['launch'] == prompts[1]['launch'] != prompts[2]['launch'], 'AI launch reuse/shell boundary differs')
    require(len({p['sessionId'] for p in prompts}) == 1, 'shared Run session changed on mixed path')
    require(len(event_rows(stand, run_id, 'shell-start', mode='mixed-shell')) == 1
            and len(event_rows(stand, run_id, 'shell-complete', mode='mixed-shell')) == 1,
            'mixed shell was not physically executed exactly once')
    require(len(event_rows(stand, run_id, 'shell-exit-verified', node='ai-3')) == 1,
            'previous shell child exit not confirmed before AI3')
    checkpoint = require(next((r for r in rows if r['event'] == 'checkpoint'), None), 'missing shell checkpoint probe')
    attempts = selected_attempts(stand, run_id)
    require([a['node_id'] for a in attempts] == MIXED_NODES[:5], 'unexpected attempts before Gate')
    require(all(a['attempt_no'] == 1 for a in attempts), 'duplicate attempt before Gate')
    require([a['status'] for a in attempts] == ['SUCCEEDED'] * 4 + ['WAITING_GATE'], 'attempt status before Gate changed')
    for node in ('ai-1', 'ai-2', 'ai-3'):
        require(next(a for a in attempts if a['node_id'] == node)['agent_session_id'] == prompts[0]['sessionId'],
                f'{node} did not retain the shared session')
    shell = next(a for a in attempts if a['node_id'] == 'mixed-shell')
    ref = require(shell['checkpoint_ref'], 'shell checkpoint missing')
    sha = stand.docker('exec', worker, 'git', '-C', checkpoint['cwd'], 'rev-parse', ref)
    require(sha == shell['pre_attempt_sha'], 'persisted shell checkpoint ref does not resolve to its attempt SHA')
    body = stand.docker('exec', worker, 'git', '-C', checkpoint['cwd'], 'show', ref + ':tick-detached-writer.txt')
    require(body.strip() == 'live fixture writer', 'writer content excluded from persisted shell checkpoint')
    native = tasks['launches']
    require(len({x['task'] for x in native}) == 1, 'multiple native tasks before Gate')
    first_task = native[0]['task']
    require(tasks['nodes'] == [{'node': node, 'task': first_task} for node in MIXED_NODES[:5]],
            'initial node transitions did not run in one process task')
    require(len({x['launch'] for x in native}) == len(native), 'duplicate launch records before Gate')
    stand.record('mixed-before-gate', run_id=run_id, worker_id=worker_id, workspace=workspace,
                 gate_id=gate['gate_id'], task=first_task, attempts=attempts, prompts=prompts,
                 shell_checkpoint=ref, native_launch_count=len(native), acp_pool=state['pool'])
    approve(stand, gate)
    done = wait_status(stand, run_id, 'COMPLETED')
    require(done['worker_id'] == worker_id and done['workspace_root'] == workspace, 'owner/workspace changed after Gate')
    final = settled_tasks(stand, run_id, worker_id, 7)
    require([n['node'] for n in final['nodes']] == MIXED_NODES, 'node execution sequence changed')
    second_task = final['nodes'][-1]['task']
    require(second_task and second_task != first_task, 'answered Gate did not start a fresh task')
    require(all(n['task'] == first_task for n in final['nodes'][:5]) and
            all(n['task'] == second_task for n in final['nodes'][5:]), 'Gate did not delimit process tasks')
    allowed_tasks = {first_task, second_task, final['publish_task']}
    require(final['publish_task'] and all(row['task'] in allowed_tasks for row in final['launches']),
            'unexpected native task outside execution and publication')
    attempts = selected_attempts(stand, run_id)
    require([a['node_id'] for a in attempts] == MIXED_NODES and all(a['attempt_no'] == 1 for a in attempts),
            'duplicate or missing attempt after Gate')
    require(all(a['status'] == 'SUCCEEDED' for a in attempts), 'attempt has non-success status at completion')
    require([r['node'] for r in event_rows(stand, run_id, 'prompt-start')] == ['ai-1', 'ai-2', 'ai-3'],
            'AI physical execution repeated after Gate')
    require([r['mode'] for r in event_rows(stand, run_id, 'shell-start')] == ['mixed-shell', 'shell-after-gate'],
            'shell physical execution repeated or skipped')
    audit = Counter(a['event_type'] for a in audit_rows(stand, run_id))
    require(audit['node_execution_started'] == 7 and audit['gate_opened'] == 1 and audit['gate_approved'] == 1
            and audit['run_completed'] == 1, 'durable lifecycle audit was duplicated')
    stand.record('mixed-completed', run_id=run_id, worker_id=worker_id, attempts=attempts,
                 initial_task=first_task, next_task=second_task, publish_task=final['publish_task'],
                 node_tasks=final['nodes'], native_launch_count=len(final['launches']), audit_counts=dict(audit))


def read_barrier(process, prefix):
    with selectors.DefaultSelector() as selector:
        selector.register(process.stdout, selectors.EVENT_READ)
        require(selector.select(timeout=60), f'JDI {prefix} timed out')
    line = process.stdout.readline().strip()
    require(line.startswith(prefix), f'JDI expected {prefix}, got {line!r}')
    return line


def committed_prompt(stand, barrier_dir):
    stand.save_flow('prompt-commit', ['shell-hold', 'ai-hold', 'done'])
    run_id = stand.create_run('prompt-commit', i=0)
    wait_event(stand, run_id, 'shell-held')
    before = wait_status(stand, run_id, 'RUNNING')
    require(before['current_node_id'] == 'shell-hold', 'initial shell did not hold the Run')
    worker_id = before['worker_id']
    index = owner_index(stand, worker_id)
    port = stand.port(stand.worker_name(index), 5005)
    cls = 'ru.hgd.sdlc.application.execution.service.OwnedAcpAttemptStart'
    command = ['java', '--add-modules', 'jdk.jdi', '-cp', str(barrier_dir), 'WorkerBarrier',
               '127.0.0.1', str(port), cls, 'prompt', 'entry', run_id, '-', '1', '2']
    process = subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    try:
        read_barrier(process, 'ARMED')
        stand.release(run_id, 'release-shell')
        hit = read_barrier(process, 'HIT')
        fence = dict(re.findall(r'(worker|incarnation|resourceVersion|node|attempt)=([^\s]+)', hit))
        durable = stand.db(f"""select row_to_json(r) from (select id,worker_id,status,current_node_id,resource_version
            from runs where id='{uid(run_id)}') r""")
        attempts = selected_attempts(stand, run_id)
        require(len(attempts) == 2 and attempts[0]['node_id'] == 'shell-hold' and attempts[0]['status'] == 'SUCCEEDED',
                'shell had not recorded its result before AI start')
        ai = attempts[1]
        current = next(w for w in stand.workers() if w['worker_id'] == worker_id)
        require(durable['status'] == 'RUNNING' and durable['current_node_id'] == 'ai-hold' and ai['status'] == 'RUNNING',
                'AI prompt entry occurred before its durable attempt committed')
        require(ai['node_id'] == 'ai-hold' and ai['attempt_no'] == 1 and ai['agent_session_id']
                and ai['checkpoint_ref'] and ai['pre_attempt_sha'], 'committed prompt attempt is incomplete')
        require(fence == {'worker': durable['worker_id'], 'incarnation': current['incarnation_id'],
                          'resourceVersion': str(durable['resource_version']), 'node': durable['current_node_id'],
                          'attempt': ai['id']}, 'physical prompt did not receive the exact durable fence')
        require(not event_rows(stand, run_id, 'prompt-start'), 'ACP peer received prompt before the JDI entry barrier')
        stand.record('prompt-commit-barrier', run_id=run_id, jdi=hit, durable=durable, attempt=ai)
        process.stdin.write('r')
        process.stdin.flush()
        _, errors = process.communicate(timeout=10)
        require(process.returncode == 0, f'JDI failed after releasing prompt: {errors}')
        prompt = wait_event(stand, run_id, 'prompt-start', node='ai-hold')
        require(prompt['sessionId'] == ai['agent_session_id'], 'physical prompt used a different committed session')
        stand.release(run_id, 'release-ai')
        wait_status(stand, run_id, 'COMPLETED')
        require(len(event_rows(stand, run_id, 'prompt-start', node='ai-hold')) == 1, 'committed ACP prompt repeated')
        final = selected_attempts(stand, run_id)
        require(len(final) == 3 and final[1]['id'] == ai['id'] and final[1]['status'] == 'SUCCEEDED',
                'committed attempt was replaced before completion')
        stand.record('prompt-commit-completed', run_id=run_id, prompt=prompt, attempts=final)
    finally:
        if process.poll() is None:
            process.kill()
            process.communicate(timeout=10)


def wake(stand, row, identity):
    worker = stand.worker_name(owner_index(stand, identity['worker_id']))
    request = urllib.request.Request(f'http://127.0.0.1:{stand.port(worker)}/internal/worker/runs/{uid(row["id"])}/wake',
        method='POST', headers={'Content-Type': 'application/json', 'Authorization': 'Bearer ' + stand.tokens[0],
                                'X-HGSDLC-Worker-Protocol-Version': '1'},
        data=json.dumps({'worker_id': identity['worker_id'], 'incarnation_id': identity['incarnation_id']}).encode())
    with urllib.request.urlopen(request, timeout=10) as response:
        require(response.status == 202, 'duplicate owner wake rejected')


def saturated_stop(stand):
    stand.save_flow('queue-hold', ['shell-hold', 'done'])
    capacity = 8
    count = capacity * stand.worker_count + 3
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
        run_ids = list(pool.map(lambda i: stand.create_run('queue-hold', i=i % stand.api_count, feature=f'Queue {i}'),
                                range(count)))
    def saturated():
        rows = run_rows(stand, run_ids)
        return rows if (sum(r['status'] == 'RUNNING' for r in rows) == capacity * stand.worker_count
                        and sum(r['status'] in WAITING for r in rows) == 3) else None
    rows = wait_for('both worker task pools saturated', saturated, timeout=100, interval=.5)
    pending = [row for row in rows if row['status'] in WAITING]
    active = [row for row in rows if row['status'] == 'RUNNING']
    counts = Counter(row['worker_id'] for row in active)
    require(len(counts) == 2 and all(count == capacity for count in counts.values()), 'capacity exceeded')
    expected_owner = min((sum(row['worker_id'] == worker_id for row in pending), worker_id) for worker_id in counts)[1]
    key = str(uuid.uuid4())
    extra = stand.create_run('queue-hold', i=1, key=key, feature='stable placement and replay')
    replay = stand.create_run('queue-hold', i=0, key=key, feature='stable placement and replay')
    require(extra == replay and stand.run(extra)['worker_id'] == expected_owner, 'placement or cross-replica receipt changed')
    run_ids.append(extra)
    pending = [row for row in run_rows(stand, run_ids) if row['status'] in WAITING]
    owner = pending[0]['worker_id']
    ordered = [row for row in pending if row['worker_id'] == owner]
    identity = next(w for w in stand.workers() if w['worker_id'] == owner)
    for row in reversed(ordered):
        wake(stand, row, identity)
    released = next(row for row in active if row['worker_id'] == owner)
    wait_event(stand, released['id'], 'shell-held')
    start = time.monotonic()
    stand.release(released['id'], 'release-shell')
    first = ordered[0]['id']
    wait_event(stand, first, 'shell-held')
    elapsed = time.monotonic() - start
    require(elapsed < 25, 'first queued Run waited for scan fallback')
    current = run_rows(stand, run_ids)
    require(not any(row['id'] != first and row['id'] in {p['id'] for p in ordered} and row['status'] == 'RUNNING'
                    for row in current), 'queue order bypassed')
    victim = next(row for row in active if row['worker_id'] == owner and row['id'] != released['id'])
    wait_event(stand, victim['id'], 'shell-held')
    require(sum(row['worker_id'] == owner and row['status'] == 'RUNNING' for row in current) == capacity,
            'Stop probe does not occupy a saturated owner pool')
    response = stand.api('POST', f'/api/runs/{victim["id"]}/cancel', i=1)
    require(response['status'].upper() == 'STOPPING', 'API did not accept Stop from a saturated owner')
    wait_status(stand, victim['id'], 'CANCELLED')
    require(len(event_rows(stand, victim['id'], 'shell-start')) == 1 and not event_rows(stand, victim['id'], 'shell-complete'),
            'cancelled shell completed or launched again')
    stand.record('saturated-stop', worker_id=owner, active_counts=dict(counts), initially_pending=3,
                 next_run=first, released_run=released['id'], first_wake_ms=round(elapsed * 1000, 3),
                 cancelled_run=victim['id'], stop_response='STOPPING', final_stop_status='CANCELLED')
    for run_id in run_ids:
        if run_id != victim['id']:
            stand.release(run_id, 'release-shell')
    def drained():
        rows = run_rows(stand, run_ids)
        require(not any(row['id'] != victim['id'] and row['status'] in TERMINAL - {'COMPLETED'} for row in rows),
                'unrelated queued Run failed')
        return rows if all(row['status'] == ('CANCELLED' if row['id'] == victim['id'] else 'COMPLETED') for row in rows) else None
    finish = wait_for('remaining queue drained', drained, timeout=100, interval=.5)
    stand.record('queue-drained', counts=dict(Counter(row['status'] for row in finish)))


def gate_resource_handoff(stand):
    worker_id = stand.worker_id(0)
    worker = stand.worker_name(0)
    stand.api('PUT', '/api/settings/runtime', {
        'acp_max_live_processes': 1, 'assistant_max_sessions': 0, 'benchmark_max_sessions': 0})

    def acp_state():
        return stand.api('GET', f'/api/runtime/acp/processes?worker_id={worker_id}')

    def ready_capacity():
        state = acp_state()
        return state if (state['max_live_processes'] == 1 and state['configured_threads'] == 8
                         and state['pool']['occupied'] == 0) else None

    capacity = wait_for('one ACP slot and eight idle Java places', ready_capacity, timeout=60)
    # Let model discovery finish with the regular queue interval, then verify the next poll is far away.
    stand.sql("update system_settings set setting_value='10m',updated_at=now() "
              "where setting_key='runtime.worker.queue-poll-interval'")
    wait_for('Worker scheduled its next queue poll in ten minutes', lambda: re.search(
        r'system_job_schedule_changed name=worker-run-queue .*schedule=PT10M', stand.docker('logs', worker)),
        timeout=45)
    poll_scheduled_at = time.monotonic()
    stand.record('handoff-capacity', worker_id=worker_id, acp_slots=1,
                 java_places=capacity['configured_threads'], queue_poll_interval='10m')

    stand.save_flow('handoff-a', ['ai-hold', 'gate', 'done'])
    stand.save_flow('handoff-b', ['ai-hold', 'done'])
    stand.save_flow('handoff-blocker', ['shell-hold', 'done'])
    run_a = stand.create_run('handoff-a', gate_mode='require_all_gates')
    wait_event(stand, run_a, 'prompt-start', node='ai-hold')
    blockers = []
    # Establish each shell barrier before preparing the next workspace; all seven remain active during handoff.
    for i in range(7):
        blocker = stand.create_run('handoff-blocker', feature=f'Handoff blocker {i + 1}')
        wait_event(stand, blocker, 'shell-held')
        blockers.append(blocker)
    active = run_rows(stand, [run_a, *blockers])
    require(len(active) == 8 and all(row['status'] == 'RUNNING' and row['worker_id'] == worker_id
                                     for row in active), 'owner Java pool is not saturated')
    before = acp_state()
    require(before['pool']['run_slots'] == 1 and [p['run_id'] for p in before['processes']] == [run_a],
            'Run A does not hold the only ACP slot')
    run_b = stand.create_run('handoff-b')
    queued = stand.run(run_b)
    require(queued['worker_id'] == worker_id and queued['status'].upper() in WAITING,
            'Run B was not queued on the saturated owner')
    require(not selected_attempts(stand, run_b) and not event_rows(stand, run_b, 'prompt-start'),
            'Run B started before either resource was freed')

    start = time.monotonic()
    stand.release(run_a, 'release-ai')
    prompt = wait_for('Run B receives the ACP slot without a new wake or planned poll', lambda: next(iter(
        event_rows(stand, run_b, 'prompt-start', node='ai-hold')), None), timeout=25, interval=.2)
    elapsed = time.monotonic() - start
    require(time.monotonic() - poll_scheduled_at < 600, 'handoff overlapped the planned queue poll')
    parked = wait_status(stand, run_a, 'WAITING_GATE')
    tasks_a = settled_tasks(stand, run_a, worker_id, 2)
    tasks_b = inspect_tasks(stand, run_b, worker_id)
    task_a = tasks_a['nodes'][0]['task']
    require(task_a and tasks_a['nodes'] == [{'node': 'ai-hold', 'task': task_a}, {'node': 'gate', 'task': task_a}],
            'Run A did not enter the Gate in its original task')
    require(len(tasks_b['nodes']) == 1 and tasks_b['nodes'][0]['node'] == 'ai-hold', 'Run B did not start one AI attempt')
    task_b = tasks_b['nodes'][0]['task']
    require(task_b and task_b != task_a and task_a in tasks_a['closed_tasks'], 'Run A task was not closed before handoff')
    logs = stand.docker('logs', worker)
    closed = logs.index(f'Process task {task_a} closed on worker')
    started = logs.index(f'Process task {task_b} started on worker')
    require(closed < started, 'Run B acquired a Java place before Run A finished cleanup')
    after = acp_state()
    require(after['pool']['run_slots'] == 1 and [p['run_id'] for p in after['processes']] == [run_b],
            'Run B did not receive the only ACP slot after confirmed exit of Run A')
    require(prompt['launch'] != event_rows(stand, run_a, 'prompt-start')[0]['launch'], 'ACP launch identity was reused')
    active = run_rows(stand, [run_b, *blockers])
    require(all(row['status'] == 'RUNNING' for row in active) and len(active) == 8
            and all(not event_rows(stand, blocker, 'shell-complete') for blocker in blockers),
            'a shell blocker released a Java place during the handoff')
    stand.record('gate-resource-handoff', worker_id=worker_id, run_a=run_a, run_b=run_b,
                 task_a=task_a, task_b=task_b, acp_slots_before=before['pool']['run_slots'],
                 acp_slots_after=after['pool']['run_slots'], held_shell_tasks=len(blockers),
                 handoff_ms=round(elapsed * 1000, 3), queue_poll_interval='10m')

    stand.release(run_b, 'release-ai')
    for blocker in blockers:
        stand.release(blocker, 'release-shell')
    approve(stand, parked['current_gate'])
    for run_id in [run_a, run_b, *blockers]:
        wait_status(stand, run_id, 'COMPLETED')
    for run_id in (run_a, run_b):
        require(len(event_rows(stand, run_id, 'prompt-start')) == 1, 'ACP prompt was repeated')
        require(all(attempt['attempt_no'] == 1 and attempt['status'] == 'SUCCEEDED'
                    for attempt in selected_attempts(stand, run_id)), 'handoff duplicated or lost an attempt')
    stand.record('gate-resource-handoff-completed', completed=2 + len(blockers))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=HERE.parents[2])
    parser.add_argument('--api-jar', type=Path, required=True)
    parser.add_argument('--worker-jar', type=Path, required=True)
    parser.add_argument('--supervisor', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--scenario', choices=('all', 'mixed', 'prompt', 'queue', 'handoff'), default='all')
    args = parser.parse_args()
    require(artifact(args.api_jar)['commit'] == artifact(args.worker_jar)['commit'],
            'mixed acceptance requires one immutable API/Worker revision')
    if args.scenario != 'handoff':
        with tempfile.TemporaryDirectory(prefix='hgsdlc-p2-mixed-jdi-') as name:
            barrier_dir = Path(name)
            subprocess.run(['javac', '--add-modules', 'jdk.jdi', '-d', str(barrier_dir), str(HERE / 'WorkerBarrier.java')],
                           check=True)
            with MixedStand(args.repo, args.api_jar, args.worker_jar, args.supervisor, args.output, debug=True,
                            worker_heartbeat_interval='2s', worker_queue_interval='30s', worker_route_interval='2s') as stand:
                stand.start().setup()
                if args.scenario in ('mixed', 'all'):
                    mixed_chain(stand)
                if args.scenario in ('prompt', 'all'):
                    committed_prompt(stand, barrier_dir)
                if args.scenario in ('queue', 'all'):
                    saturated_stop(stand)
                stand.record('mixed-acceptance-pass', scenario=args.scenario)
    if args.scenario in ('handoff', 'all'):
        output = args.output if args.scenario == 'handoff' else args.output / 'handoff'
        with MixedStand(args.repo, args.api_jar, args.worker_jar, args.supervisor, output, worker_count=1,
                        worker_heartbeat_interval='2s', worker_queue_interval='30s', worker_route_interval='2s') as stand:
            stand.start().setup()
            gate_resource_handoff(stand)
            stand.record('mixed-acceptance-pass', scenario='handoff')


if __name__ == '__main__':
    main()
