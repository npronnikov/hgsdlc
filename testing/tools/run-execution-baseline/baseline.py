#!/usr/bin/env python3
"""Run the fixed P3 baseline against two production API and Worker replicas."""
import argparse
import concurrent.futures
import json
import threading
import time
import urllib.parse
import uuid
from collections import Counter
from pathlib import Path

from stand import Stand, artifact, require, wait_for


SUCCESS = {'SUCCEEDED', 'COMPLETED'}
WAITING = {'CREATED', 'QUEUED'}
FAILURE = {'FAILED', 'CANCELLED', 'CRASHED', 'ERROR'}


def percentile(values, p):
    ordered = sorted(values)
    return round(ordered[max(0, int(len(ordered)*p + .9999)-1)], 3) if ordered else None


def distribution(values):
    values = list(values)
    return dict(count=len(values), min=min(values) if values else None, p50=percentile(values, .5),
                p95=percentile(values, .95), max=max(values) if values else None)


def run_rows(stand, ids):
    if not ids:
        return []
    members = ','.join("'" + str(uuid.UUID(run_id)) + "'" for run_id in ids)
    return stand.db(f"select coalesce(json_agg(r),'[]') from (select id,worker_id,status,current_node_id,created_at,started_at,finished_at,error_code,resource_version from runs where id in ({members}) order by created_at,id) r")


def await_status(stand, ids, expected, timeout=180):
    def check():
        rows = run_rows(stand, ids)
        failures = [r for r in rows if r['status'].upper() in FAILURE - expected]
        require(not failures, f'unexpected failed Runs: {failures}')
        return rows if len(rows) == len(ids) and all(r['status'].upper() in expected for r in rows) else None
    return wait_for(f'Runs reach {expected}', check, timeout=timeout, interval=1)


def create_burst(stand, flow, count, parallel=8):
    def launch(index):
        start = time.monotonic()
        run_id = stand.create_run(flow, i=index % stand.api_count, feature=f'P3 {flow} {index}')
        return run_id, round((time.monotonic()-start)*1000, 3)
    with concurrent.futures.ThreadPoolExecutor(max_workers=parallel) as pool:
        result = list(pool.map(launch, range(count)))
    ids, latencies = zip(*result)
    stand.record('burst-created', flow=flow, count=count, api_parallelism=parallel, creation_ms=distribution(latencies))
    return ids


def analytics(stand, label, repeats=10):
    paths = ['/api/runs?page=0&size=100', '/api/analytics/teams?period=30d',
             f'/api/analytics/projects/{stand.project}/autonomy?period=30d',
             '/api/settings/jobs/history?offset=0&limit=100']
    for path in paths:
        durations = []
        for i in range(repeats):
            start = time.monotonic()
            stand.api('GET', path, i=i % stand.api_count)
            durations.append(round(1000*(time.monotonic()-start), 3))
        stand.record('read-profile', stage=label, path=path, elapsed_ms=distribution(durations))


def pool_snapshot(stand):
    def get_pool(name, index):
        result = {}
        for metric in ('hikaricp.connections.active', 'hikaricp.connections.idle', 'hikaricp.connections.pending', 'hikaricp.connections.max'):
            data = stand.api('GET', '/actuator/metrics/'+metric, base=f'http://127.0.0.1:{stand.port(name)}')
            result[metric] = data['measurements'][0]['value']
        return name.rsplit('-',2)[-2:] + [result]
    return [get_pool(name, i) for i, name in enumerate(stand.api_names+stand.worker_names)]


def sample_database(stand):
    return stand.db("""select json_build_object(
        'connections',(select count(*) from pg_stat_activity where datname=current_database()),
        'active',(select count(*) from pg_stat_activity where datname=current_database() and state='active'),
        'lock_waiters',(select count(*) from pg_stat_activity where datname=current_database() and wait_event_type='Lock'),
        'ungranted_locks',(select count(*) from pg_locks where not granted),
        'deadlocks',(select deadlocks from pg_stat_database where datname=current_database()),
        'runs',(select coalesce(json_agg(r),'[]') from (select worker_id,status,count(*) n from runs group by worker_id,status order by worker_id,status) r))""")


class Sampling:
    def __init__(self, stand, label):
        self.stand, self.label, self.stop, self.samples = stand, label, threading.Event(), []
        self.failure = None

    def __enter__(self):
        def run():
            try:
                while not self.stop.is_set():
                    sample = sample_database(self.stand)
                    self.samples.append(sample)
                    self.stand.record('db-sample', stage=self.label, sample=sample)
                    self.stop.wait(1)
            except Exception as error:
                self.failure = error
        self.thread = threading.Thread(target=run)
        self.thread.start()
        return self

    def __exit__(self, *_):
        self.stop.set()
        self.thread.join()
        if self.failure:
            raise self.failure
        self.stand.record('db-profile', stage=self.label, samples=len(self.samples),
                          max_active=max(x['active'] for x in self.samples),
                          max_connections=max(x['connections'] for x in self.samples),
                          max_lock_waiters=max(x['lock_waiters'] for x in self.samples),
                          max_ungranted_locks=max(x['ungranted_locks'] for x in self.samples),
                          deadlocks_start=self.samples[0]['deadlocks'], deadlocks_end=self.samples[-1]['deadlocks'])


