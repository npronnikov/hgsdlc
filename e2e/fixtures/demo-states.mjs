#!/usr/bin/env node
/**
 * demo-states.mjs — демо-состояния двух фич через РЕАЛЬНЫЕ API (без прямого SQL):
 * health статусы честно вычисляются на чтении. Запуск против живого стенда:
 *
 *   node e2e/fixtures/demo-states.mjs [baseUrl]      # по умолчанию http://127.0.0.1:18101
 *
 * Покрывает:
 *
 *  A. Конфигурации запуска (вкладка «Конфигурации запуска» в настройках проекта
 *     и поиск в консоли) — все health-состояния:
 *     - «Всё ок»: флоу published, артефакт-репо на месте, адаптер ACTIVE
 *     - «Артефакт-репозиторий не задан» (unset)
 *     - «Репозиторий удалён из проекта» (missing)
 *     - «Адаптер отключён» (disabled)
 *     - «Адаптер удалён» (missing)
 *     - «Флоу не опубликован»: сохранён draft v0.2 поверх published v0.1
 *     - «Флоу выведен»: deprecate
 *     - несколько конфигураций на один флоу + второй проект (кросс-проектный поиск)
 *
 *  B. Внешние гейты (панель рана /runs/{id}/external-gates) — исходы исполнений
 *     на встроенном fake-Jenkins (живой HTTP-сервер, протокол как в e2e):
 *     - RESOLVED route=on_success (зелёная сборка)
 *     - RESOLVED route=on_rework (красная сборка → revisit → вторая зелёная)
 *     - TIMED_OUT (сборка не завершается, deadline)
 *     - FAILED (401 на trigger → техническая ошибка)
 *     - CANCELLED (ран отменён в ожидании гейта)
 *     - WAITING (живой ран остаётся в ожидании — панель с поллингом)
 *
 *  Недостижимо безопасно: DELIVERY_UNKNOWN/RESOLVING/DISPATCH_PENDING —
 *  транзиентные состояния живого цикла, в демо-набор не включены.
 *
 * Требования к стенду: свежая e2e-БД (SPRING_PROFILES_ACTIVE=e2e), admin/admin,
 * рабочий каталог репозитория (читает fixtures/flows/external-gate.yaml).
 */

import http from 'node:http';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

const BASE = process.argv[2] ?? 'http://127.0.0.1:18101';
const HERE = dirname(fileURLToPath(import.meta.url));

