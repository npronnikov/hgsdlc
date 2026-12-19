#!/usr/bin/env python3
"""Disposable PostgreSQL split stand for production JAR acceptance. Standard library only."""
import base64
import hashlib
import json
import os
import re
import secrets
import subprocess
import time
import urllib.error
import urllib.request
import uuid
import zipfile
from pathlib import Path


FIXTURE = Path(__file__).resolve().parent
RUNTIME_IMAGE = 'hgsdlc-worker-v2/worker-runtime:3ff8daebb'
PG_IMAGE = 'postgres:16-alpine'


def require(value, message):
    if not value:
        raise AssertionError(message)
    return value


def wait_for(description, check, timeout=180, interval=.5):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        result = check()
        if result:
            return result
        time.sleep(interval)
    raise TimeoutError(description)


def uid(value):
    return str(uuid.UUID(value))


def artifact(path):
    with zipfile.ZipFile(path) as jar:
        properties = jar.read('BOOT-INF/classes/build-info/application-build.properties').decode()
    with open(path, 'rb') as binary:
        sha256 = hashlib.file_digest(binary, 'sha256').hexdigest()
    return {'path': str(path), 'commit': re.search(r'^build.commit=(\w+)$', properties, re.M).group(1), 'sha256': sha256}


class Stand:
    def __init__(self, repo, api_jar, worker_jar, supervisor, output, *, fixture=None, fixture_overrides=None,
                 runtime_image=RUNTIME_IMAGE, pg_image=PG_IMAGE, api_count=2, worker_count=2, debug=False,
                 settings_poll_interval=None, worker_heartbeat_interval=None, worker_queue_interval=None,
                 worker_route_interval=None):
        self.repo = Path(repo).resolve()
        self.api_jar = Path(api_jar).resolve()
        self.worker_jar = Path(worker_jar).resolve()
        self.supervisor = Path(supervisor).resolve()
        self.output = Path(output).resolve()
        self.output.mkdir(mode=0o700, parents=True, exist_ok=True)
        self.fixture = Path(fixture).resolve() if fixture else FIXTURE
        self.fixture_overrides = dict(fixture_overrides or {})
        self.runtime_image, self.pg_image = runtime_image, pg_image
        self.api_count, self.worker_count, self.debug = api_count, worker_count, debug
        self.settings_poll_interval = settings_poll_interval
        self.worker_heartbeat_interval = worker_heartbeat_interval
        self.worker_queue_interval = worker_queue_interval
        self.worker_route_interval = worker_route_interval
        self.prefix = 'hgsdlc-p2test-' + uuid.uuid4().hex[:12]
        self.network, self.volume = self.prefix + '-net', self.prefix + '-volume'
        self.pg, self.git = self.prefix + '-pg', self.prefix + '-git'
        self.api_names = [f'{self.prefix}-api-{i}' for i in range(api_count)]
        self.worker_names = [f'{self.prefix}-worker-{i}' for i in range(worker_count)]
        self.containers = set()
        self.volume_id = str(uuid.uuid4())
        self.admin = 'acceptance_admin'
        self.admin_password, self.db_password, self.worker_password = [secrets.token_hex(24) for _ in range(3)]
        self.secret_key = base64.b64encode(secrets.token_bytes(32)).decode()
        self.redact = [self.admin_password, self.db_password, self.worker_password, self.secret_key]
        self.urls, self.tokens, self.project, self.flows = [], [], None, {}
        self.exited = {}

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc_value, traceback):
        self.close()

    def record(self, action, **data):
        row = dict(at=time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()), action=action, **data)
        line = self.redacted(json.dumps(row, ensure_ascii=False, default=str))
        with (self.output / 'evidence.jsonl').open('a') as out:
            out.write(line + '\n')
        print(line, flush=True)

    def redacted(self, text):
        for value in self.redact:
            text = text.replace(value, '[REDACTED]')
        return text

    def docker(self, *args, data=None, check=True, timeout=120):
        result = subprocess.run(['docker', *args], input=data, text=True, capture_output=True, timeout=timeout)
        if check and result.returncode:
            raise AssertionError(f'docker {args[0]} failed: {self.redacted(result.stderr[-2000:])}')
        return result.stdout.strip() if check else result

    def sql(self, sql):
        return self.docker('exec', '-i', self.pg, 'psql', '-X', '-U', 'hgsdlc', '-d', 'split_db', '-Atq',
                           '-v', 'ON_ERROR_STOP=1', data=sql.rstrip(';') + ';\n')

    def db(self, sql):
        return json.loads(self.sql(sql))

    def port(self, name, port=8080):
        return int(self.docker('port', name, str(port) + '/tcp').split(':')[-1])

    def worker_id(self, index):
        return f'baseline-worker-{index}'

    def worker_name(self, index):
        return self.worker_names[index]

    def _env_file(self, name, env):
        path = self.output / ('.' + name + '.env')
        with os.fdopen(os.open(path, os.O_CREAT | os.O_WRONLY | os.O_TRUNC, 0o600), 'w') as stream:
            stream.write(''.join(f'{key}={value}\n' for key, value in env.items()))
        return path

    def _launch(self, name, env, args):
        path = self._env_file(name, env)
        self.containers.add(name)
        try:
            return self.docker('run', '--pull=never', '-d', '--init', '--name', name, '--network', self.network,
                               '--env-file', str(path), *args)
        finally:
            path.unlink()

    def _start_app(self, name, jar, env, worker=False, debug=False):
        opts = ['-p', '127.0.0.1::8080', '-v', f'{jar}:/candidate/app.jar:ro',
                '-v', f'{self.fixture}:/fixture:ro']
        for filename, path in self.fixture_overrides.items():
            require(re.fullmatch(r'[a-zA-Z0-9._-]+', filename), 'invalid fixture filename')
            opts += ['-v', f'{Path(path).resolve()}:/fixture/{filename}:ro']
        if worker:
            opts += ['-v', f'{self.volume}:/tmp/workspace', '-v', f'{self.supervisor}:/usr/local/bin/hgsdlc-process-supervisor:ro']
        java = ['-Xms128m', '-Xmx768m']
        if debug:
            opts += ['-p', '127.0.0.1::5005']
            java += ['-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=*:5005']
        return self._launch(name, env, [*opts, '--entrypoint', '/bin/bash', self.runtime_image, '-ec',
                            'unset HGSDLC_APPLICATION_ROLE; exec java "$@"', '--', *java, '-jar', '/candidate/app.jar',
                            '--management.endpoints.web.exposure.include=health,metrics',
                            '--catalog.seed.repo-url=', '--catalog.seed.default-branch=', '--logging.file.name=',
                            '--hgsdlc.worker.operator-recovery-enabled=true'])

    def _common_env(self, username, password):
        return {'DB_URL': f'jdbc:postgresql://{self.pg}:5432/split_db', 'DB_USERNAME': username,
                'DB_PASSWORD': password, 'HGSDLC_SECRET_STORE_ENCRYPTION_KEY': self.secret_key}

    def _api_ready(self, name):
        if self.docker('inspect', '--format', '{{.State.Running}}', name) != 'true':
            raise RuntimeError(f'{name} exited')
        try:
            with urllib.request.urlopen(f'http://127.0.0.1:{self.port(name)}/actuator/health/readiness', timeout=2) as res:
                return json.load(res).get('status') == 'UP'
        except (OSError, urllib.error.HTTPError):
            return False

    def start(self):
        self.record('profile-artifacts', api=artifact(self.api_jar), worker=artifact(self.worker_jar),
                    supervisor_sha256=hashlib.file_digest(open(self.supervisor, 'rb'), 'sha256').hexdigest(),
                    runtime_image=self.docker('image', 'inspect', self.runtime_image, '--format', '{{.Id}}'),
                    pg_image=self.docker('image', 'inspect', self.pg_image, '--format', '{{.Id}}'),
                    docker_resources=self.docker('info', '--format', '{{.NCPU}} vCPU, {{.MemTotal}} bytes RAM'),
                    api_count=self.api_count, worker_count=self.worker_count, jvm='128MiB/768MiB',
                    settings_poll_interval=self.settings_poll_interval or 'production-default',
                    worker_heartbeat_interval=self.worker_heartbeat_interval or 'production-default',
                    worker_queue_interval=self.worker_queue_interval or 'production-default',
                    worker_route_interval=self.worker_route_interval or 'production-default')
        self.docker('network', 'create', self.network)
        self.docker('volume', 'create', self.volume)
        self.docker('run', '--pull=never', '--rm', '--network', 'none', '--user', '0:0',
                    '-v', f'{self.volume}:/workspace', '--entrypoint', '/bin/sh', self.runtime_image,
                    '-ec', 'chown 10001:10001 /workspace; chmod 700 /workspace; printf "%s\\n" "$1" >/workspace/.hgsdlc-volume-id; chown 10001:10001 /workspace/.hgsdlc-volume-id', '--', self.volume_id)
        self._launch(self.pg, {'POSTGRES_USER': 'hgsdlc', 'POSTGRES_DB': 'split_db', 'POSTGRES_PASSWORD': self.db_password},
                     [self.pg_image])
        wait_for('PostgreSQL readiness', lambda: self.docker('exec', self.pg, 'pg_isready', '-U', 'hgsdlc', '-d', 'split_db', check=False).returncode == 0)
        self._launch(self.git, {'TICK_GIT_ROOT': '/tmp/git'}, ['--network-alias', 'git-fixture', '-v', f'{self.fixture}:/fixture:ro',
                     '--entrypoint', 'node', self.runtime_image, '/fixture/git.cjs'])
        env = self._common_env('hgsdlc', self.db_password)
        env['SPRING_APPLICATION_JSON'] = json.dumps({'auth': {'initialization': {'mode': 'seed'}, 'seed-users': [
            {'username': self.admin, 'display-name': 'Disposable acceptance admin', 'password': self.admin_password, 'global-role': 'ADMIN'}]}}, separators=(',', ':'))
        name = self.api_names[0]
        self._start_app(name, self.api_jar, env)
        wait_for('initial API readiness and migration', lambda: self._api_ready(name))
        self.sql("\\set worker_password '" + self.worker_password + "'\n" + (self.repo / 'deploy/k8s/worker-postgres.sql').read_text())
        timer_settings = {
            'runtime.worker.heartbeat-interval': self.worker_heartbeat_interval,
            'runtime.worker.queue-poll-interval': self.worker_queue_interval,
            'runtime.worker.registry-refresh-interval': self.worker_route_interval,
        }
        for key, value in timer_settings.items():
            if value is not None:
                require(re.fullmatch(r'[1-9][0-9]*(?:ms|s|m|h)', value), 'invalid fixture worker timer duration')
                self.sql(f"insert into system_settings(setting_key,setting_value,updated_at,updated_by) "
                         f"values('{key}','{value}',now(),'baseline-fixture') "
                         "on conflict(setting_key) do update set setting_value=excluded.setting_value")
        if any(timer_settings.values()):
            self.record('fixture-worker-timers', settings={k: v for k, v in timer_settings.items() if v is not None})
        for name in self.api_names[1:]:
            self._start_app(name, self.api_jar, env)
        for index in range(self.worker_count):
            self.worker_start(index, debug=self.debug)
        for name in self.api_names:
            wait_for('API readiness ' + name, lambda: self._api_ready(name))
            self.urls.append(f'http://127.0.0.1:{self.port(name)}')
        for index in range(self.api_count):
            token = self.api('POST', '/api/auth/login', {'username': self.admin, 'password': self.admin_password}, auth=False, i=index)['token']
            self.redact.append(token)
            self.tokens.append(token)
        for index in range(self.worker_count):
            self.await_worker(index)
        return self

    def worker_start(self, index, jar=None, debug=False):
        name = self.worker_name(index)
        env = self._common_env('hgsdlc_worker', self.worker_password)
        env.update({'SPRING_LIQUIBASE_ENABLED': 'false', 'HGSDLC_WORKER_ID': self.worker_id(index),
                    'HGSDLC_WORKER_WORKSPACE_ROOT': '/tmp/workspace', 'HGSDLC_WORKER_WORKSPACE_VOLUME_ID': self.volume_id,
                    'HGSDLC_WORKER_ENDPOINT': f'http://{name}:8080', 'HGSDLC_WORKER_LOCAL_CONTROL_ENABLED': 'true',
                    'HGSDLC_WORKER_OPERATOR_RECOVERY_ENABLED': 'true', 'SERVER_FORWARD_HEADERS_STRATEGY': 'none'})
        if self.settings_poll_interval is not None:
            env['HGSDLC_WORKER_SETTINGS_POLL_INTERVAL'] = self.settings_poll_interval
        selected = Path(jar).resolve() if jar else self.worker_jar
        container = self._start_app(name, selected, env, worker=True, debug=debug)
        debug_port = self.port(name, 5005) if debug else None
        self.record('worker-start', worker_id=self.worker_id(index), container=container,
                    artifact=artifact(selected), debug_port=debug_port)
        return debug_port

    def worker_stop(self, index, kill=False):
        name = self.worker_name(index)
        old = next(w for w in self.workers() if w['worker_id'] == self.worker_id(index))
        container_id = self.docker('inspect', '--format', '{{.Id}}', name)
        if kill:
            self.docker('kill', '--signal=KILL', name)
        else:
            self.docker('exec', name, 'curl', '--fail', '--silent', '--show-error', '--max-time', '125',
                        '--request', 'POST', '--header', 'X-HGSDLC-Worker-Protocol-Version: 1',
                        'http://127.0.0.1:8080/internal/worker/control/drain', timeout=130)
            self.docker('stop', '--time', '120', name, timeout=130)
        state = json.loads(self.docker('inspect', '--format', '{{json .State}}', name))
        require(not state['Running'] and state['Pid'] == 0, 'old worker PID namespace not terminated')
        if kill:
            require(state['ExitCode'] == 137, f'expected SIGKILL exit 137, got {state["ExitCode"]}')
        else:
            require(state['ExitCode'] != 137, 'graceful Worker unexpectedly required SIGKILL')
        self._log(name, f'worker-{index}-{old["incarnation_id"]}.log')
        self.docker('rm', '-v', name)
        self.exited[(index, old['incarnation_id'])] = container_id
        self.record('worker-exited', worker_id=self.worker_id(index), incarnation_id=old['incarnation_id'],
                    container=container_id, exit_code=state['ExitCode'], pid=state['Pid'], killed=kill)
        return old

    def workers(self):
        return self.api('GET', '/api/runtime/server-state/workers')['workers']

    def await_worker(self, index, old=None, confirm=False):
        old_id = old['incarnation_id'] if isinstance(old, dict) else old
        def current():
            return next((w for w in self.workers() if w['worker_id'] == self.worker_id(index)
                         and w['incarnation_id'] != old_id), None)
        def ready():
            worker = current()
            if worker and confirm and worker.get('recovery_problem'):
                predecessors = worker['recovery_problem'].get('confirmable_predecessors', [])
                for predecessor in predecessors:
                    require((index, predecessor) in self.exited, 'no independent exit evidence for predecessor')
                    self.record('worker-starting-fenced', worker_id=self.worker_id(index), worker=worker)
                    self.api('POST', '/api/runtime/server-state/workers/recovery/confirm', {
                        'worker_id': self.worker_id(index), 'incarnation_id': worker['incarnation_id'],
                        'predecessor_incarnation_id': predecessor,
                        'comment': 'Disposable Docker fixture: former container terminated with PID namespace exited; exact container ID recorded'})
                return None
            return worker if worker and worker['state'] == 'READY' else None
        worker = wait_for(f'worker {index} READY', ready, timeout=180, interval=1)
        require(self._api_ready(self.worker_name(index)), 'worker readiness endpoint failed')
        self.record('worker-ready', worker_id=self.worker_id(index), incarnation_id=worker['incarnation_id'], worker=worker)
        return worker

    def api(self, method, path, body=None, *, i=0, auth=True, key=None, stream=False, timeout=30, base=None):
        headers = {'Accept': 'application/json'}
        if auth:
            headers['Authorization'] = 'Bearer ' + self.tokens[i]
        if body is not None:
            headers['Content-Type'] = 'application/json'
        if key:
            headers['Idempotency-Key'] = key
        if stream:
            headers['Accept'] = 'text/event-stream'
        req = urllib.request.Request((base or self.urls[i]) + path, method=method, headers=headers,
                                     data=None if body is None else json.dumps(body).encode())
        try:
            response = urllib.request.urlopen(req, timeout=timeout)
        except urllib.error.HTTPError as error:
            detail = '' if path == '/api/auth/login' else self.redacted(error.read(1000).decode(errors='replace'))
            raise AssertionError(f'{method} {path}: HTTP {error.code} {detail}') from None
        if stream:
            return response
        with response:
            raw = response.read()
        if not raw:
            return None
        data = json.loads(raw)
        return data.get('data', data) if isinstance(data, dict) else data

    def setup(self):
        settings = self.api('PUT', '/api/settings/runtime', {
            'coding_agent': 'qwen', 'default_coding_model': 'fixture-model', 'agent_launch_command': 'node /fixture/agent.cjs',
            'agent_login_shell_enabled': False, 'agent_settings_json_enabled': False, 'acp_max_live_processes': 3,
            'assistant_max_sessions': 1, 'benchmark_max_sessions': 1, 'allow_parallel_runs': True,
            'ai_timeout_seconds': 150, 'assistant_turn_timeout_seconds': 150, 'disk_min_free_gb': 1})
        check = self.api('POST', '/api/settings/coding-agent/check')
        def catalog():
            state = self.api('GET', f"/api/settings/coding-agent/check/{check['check_id']}")
            if state['state'] == 'FAILED':
                raise AssertionError(f"fixture model discovery failed: {state.get('error_code')} {state.get('error_message')}")
            return state if state['state'] == 'SUCCEEDED' else None
        self.record('model-catalog-check', result=wait_for('model catalog READY', catalog))
        providers = settings['scm_providers']
        code = next((p['value'] for p in providers if p.get('default_provider')), providers[0]['value'])
        api_token = secrets.token_hex(24)
        self.redact.append(api_token)
        provider = self.api('POST', '/api/settings/scm-providers', {'name': 'baseline-local-fixture', 'scm_provider': code,
                            'api_base_url': 'http://git-fixture:8088', 'username': 'fixture', 'api_token': api_token})
        teams = self.api('GET', '/api/admin/teams')
        team = next((t for t in teams if t.get('id') == '00000000-0000-0000-0000-000000000001'), None)
        if team is None:
            team = self.api('POST', '/api/admin/teams', {'name': 'isolated-baseline'})
        self.team = team['id']
        self.project = self.api('POST', '/api/projects', {'name': 'execution-baseline', 'description': 'Isolated fixture',
            'team_id': self.team, 'scm_provider_id': provider['id'], 'repositories': [
                {'alias': 'main', 'repo_url': 'http://git-fixture:8088/tick.git', 'default_branch': 'main'}]})['id']
        self.record('fixture-ready', project_id=self.project, team_id=self.team,
                    settings={k: settings.get(k) for k in ('coding_agent', 'default_coding_model', 'acp_max_live_processes',
                    'assistant_max_sessions', 'benchmark_max_sessions', 'allow_parallel_runs')})
        return self

    def save_flow_document(self, name, flow):
        flow_id = 'baseline-' + name + '-' + uuid.uuid4().hex[:8]
        document = dict(flow, id=flow_id, version='0.1', canonical_name=flow_id+'@0.1')
        result = self.api('POST', f'/api/flows/{flow_id}/save', {'flow_id': flow_id, 'coding_agent': 'qwen',
            'team_code': None, 'platform_code': 'BACK', 'tags': [], 'scope': 'team', 'lifecycle_status': 'active',
            'flow_kind': None, 'risk_level': None, 'forked_from': None, 'forked_by': None, 'source_ref': None,
            'source_path': None, 'base_version': None, 'flow_yaml': json.dumps(document), 'publish': True,
            'release': False, 'resource_version': 0}, key=str(uuid.uuid4()))
        self.flows[name] = result.get('canonical_name', document['canonical_name'])
        return self.flows[name]

    def save_flow(self, name, nodes):
        flow = {'title': 'Baseline '+name, 'description': 'Isolated deterministic fixture', 'start_node_id': nodes[0],
                'failure_node_id': 'failed', 'fail_on_missing_declared_output': False,
                'fail_on_missing_expected_mutation': False, 'nodes': []}
        for i, node in enumerate(nodes):
            n = {'id': node, 'title': node, 'execution_context': []}
            if node == 'done':
                n.update(type='terminal', produced_artifacts=[], expected_mutations=[])
            elif node == 'gate':
                n.update(type='human_approval', review_artifacts=[], allowed_actions=['approve','rework'],
                         on_approve={'transition': nodes[i+1]}, on_rework={'transition': nodes[0]})
            elif node.startswith('ai-'):
                n.update(type='ai', routing_type='static', instruction=f'TICK_FIXTURE_NODE={node}; Complete this deterministic fixture turn.',
                         produced_artifacts=[], expected_mutations=[], on_success={'transition': nodes[i+1]})
            else:
                n.update(type='command', routing_type='static', instruction=f'node /fixture/shell.cjs {node}',
                         produced_artifacts=[], expected_mutations=[], on_success={'transition': nodes[i+1]})
            flow['nodes'].append(n)
        flow['nodes'].append({'id': 'failed', 'title': 'Failure', 'type': 'terminal', 'execution_context': [],
                              'produced_artifacts': [], 'expected_mutations': []})
        return self.save_flow_document(name, flow)

    def create_run(self, name, *, i=0, key=None, feature=None, **extra):
        data = {'flow_canonical_name': self.flows[name], 'feature_request': feature or 'baseline '+name,
                'publish_mode': 'local', 'ai_session_mode': 'shared_run_session', 'debug_mode': False, **extra}
        return uid(self.api('POST', f'/api/projects/{self.project}/runs', data, i=i, key=key or str(uuid.uuid4()))['run_id'])

    def run(self, run_id, i=0):
        return self.api('GET', f'/api/runs/{uid(run_id)}', i=i)

    def attempts(self, run_id):
        return self.db(f"select coalesce(json_agg(n),'[]') from (select * from node_executions where run_id='{uid(run_id)}' order by started_at,id) n")

    def event_rows(self, run_id):
        name = next((n for n in self.worker_names if self.docker('inspect', '--format', '{{.State.Running}}', n, check=False).stdout.strip() == 'true'), None)
        if name is None:
            return []
        result = self.docker('exec', name, 'cat', f'/tmp/workspace/.tick-acceptance/{uid(run_id)}/events.jsonl', check=False)
        return [json.loads(line) for line in result.stdout.splitlines() if line.strip()] if result.returncode == 0 else []

    def release(self, run_id, barrier):
        require(re.fullmatch(r'[a-z-]+', barrier), 'invalid fixture barrier')
        path = f'/tmp/workspace/.tick-acceptance/{uid(run_id)}'
        self.docker('exec', self.worker_names[0], 'sh', '-ec', 'mkdir -p "$1"; touch "$1/$2"', '--', path, barrier)

    def _log(self, name, filename=None):
        result = self.docker('logs', name, check=False)
        (self.output / (filename or name + '.log')).write_text(self.redacted(result.stdout + result.stderr))

    def close(self):
        for name in sorted(self.containers):
            if self.docker('inspect', name, check=False).returncode == 0:
                self._log(name)
                self.docker('rm', '-f', '-v', name, check=False)
        self.docker('volume', 'rm', self.volume, check=False)
        self.docker('network', 'rm', self.network, check=False)
        remaining = {
            'containers': self.docker('ps', '-a', '--filter', 'name='+self.prefix, '--format', '{{.Names}}'),
            'volumes': self.docker('volume', 'ls', '--filter', 'name='+self.prefix, '--format', '{{.Name}}'),
            'networks': self.docker('network', 'ls', '--filter', 'name='+self.prefix, '--format', '{{.Name}}'),
        }
        self.record('stand-teardown', prefix=self.prefix, remaining=remaining)
        require(not any(remaining.values()), f'resources remain after disposable stand teardown: {remaining}')