def sse_profile(stand, ids, release):
    # Pair same-filter fan-out with 8 distinct Run subscriptions on each API.
    paths = [f'/api/events/runs?projectId={stand.project}'] * 16 + [f'/api/events/runs?runId={uid}' for uid in ids[:16]]
    ready = threading.Barrier(len(paths) + 1, timeout=45)
    def client(index, path):
        start = time.monotonic()
        with stand.api('GET', path, i=index%2, stream=True, timeout=20) as response:
            require(response.status == 200 and 'text/event-stream' in response.headers['Content-Type'], 'SSE not enabled')
            first_ms = None
            events = 0
            while True:
                line = response.readline()
                require(line, 'SSE connection closed before snapshot')
                if line.startswith(b'event:'):
                    first_ms = round(1000*(time.monotonic()-start), 3)
                    events += 1
                    break
            ready.wait()
            deadline = time.monotonic()+15
            try:
                while time.monotonic() < deadline:
                    line = response.readline()
                    if not line:
                        break
                    if line.startswith(b'event:'):
                        events += 1
            except (TimeoutError, OSError):
                pass
        return {'first_ms':first_ms,'events':events,'filter':'same' if index<16 else 'distinct'}
    with concurrent.futures.ThreadPoolExecutor(max_workers=len(paths)) as pool:
        futures = [pool.submit(client,i,path) for i,path in enumerate(paths)]
        ready.wait()
        release()
        result = [f.result() for f in futures]
    for filter_kind in ('same','distinct'):
        rows = [r for r in result if r['filter']==filter_kind]
        stand.record('sse-profile', filters=filter_kind, clients=len(rows), first_event_ms=distribution(r['first_ms'] for r in rows),
                     event_counts=distribution(r['events'] for r in rows))
        require(all(r['events']>1 for r in rows), f'{filter_kind} SSE client failed to observe update')


def queue_profile(stand):
    with Sampling(stand, 'shell-burst'):
        ids = create_burst(stand,'hold',19)
        def saturated():
            rows = run_rows(stand,ids)
            statuses = Counter(r['status'].upper() for r in rows)
            return rows if statuses['RUNNING']==16 and sum(statuses[x] for x in WAITING)==3 else None
        rows = wait_for('16 RUNNING, 3 CREATED/QUEUED', saturated, timeout=110)
        placement = Counter((r['worker_id'],r['status'].upper()) for r in rows)
        stand.record('saturated-queue', placement={f'{worker}/{status}':count for (worker,status),count in placement.items()},
                     workers=stand.workers(), hikari=pool_snapshot(stand))
        require(len({r['worker_id'] for r in rows})==2,'placement did not use both workers')
        for worker in {r['worker_id'] for r in rows}:
            require(placement[worker,'RUNNING']==8,'expected exactly eight active per worker')
        sse_and_terminal_check_started = time.monotonic()
        sse_profile(stand,ids,lambda:[stand.release(run_id,'release-shell') for run_id in ids])
        finished = await_status(stand,ids,SUCCESS)
        stand.record('shell-burst-drained', count=len(finished), elapsed_sse_and_terminal_check_ms=round(1000*(time.monotonic()-sse_and_terminal_check_started),3))
    return ids


def ai_profile(stand):
    with Sampling(stand,'ai-burst'):
        ids=create_burst(stand,'aihold',8)
        def saturated():
            rows=run_rows(stand,ids)
            statuses=Counter(r['status'].upper() for r in rows)
            return rows if statuses['RUNNING']==6 and sum(statuses[x] for x in WAITING)==2 else None
        rows=wait_for('6 RUNNING ACP, 2 CREATED/QUEUED',saturated,timeout=60)
        require(all(sum(r['worker_id']==worker and r['status'].upper()=='RUNNING' for r in rows)==3
                    for worker in {r['worker_id'] for r in rows}), 'expected exactly three active ACP per Worker')
        stand.record('acp-capacity',placement={f'{worker}/{status}':count for (worker,status),count in
                     Counter((r['worker_id'],r['status'].upper()) for r in rows).items()},
                     workers=stand.workers(), hikari=pool_snapshot(stand))
        for run_id in ids:
            stand.release(run_id,'release-ai')
        await_status(stand,ids,SUCCESS)
        for run_id in ids:
            events=stand.event_rows(run_id)
            require(sum(r['event']=='prompt-start' for r in events)==1,f'duplicate/missing prompt for {run_id}')
    return ids