const login = async (username, password) => {
  const r = await fetch(`${BASE}/api/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password }),
  });
  const j = await r.json();
  if (!j?.data?.token) throw new Error(`login failed: ${JSON.stringify(j).slice(0, 200)}`);
  return j.data.token;
};
const token = await login('admin', 'admin');
const H = { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' };

const api = async (method, path, body, extra = {}) => {
  const r = await fetch(BASE + path, {
    method,
    headers: { ...H, ...extra },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await r.text();
  const j = text ? JSON.parse(text) : {};
  if (!r.ok) throw new Error(`${method} ${path}: ${r.status} ${text.slice(0, 300)}`);
  return j.data ?? j;
};
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

// ─────────────────────────────────────────────────────────────────────────────
// Fake Jenkins: один сервер, поведение по пути job (протокол e2e-фикстуры)
// ─────────────────────────────────────────────────────────────────────────────
class DemoJenkins {
  constructor() {
    this.queue = 0;
    this.buildsByPath = new Map(); // jobPath → сценарий
    this.stalledQueueItems = new Set(); // queue id stalled-сценариев: executable никогда не появится
    this.server = http.createServer((req, res) => this.handle(req, res));
    this.url = '';
  }

  async start() {
    await new Promise((resolve, reject) => {
      this.server.once('error', reject);
      this.server.listen(0, '127.0.0.1', () => {
        this.url = `http://127.0.0.1:${this.server.address().port}`;
        resolve();
      });
    });
    return this;
  }

  async stop() {
    await new Promise((resolve) => this.server.close(() => resolve()));
  }

  handle(req, res) {
    const url = req.url ?? '';
    const path = url.split('?')[0]; // Jenkins поллинг идёт с ?tree=… — матчим путь
    let body = '';
    req.on('data', (c) => { body += String(c); });
    req.on('end', () => {
      const send = (status, payload, headers = {}) => {
        const text = typeof payload === 'string' ? payload : JSON.stringify(payload);
        res.writeHead(status, { 'Content-Type': 'application/json', ...headers });
        res.end(text);
      };
      // crumb: отдаём простенький, чтобы диспетчер не считал крамб недоступным
      if (req.method === 'GET' && path.includes('/crumbIssuer/api/json')) {
        send(200, { crumb: 'demo-crumb', crumbRequestField: 'Jenkins-Crumb' });
        return;
      }
      // job info (валидация job.path при создании/проверке адаптера)
      const ji = /^\/job\/([a-z0-9-]+)\/api\/json$/.exec(path);
      if (req.method === 'GET' && ji) {
        send(200, { name: ji[1], buildable: true, url: `${this.url}/job/${ji[1]}/` });
        return;
      }
      // trigger: 401-сценарий или 201 + Location (stalled — очередь без executable)
      if (req.method === 'POST' && path.endsWith('/buildWithParameters')) {
        const jobPath = url.slice(0, url.indexOf('/buildWithParameters'));
        const script = this.buildsByPath.get(jobPath);
        if (!script) { send(404, ''); return; }
        if (script.unauthorized) {
          send(401, { error: 'invalid token' });
          return;
        }
        this.queue += 1;
        if (script.stall) this.stalledQueueItems.add(this.queue);
        const n = 1000 + this.queue;
        script.builds.push(n);
        send(201, '', { Location: `${this.url}/queue/item/${this.queue}/` });
        return;
      }
      // queue poll: stalled — вечное «waiting for executor»
      const qm = /^\/queue\/item\/(\d+)\/api\/json$/.exec(path);
      if (req.method === 'GET' && qm) {
        const id = Number(qm[1]);
        if (this.stalledQueueItems.has(id)) {
          send(200, { id, cancelled: false, why: 'waiting for executor', executable: null });
          return;
        }
        const n = 1000 + id;
        send(200, { id, cancelled: false, why: null, executable: { number: n, url: `${this.url}/job/demo/${n}/` } });
        return;
      }
      // build poll: результат по сценарию пути
      const bm = /^\/job\/demo\/(\d+)\/api\/json$/.exec(path);
      if (req.method === 'GET' && bm) {
        const n = Number(bm[1]);
        const entry = [...this.buildsByPath.entries()].find(([, s]) => s.builds.includes(n));
        const script = entry?.[1];
        if (!script) { send(404, ''); return; }
        if (script.stall) {
          send(200, { number: n, building: true, result: null });
          return;
        }
        const attempt = script.builds.indexOf(n) + 1;
        const result = script.results[Math.min(attempt - 1, script.results.length - 1)];
        send(200, { number: n, building: false, result });
        return;
      }
      if (path.includes('hgsdlc-gate-result.json') || path.includes('testReport')) {
        send(404, '');
        return;
      }
      if (path.includes('logText/progressiveText')) {
        send(200, '[INFO] demo build log\n[INFO] build finished\n');
        return;
      }
      send(404, '');
    });
  }
}

const jenkins = await new DemoJenkins().start();
// сценарии по job-путям адаптеров
const jobs = {
  success: { results: ['SUCCESS'], builds: [] },
  flip: { results: ['FAILURE', 'SUCCESS'], builds: [] }, // on_rework → вторая зелёная
  'stall-short': { stall: true, builds: [] },             // TIMED_OUT (timeout 40s)
  'stall-long': { stall: true, builds: [] },              // WAITING/CANCELLED (timeout 30m)
  unauth: { unauthorized: true, builds: [] },             // FAILED (401 на trigger)
};
for (const [name, script] of Object.entries(jobs)) {
  jenkins.buildsByPath.set(`/job/${name}`, script);
}

const mkYaml = (jobName) => [
  'connection:',
  `  baseUrl: ${jenkins.url}`,
  '  username: demo',
  `job:`,
  `  path: ${jobName}`,
].join('\n');

// completion-параметры адаптера — поля БД; минимум таймаута 60s
const completionFor = (key) => key === 'hold'
  ? { completion_mode: 'polling', completion_timeout_seconds: 1800, poll_interval_seconds: 5 }
  : { completion_mode: 'polling', completion_timeout_seconds: 60, poll_interval_seconds: 5 };

const summary = { adapters: [], configs: [], runs: [], notes: [] };

const main = async () => {
  // ───────── подготовка стенда ─────────
  {
    const rt = await api('GET', '/api/settings/runtime');
    if (rt.coding_agent !== 'claude') {
      await api('PUT', '/api/settings/runtime', { ...rt, coding_agent: 'claude' });
      summary.notes.push('runtime.coding_agent → claude');
    }
  }
  let providerId = (await api('GET', '/api/settings/scm-providers'))[0]?.id;
  if (!providerId) {
    const rt = await api('GET', '/api/settings/runtime');
    const code = rt.scm_providers?.[0]?.value ?? 'gitea';
    providerId = (await api('POST', '/api/settings/scm-providers',
      { name: 'demo-states-scm', scm_provider: code, api_base_url: 'http://localhost' })).id;
  }
  const teamId = (await api('POST', '/api/admin/teams', { name: 'Demo States Team' })).id;
  const repoUrl = 'file://localhost/tmp/extgate-demo/repo/.git';

  const adapters = {};
  for (const [key, jobSegment] of Object.entries({
    ok: 'success', disabled: 'flip', gone: 'stall-short',
    timeout: 'stall-short', unauth: 'unauth', hold: 'stall-long', flip: 'flip',
  })) {
    const id = `jenkins@demo-${key}-${Date.now().toString(36)}`;
    await api('POST', `/api/teams/${teamId}/external-gates/adapters`, {
      id, providerType: 'jenkins', displayName: `Demo ${key}`, configYaml: mkYaml(jobSegment),
      secretInput: 'demo-token', activate: true, ...completionFor(key),
    });
    adapters[key] = id;
  }
  summary.adapters = Object.entries(adapters).map(([k, v]) => `${k}: ${v}`);

  const projectId = (await api('POST', '/api/projects', {
    name: 'Demo States', scm_provider_id: providerId, team_id: teamId,
    repositories: [
      { alias: 'main', repo_url: repoUrl, default_branch: 'main' },
      { alias: 'artifacts', repo_url: repoUrl, default_branch: 'main' },
      { alias: 'artifacts-extra', repo_url: repoUrl, default_branch: 'main' },
    ],
  })).id;
  const project2Id = (await api('POST', '/api/projects', {
    name: 'Demo States 2', scm_provider_id: providerId, team_id: teamId,
    repositories: [{ alias: 'main', repo_url: repoUrl, default_branch: 'main' }],
  })).id;

  // флоу: паттерн external-gate.yaml с уникальными id
  const baseYaml = readFileSync(join(HERE, 'flows', 'external-gate.yaml'), 'utf8');
  const mkFlow = (n) => baseYaml
    .replaceAll('e2e-external-gate-1', `demo-states-flow-${n}`)
    .replaceAll('e2e-external-gate-1@0.1', `demo-states-flow-${n}@0.1`)
    .replaceAll('e2e-fix-code', `demo-code-${n}`)
    .replaceAll('e2e-gate', 'demo-gate');
  const saveFlow = (n, publish, key) => api('POST', `/api/flows/demo-states-flow-${n}/save`, {
    flow_id: `demo-states-flow-${n}`, coding_agent: 'claude', team_code: null, platform_code: 'BACK',
    tags: [], flow_kind: null, risk_level: null, scope: 'team', lifecycle_status: 'active',
    forked_from: null, forked_by: null, source_ref: null, source_path: null,
    flow_yaml: mkFlow(n), publish, release: false, base_version: null, resource_version: 0,
  }, { 'Idempotency-Key': `demo-states-flow-${n}-${key}` });
  await saveFlow(1, true, 'v1');
  await saveFlow(2, true, 'v1');
  await saveFlow(3, true, 'v1');

  // ───────── A. Конфигурации запуска: все health-состояния ─────────
  // Idempotency-Key обязан быть ASCII — ключи-слаги, имена конфигураций кириллицей
  const cfg = (slug, name, extra) => api('PUT', `/api/projects/${projectId}/launch-profiles`, {
    name, flow_canonical_name: 'demo-states-flow-1@0.1',
    flow_repository_alias: 'artifacts', publish_mode: 'direct_push',
    gate_mode: 'require_all_gates',
    external_gate_bindings: { 'demo-gate': adapters.ok },
    expected_resource_version: null,
    ...extra,
  }, { 'Idempotency-Key': `demo-cfg-${slug}` });

  await cfg('a1', 'A1 Всё ок', {});                                        // ok/ok/ok
  await cfg('a2', 'A2 Репозиторий не задан', { flow_repository_alias: null, external_gate_bindings: {} }); // unset
  await cfg('a3', 'A3 Репозиторий удалён', { flow_repository_alias: 'artifacts-extra', external_gate_bindings: {} });
  await cfg('a4', 'A4 Адаптер отключён', { external_gate_bindings: { 'demo-gate': adapters.disabled } });
  await cfg('a5', 'A5 Адаптер удалён', { external_gate_bindings: { 'demo-gate': adapters.gone } });
  await cfg('a6', 'A6 Флоу не опубликован', { flow_canonical_name: 'demo-states-flow-2@0.1' });
  await cfg('a7', 'A7 Флоу выведен', { flow_canonical_name: 'demo-states-flow-3@0.1' });

  // второй проект — кросс-проектный поиск
  await api('PUT', `/api/projects/${project2Id}/launch-profiles`, {
    name: 'B1 Второй проект', flow_canonical_name: 'demo-states-flow-1@0.1',
    flow_repository_alias: 'main', publish_mode: 'branch', gate_mode: 'skip_all_gates',
    external_gate_bindings: {}, expected_resource_version: null,
  }, { 'Idempotency-Key': 'demo-cfg-b1' });

  // протухание: репозиторий удалён из проекта
  {
    const p = await api('GET', `/api/projects/${projectId}`);
    await api('PATCH', `/api/projects/${projectId}`, {
      resource_version: p.resource_version,
      repositories: p.repositories.filter((r) => r.alias !== 'artifacts-extra'),
    });
  }
  // протухание: адаптер отключён
  await api('PUT', `/api/teams/${teamId}/external-gates/adapters/${adapters.disabled}`, { status: 'DISABLED' });
  // протухание: адаптер удалён
  await api('DELETE', `/api/teams/${teamId}/external-gates/adapters/${adapters.gone}`);
  // протухание: draft v0.2 поверх published v0.1 (флоу «не опубликован»);
  // новый драфт без существующего требует resource_version = 0
  await api('POST', '/api/flows/demo-states-flow-2/save', {
    flow_id: 'demo-states-flow-2', coding_agent: 'claude', team_code: null, platform_code: 'BACK',
    tags: [], flow_kind: null, risk_level: null, scope: 'team', lifecycle_status: 'active',
    forked_from: null, forked_by: null, source_ref: null, source_path: null,
    flow_yaml: mkFlow(2), publish: false, release: false, base_version: null,
    resource_version: 0,
  }, { 'Idempotency-Key': 'demo-states-flow-2-draft' });
  // протухание: флоу выведен (deprecate)
  await api('POST', '/api/flows/demo-states-flow-3/deprecate');

  // ───────── B. Внешние гейты: исходы исполнений ─────────
  const launch = async (adapterKey, tag, project = projectId) => {
    const r = await api('POST', `/api/projects/${project}/runs`, {
      flow_canonical_name: 'demo-states-flow-1@0.1',
      feature_request: `demo-states: кейс ${tag}`,
      publish_mode: 'local', ai_session_mode: 'isolated_attempt_sessions',
      debug_mode: true,
      repository_aliases: ['main'], flow_repository_alias: 'main',
      external_gate_bindings: { 'demo-gate': adapters[adapterKey] },
    }, { 'Idempotency-Key': `demo-run-${tag}-${Date.now()}` });
    summary.runs.push({ tag, adapter: adapterKey, run_id: r.run_id });
    return r.run_id;
  };

  const waitRun = async (runId, predicate, timeoutMs, tag) => {
    const deadline = Date.now() + timeoutMs;
    let last;
    for (;;) {
      last = await api('GET', `/api/runs/${runId}`);
      if (predicate(last.status)) return last;
      if (Date.now() > deadline) throw new Error(`run ${tag} timeout, status=${last.status}`);
      await sleep(2000);
    }
  };
  const terminal = (s) => ['completed', 'failed', 'error', 'cancelled'].includes(s);

  // B1: RESOLVED on_success
  await waitRun(await launch('ok', 'on-success'), terminal, 240_000, 'on-success');
  // B2: RESOLVED on_rework → revisit → вторая попытка зелёная → completed
  await waitRun(await launch('flip', 'on-rework'), terminal, 300_000, 'on-rework');
  // B3: TIMED_OUT (stall 40s deadline → on_timeout → terminal)
  await waitRun(await launch('timeout', 'timed-out'), terminal, 300_000, 'timed-out');
  // B4: FAILED (401 на trigger)
  await waitRun(await launch('unauth', 'failed'), terminal, 240_000, 'failed');
  // B5: CANCELLED — дождаться, когда исполнение перейдёт в waiting, и отменить
  const waitExecution = async (runId, predicate, timeoutMs, tag) => {
    const deadline = Date.now() + timeoutMs;
    for (;;) {
      let gates = [];
      try { gates = await api('GET', `/api/runs/${runId}/external-gates`); } catch { /* ещё нет */ }
      if (gates.length > 0 && predicate(gates[0].status)) return gates[0];
      if (Date.now() > deadline) throw new Error(`execution ${tag} timeout, last=${JSON.stringify(gates)}`);
      await sleep(2000);
    }
  };
  {
    const runId = await launch('hold', 'cancelled');
    await waitExecution(runId, (st) => st === 'waiting', 240_000, 'cancelled-wait');
    await api('POST', `/api/runs/${runId}/cancel`, {});
  }
  // B6: WAITING — живой ран остаётся в ожидании (поллинг-панель в UI)
  await launch('hold', 'waiting-live');

  // ───────── итоговая сводка ─────────
  console.log('\n════ Конфигурации запуска (health на чтении) ════');
  for (const p of [projectId, project2Id]) {
    const list = await api('GET', `/api/projects/${p}/launch-profiles`);
    for (const c of list) {
      console.log(`${c.name} | flow=${c.flow_canonical_name} (${c.flow_status}) | repo=${c.flow_repository_alias ?? '—'} (${c.repository_alias_status}) | bindings=${c.bindings_health.map((b) => `${b.node_id}→${b.adapter_id}:${b.status}`).join(',') || '—'}`);
    }
  }
  console.log('\n════ Внешние гейты: исполнения по ранам ════');
  for (const r of summary.runs) {
    const run = await api('GET', `/api/runs/${r.run_id}`);
    let gates = [];
    try { gates = await api('GET', `/api/runs/${r.run_id}/external-gates`); } catch { /* панель может быть пустой */ }
    console.log(`${r.tag} | run=${run.status} | executions=${gates.map((g) => `${g.status}/${g.route ?? '—'}/polls=${g.poll_count ?? 0}`).join(', ')}`);
  }
  console.log(`\nПроекты: Demo States=${projectId} / Demo States 2=${project2Id}`);
  console.log(`Fake Jenkins: ${jenkins.url}`);
  console.log('Недостижимо в демо: DELIVERY_UNKNOWN / RESOLVING / DISPATCH_PENDING (транзиентные).');
  console.log('NB: теги «не опубликован»/«выведен» у конфигурации зависят от того, какую версию');
  console.log('    флоу возвращает findFirstByCanonicalName (порядок строк) — при живом published');
  console.log('    v0.1 читается она; сами флоу A6 (draft v0.2) и A7 (deprecated) видны в каталоге.');
};

let seedOk = false;
try {
  await main();
  seedOk = true;
} catch (e) {
  console.error('DEMO SEED FAILED:', e?.stack ?? e);
} finally {
  // сервер держим открытым только при успехе: живой WAITING-ран продолжает
  // поллить fake Jenkins, пока жив процесс скрипта (DEMO_KEEP_ALIVE=1)
  if (seedOk && process.env.DEMO_KEEP_ALIVE) {
    console.log('\nDEMO_KEEP_ALIVE=1: fake Jenkins держим открытым (Ctrl+C — завершить).');
    await new Promise(() => {});
  } else {
    await jenkins.stop().catch(() => {});
    if (!seedOk) process.exit(1);
  }
}