def history_profile(stand):
    with Sampling(stand,'history-growth'):
        ids=create_burst(stand,'quick',64)
        await_status(stand,ids,SUCCESS,timeout=240)
    for table in ('runs','node_executions','audit_events','scheduler_job_executions','scheduler_delivery_attempts'):
        count=stand.sql(f'select count(*) from {table}')
        size=stand.sql(f"select pg_total_relation_size('{table}')")
        stand.record('history-size',table=table,rows=int(count),total_bytes=int(size))
    return ids


def scheduler_profile(stand):
    schedules=[]
    before=time.monotonic()
    for index in range(6):
        schedule=stand.api('POST','/api/run-schedules',{'project_id':stand.project,'flow_canonical_name':stand.flows['quick'],
            'target_branch':'main','feature_request':f'P3 schedule {index}','publish_mode':'local',
            'ai_session_mode':'isolated_attempt_sessions','gate_mode':'require_all_gates','cron_expr':'0 0 * * * *',
            'timezone':'UTC','overlap_strategy':'queue_one'},i=index%2)
        schedules.append(schedule['id'])
    ids=[]
    for index,schedule_id in enumerate(schedules):
        result=stand.api('POST',f'/api/run-schedules/{schedule_id}/trigger',i=index%2,key=str(uuid.uuid4()))
        if result.get('last_run_id'):
            ids.append(result['last_run_id'])
    def launched():
        results=[s for s in stand.api('GET','/api/run-schedules') if s['id'] in schedules]
        return [s['last_run_id'] for s in results] if len(results)==6 and all(s.get('last_run_id') for s in results) else None
    ids=wait_for('6 scheduled Runs launched',launched,timeout=90,interval=1)
    await_status(stand,ids,SUCCESS)
    journal=stand.db("select coalesce(json_agg(r),'[]') from (select job_name,state,count(*) n,round(avg(extract(epoch from (started_at-scheduled_for))*1000)::numeric,3) mean_start_lag_ms,round(avg(extract(epoch from (finished_at-started_at))*1000)::numeric,3) mean_duration_ms from scheduler_job_executions group by job_name,state order by job_name,state) r")
    stand.record('scheduler-profile',runs=len(ids),elapsed_ms=round(1000*(time.monotonic()-before),3),journal=journal)
    return ids


def restart_profile(stand):
    ids=create_burst(stand,'hold',19)
    def saturated():
        rows=run_rows(stand,ids)
        return rows if sum(r['status'].upper()=='RUNNING' for r in rows)==16 and sum(r['status'].upper() in WAITING for r in rows)==3 else None
    rows=wait_for('restart burst saturated',saturated,timeout=110)
    active=[r['id'] for r in rows if r['status'].upper()=='RUNNING']
    queued=[r['id'] for r in rows if r['status'].upper() in WAITING]
    start=time.monotonic()
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        old=list(pool.map(lambda i:stand.worker_stop(i,kill=True),range(2)))
        list(pool.map(lambda i:stand.worker_start(i),range(2)))
        new=list(pool.map(lambda i:stand.await_worker(i,old=old[i],confirm=True),range(2)))
    elapsed=round(1000*(time.monotonic()-start),3)
    crashed=await_status(stand,active,{'CRASHED'},timeout=90)
    for run_id in queued:
        stand.release(run_id,'release-shell')
    await_status(stand,queued,SUCCESS)
    stand.record('mass-restart-profile',ready_ms=elapsed,crashed=len(crashed),queued_completed=len(queued),
                 generations=[{'worker_id':n['worker_id'],'old':o['incarnation_id'],'new':n['incarnation_id']} for o,n in zip(old,new)])
    require(all(r['error_code']=='RUNTIME_CRASHED' for r in crashed),'crashed Runs missing RUNTIME_CRASHED')
    return ids


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo',type=Path,required=True)
    parser.add_argument('--api-jar',type=Path,required=True)
    parser.add_argument('--worker-jar',type=Path,required=True)
    parser.add_argument('--supervisor',type=Path,required=True)
    parser.add_argument('--output',type=Path,required=True)
    args=parser.parse_args()
    require(artifact(args.api_jar)['commit'] == artifact(args.worker_jar)['commit'],
            'baseline requires API and Worker production JARs from the same commit')
    with Stand(args.repo,args.api_jar,args.worker_jar,args.supervisor,args.output) as stand:
        stand.start().setup()
        stand.save_flow('hold',['shell-hold','done'])
        stand.save_flow('aihold',['ai-hold','done'])
        stand.save_flow('quick',['shell-quick','done'])
        stand.sql("insert into system_settings(setting_key,setting_value,updated_at,updated_by) values('runtime.events.runs.enabled','true',now(),'baseline') on conflict(setting_key) do update set setting_value='true'")
        analytics(stand,'empty')
        queue_profile(stand)
        ai_profile(stand)
        scheduler_profile(stand)
        history_profile(stand)
        analytics(stand,'grown')
        restart_profile(stand)
        stand.record('baseline-pass')


if __name__=='__main__':
    main()
