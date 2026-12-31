import { readFileSync, mkdirSync, writeFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';
import type { APIRequestContext } from '@playwright/test';
import type {
  Artifact,
  GateInboxItem,
  GatePredicate,
  ProjectRepository,
  ProjectRules,
  ProjectSummary,
  RunRepository,
  SubagentCatalogItem,
  SkillCatalogItem,
  Run,
  TeamSummary,
  UserSummary,
} from './types';

const __dirname = dirname(fileURLToPath(import.meta.url));

const FLOWS_DIR = resolve(__dirname, 'flows');
const MAKE_REPO_SCRIPT = resolve(__dirname, '../scripts/make-fixture-repo.sh');
// development's SCM validation требует host в URL репо, совпадающий с host'ом api_base_url
// провайдера. Локальный bare-репо host'а не имеет → оборачиваем в git file://-транспорт с
// host=localhost (совпадает с api_base_url e2e-провайдера); git клонирует его локально.
const SCM_PROVIDER_API_BASE = 'http://localhost';
const fixtureRepoUrl = (rawPath: string): string => `file://localhost${rawPath}`;
const STORAGE_STATE_PATH = process.env.E2E_STORAGE_STATE
  ? resolve(process.env.E2E_STORAGE_STATE)
  : resolve(__dirname, '../storageState.json');
const DEFAULT_TEAM_ID = '00000000-0000-0000-0000-000000000001';

const sleep = (ms: number): Promise<void> => new Promise((r) => setTimeout(r, ms));
const runTag = (): string => `${Date.now().toString(36)}-${randomUUID().slice(0, 6)}`;

type Headers = Record<string, string>;

interface RunChangeRow {
  repo_alias?: string;
  path?: string;
  workspace_path?: string;
  status?: string;
  [k: string]: unknown;
}

interface RunChanges {
  workspace_ready?: boolean;
  changes?: RunChangeRow[];
  files_changed?: number;
  repositories?: { alias?: string; changes?: RunChangeRow[]; files_changed?: number }[];
  [k: string]: unknown;
}

interface RunFile {
  content?: string;
  hash?: string;
  [k: string]: unknown;
}

interface ApiKeyCreate {
  api_key: string;
  key: { id?: string; name?: string };
}

async function unwrap(res: { json: () => Promise<unknown> }): Promise<unknown> {
  const json = (await res.json().catch(() => ({}))) as { data?: unknown } | unknown;
  if (json && typeof json === 'object' && 'data' in json) return (json as { data: unknown }).data;
  return json;
}

function readAdminToken(): string {
  const state = JSON.parse(readFileSync(STORAGE_STATE_PATH, 'utf8')) as {
    origins?: { localStorage?: { name: string; value: string }[] }[];
  };
  const token = state.origins?.[0]?.localStorage?.find((e) => e.name === 'authToken')?.value;
  if (!token) throw new Error('authToken not found — run e2e global-setup first (npm test)');
  return token;
}

function flowMeta(yaml: string): { id: string | null; canonical: string | null } {
  const id = /^id:\s*(.+)$/m.exec(yaml)?.[1]?.trim() ?? null;
  const canonical = /^canonical_name:\s*(.+)$/m.exec(yaml)?.[1]?.trim() ?? (id ? `${id}@0.1` : null);
  return { id, canonical };
}

interface WorldUser {
  password: string;
  globalRole: string | null;
  teamRole: string | null;
}

export class World {
  request: APIRequestContext;
  adminToken: string;
  teamId: string = DEFAULT_TEAM_ID;
  projectId: string | null = null;
  scmProviderId: string | null = null;
  flowCanonicalName: string | null = null;
  runId: string | null = null;
  users: Record<string, WorldUser> = {};

  constructor(request: APIRequestContext) {
    this.request = request;
    this.adminToken = readAdminToken();
  }

  authHeaders(token: string = this.adminToken, extra: Headers = {}): Headers {
    return { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json', ...extra };
  }
  idempotent(): Headers {
    return { 'Idempotency-Key': randomUUID() };
  }

  withTeam(): this {
    this.teamId = DEFAULT_TEAM_ID;
    return this;
  }

  async withNewTeam(name = `e2e-team-${runTag()}`): Promise<this> {
    const res = await this.request.post('/api/admin/teams', {
      headers: this.authHeaders(),
      data: { name },
    });
    if (!res.ok()) throw new Error(`withNewTeam failed: HTTP ${res.status()} ${await res.text()}`);
    this.teamId = ((await unwrap(res)) as TeamSummary).id;
    return this;
  }

  async withUser({
    username,
    password,
    globalRole = null,
    teamRole = null,
    teamId,
  }: {
    username: string;
    password: string;
    globalRole?: string | null;
    teamRole?: string | null;
    teamId?: string;
  }): Promise<this> {
    const res = await this.request.post('/api/admin/users', {
      headers: this.authHeaders(),
      data: {
        username,
        display_name: username,
        password,
        roles: null,
        global_role: globalRole,
        team_role: teamRole,
        team_id: teamId ?? (teamRole ? this.teamId : null),
      },
    });
    if (!res.ok() && res.status() !== 409) {
      throw new Error(`withUser(${username}) failed: HTTP ${res.status()} ${await res.text()}`);
    }
    this.users[username] = { password, globalRole, teamRole };
    return this;
  }

  async userToken(username: string): Promise<string> {
    const u = this.users[username];
    if (!u) throw new Error(`userToken: unknown user ${username}`);
    const res = await this.request.post('/api/auth/login', {
      headers: { 'Content-Type': 'application/json' },
      data: { username, password: u.password },
    });
    if (!res.ok()) throw new Error(`login ${username}: HTTP ${res.status()} ${await res.text()}`);
    const json = (await res.json()) as { data?: { token?: string }; token?: string };
    return json?.data?.token ?? json?.token ?? '';
  }

  /**
   * development требует scm_provider_id при создании проекта (multi-SCM-provider).
   * Провайдер по умолчанию не создан, поэтому World создаёт его идемпотентно: list →
   * переиспользование по имени → create. Код провайдера берём из runtime options
   * (default_provider), чтобы не жёстко задавать значение, зависящее от конфигурации.
   * Credentials не нужны — e2e не вызывает реальный SCM API, раны выполняются на
   * локальном тестовом репозитории.
   */
  async ensureScmProvider(): Promise<string> {
    if (this.scmProviderId) return this.scmProviderId;
    const E2E_PROVIDER_NAME = 'e2e-v2-scm';
    const E2E_PROVIDER_API_BASE = SCM_PROVIDER_API_BASE;
    const reuseExisting = async (): Promise<string | null> => {
      const listRes = await this.request.get('/api/settings/scm-providers', { headers: this.authHeaders() });
      if (!listRes.ok()) return null;
      const existing = ((await unwrap(listRes)) as { id: string; name: string }[] | null) ?? [];
      const found = existing.find((p) => p.name === E2E_PROVIDER_NAME);
      return found ? found.id : null;
    };
    const reused = await reuseExisting();
    if (reused) {
      this.scmProviderId = reused;
      return this.scmProviderId;
    }
    const rtRes = await this.request.get('/api/settings/runtime', { headers: this.authHeaders() });
    if (!rtRes.ok()) throw new Error(`ensureScmProvider: runtime settings HTTP ${rtRes.status()}`);
    const settings = (await unwrap(rtRes)) as { scm_providers?: { value: string; default_provider?: boolean }[] };
    const code = settings.scm_providers?.find((p) => p.default_provider)?.value
      ?? settings.scm_providers?.[0]?.value;
    if (!code) throw new Error('ensureScmProvider: no scm_providers configured in runtime settings');
    const res = await this.request.post('/api/settings/scm-providers', {
      headers: this.authHeaders(),
      data: { name: E2E_PROVIDER_NAME, scm_provider: code, api_base_url: E2E_PROVIDER_API_BASE },
    });
    if (res.ok()) {
      this.scmProviderId = ((await unwrap(res)) as { id: string }).id;
      return this.scmProviderId;
    }
    // TOCTOU: параллельный мир мог создать провайдера между list и create (409/conflict).
    // Ре-листаем и переиспользуем по имени, иначе падаем с исходной ошибкой.
    const afterRace = await reuseExisting();
    if (afterRace) {
      this.scmProviderId = afterRace;
      return this.scmProviderId;
    }
    throw new Error(`ensureScmProvider create failed: HTTP ${res.status()} ${await res.text()}`);
  }

  async withProject(
    { repo, branch = 'main', name, alias = 'main', repositories, teamId }: {
      repo?: string;
      branch?: string;
      name?: string;
      alias?: string;
      repositories?: ProjectRepository[];
      teamId?: string;
    } = {},
  ): Promise<this> {
    const scmProviderId = await this.ensureScmProvider();
    const repoList: ProjectRepository[] = repositories
      ?? [{ alias, repo_url: repo ?? this.makeRepo(), default_branch: branch }];
    const res = await this.request.post('/api/projects', {
      headers: this.authHeaders(),
      data: {
        name: name ?? `e2e-v2-${runTag()}`,
        description: 'e2e_v2 fixture project',
        team_id: teamId ?? this.teamId,
        scm_provider_id: scmProviderId,
        repositories: repoList,
      },
    });
    if (!res.ok()) throw new Error(`withProject failed: HTTP ${res.status()} ${await res.text()}`);
    const p = (await unwrap(res)) as ProjectSummary;
    this.projectId = p.id;
    this.teamId = p.team_id ?? this.teamId;
    return this;
  }

  async withSubagent(
    subagentId?: string,
    { scope = 'team', publish = false, agent = 'claude', teamCode = 'default', definitionContent = '---\n{}\n---\ne2e_v2 subagent body.', actorToken = this.adminToken }: {
      scope?: string;
      publish?: boolean;
      agent?: string;
      teamCode?: string;
      definitionContent?: string;
      actorToken?: string;
    } = {},
  ): Promise<this> {
    const id = subagentId ?? `e2e-v2-subagent-${runTag()}`;
    const res = await this.request.post(`/api/subagents/${id}/save`, {
      headers: this.authHeaders(actorToken, this.idempotent()),
      data: {
        name: 'e2e_v2 Subagent',
        description: 'e2e_v2 fixture subagent',
        subagent_id: id,
        coding_agent: agent,
        team_code: teamCode,
        platform_code: 'BACK',
        tags: [],
        scope,
        lifecycle_status: 'active',
        forked_from: null,
        forked_by: null,
        source_ref: null,
        source_path: null,
        definition_content: definitionContent,
        publish,
        release: false,
        base_version: null,
        resource_version: 0,
      },
    });
    if (!res.ok()) throw new Error(`withSubagent(${id}) failed: HTTP ${res.status()} ${await res.text()}`);
    return this;
  }

  async querySubagents({
    codingAgent,
    search,
    status,
    lifecycleStatus = 'active',
  }: { codingAgent?: string; search?: string; status?: string; lifecycleStatus?: string } = {}): Promise<SubagentCatalogItem[]> {
    const params = new URLSearchParams({ limit: '50', lifecycleStatus });
    if (codingAgent) params.set('codingAgent', codingAgent);
    if (search) params.set('search', search);
    if (status) params.set('status', status);
    const res = await this.request.get(`/api/subagents/query?${params.toString()}`, { headers: this.authHeaders() });
    if (!res.ok()) throw new Error(`querySubagents failed: HTTP ${res.status()} ${await res.text()}`);
    const data = await unwrap(res);
    if (Array.isArray(data)) return data as SubagentCatalogItem[];
    return ((data as { items?: SubagentCatalogItem[] } | null)?.items) ?? [];
  }

  async withSkill(
    skillId?: string,
    { scope = 'team', publish = false, agent = 'claude', teamCode = 'default', skillKind = 'code', skillMarkdown = '---\nname: e2e_v2 Skill\ndescription: e2e_v2 fixture skill\n---\ne2e_v2 skill body.', actorToken = this.adminToken }: {
      scope?: string;
      publish?: boolean;
      agent?: string;
      teamCode?: string;
      skillKind?: string;
      skillMarkdown?: string;
      actorToken?: string;
    } = {},
  ): Promise<this> {
    const id = skillId ?? `e2e-v2-skill-${runTag()}`;
    const res = await this.request.post(`/api/skills/${id}/save`, {
      headers: this.authHeaders(actorToken, this.idempotent()),
      data: {
        name: 'e2e_v2 Skill',
        description: 'e2e_v2 fixture skill',
        skill_id: id,
        coding_agent: agent,
        team_code: teamCode,
        scope,
        platform_code: 'FRONT',
        tags: [],
        skill_kind: skillKind,
        lifecycle_status: 'active',
        files: [
          {
            path: 'SKILL.md',
            text_content: skillMarkdown,
            is_executable: false,
          },
        ],
        publish,
        release: false,
        resource_version: 0,
      },
    });
    if (!res.ok()) throw new Error(`withSkill(${id}) failed: HTTP ${res.status()} ${await res.text()}`);
    return this;
  }

  async querySkills({
    codingAgent,
    search,
    status,
    lifecycleStatus = 'active',
  }: { codingAgent?: string; search?: string; status?: string; lifecycleStatus?: string } = {}): Promise<SkillCatalogItem[]> {
    const params = new URLSearchParams({ limit: '50', lifecycleStatus });
    if (codingAgent) params.set('codingAgent', codingAgent);
    if (search) params.set('search', search);
    if (status) params.set('status', status);
    const res = await this.request.get(`/api/skills/query?${params.toString()}`, { headers: this.authHeaders() });
    if (!res.ok()) throw new Error(`querySkills failed: HTTP ${res.status()} ${await res.text()}`);
    const data = await unwrap(res);
    if (Array.isArray(data)) return data as SkillCatalogItem[];
    return ((data as { items?: SkillCatalogItem[] } | null)?.items) ?? [];
  }

  async importFlow(name: 'smoke' | string = 'smoke'): Promise<this> {
    return this.saveFlow(name, false);
  }

  /**
   * Публикует flow (привилегированный admin + team-scope → directPublishFlow,
   * без стадии approval). Внешний запуск (/api/external/v1/runs/launch, source
   * run_console) требует именно опубликованный flow; debug-запуск из UI работает
   * и с черновиком. Каноническое имя берём из ответа — при публикации версия может смениться.
   *
   * Берём актуальный resource_version черновика (оптимистичная блокировка):
   * на долгоживущем стенде smoke-flow уже сохранён другими сценариями, и его
   * rv > 0 — жёсткое значение 0 даёт 409 «resource_version mismatch for draft».
   */
  async publishFlow(name: 'smoke' | string = 'smoke'): Promise<this> {
    const path = resolve(FLOWS_DIR, `${name}.yaml`);
    const yaml = readFileSync(path, 'utf8');
    const { id, canonical } = flowMeta(yaml);
    if (!id) throw new Error(`publishFlow(${name}): no 'id:' in ${path}`);
    const getRes = await this.request.get(`/api/flows/${id}`, { headers: this.authHeaders() });
    const fetched = getRes.ok()
      ? ((await unwrap(getRes)) as { status?: string; canonical_name?: string; resource_version?: number })
      : null;
    if (fetched?.status === 'published') {
      this.flowCanonicalName = fetched.canonical_name ?? canonical;
      return this;
    }
    const res = await this.request.post(`/api/flows/${id}/save`, {
      headers: this.authHeaders(this.adminToken, this.idempotent()),
      data: {
        flow_id: id,
        coding_agent: 'claude',
        team_code: null,
        platform_code: 'BACK',
        tags: [],
        flow_kind: null,
        risk_level: null,
        scope: 'team',
        lifecycle_status: 'active',
        forked_from: null,
        forked_by: null,
        source_ref: null,
        source_path: null,
        flow_yaml: yaml,
        publish: true,
        release: false,
        base_version: null,
        resource_version: fetched?.resource_version ?? 0,
      },
    });
    if (!res.ok()) throw new Error(`publishFlow(${name}) failed: HTTP ${res.status()} ${await res.text()}`);
    const data = (await unwrap(res)) as { canonical_name?: string } | null;
    this.flowCanonicalName = data?.canonical_name ?? canonical;
    return this;
  }

  private async saveFlow(name: string, publish: boolean): Promise<this> {
    const path = resolve(FLOWS_DIR, `${name}.yaml`);
    const fixtureYaml = readFileSync(path, 'utf8');
    const fixture = flowMeta(fixtureYaml);
    if (!fixture.id) throw new Error(`saveFlow(${name}): no 'id:' in ${path}`);
    // Каждый импорт независим: параллельные тесты не создают/меняют один draft.
    const id = `${fixture.id}-${runTag()}`;
    const canonical = `${id}@${fixture.canonical!.split('@')[1]}`;
    const yaml = fixtureYaml
      .replace(/^id:.*$/m, `id: ${id}`)
      .replace(/^canonical_name:.*$/m, `canonical_name: ${canonical}`);
    const res = await this.request.post(`/api/flows/${id}/save`, {
      headers: this.authHeaders(this.adminToken, this.idempotent()),
      data: {
        flow_id: id,
        coding_agent: 'claude',
        team_code: null,
        platform_code: 'BACK',
        tags: [],
        flow_kind: null,
        risk_level: null,
        scope: 'team',
        lifecycle_status: 'active',
        forked_from: null,
        forked_by: null,
        source_ref: null,
        source_path: null,
        flow_yaml: yaml,
        publish,
        release: false,
        base_version: null,
        resource_version: 0,
      },
    });
    if (!res.ok()) {
      throw new Error(`saveFlow(${name}) failed: HTTP ${res.status()} ${await res.text()}`);
    }
    const data = (await unwrap(res)) as { canonical_name?: string } | null;
    this.flowCanonicalName = data?.canonical_name ?? canonical;
    return this;
  }

  async launchRun({
    flow = this.flowCanonicalName ?? undefined,
    featureRequest = 'e2e_v2 run',
    debugMode = true,
    publishMode = 'local',
    repositoryAliases,
    flowRepositoryAlias,
    externalGateBindings,
    env,
  }: {
    flow?: string;
    featureRequest?: string;
    debugMode?: boolean;
    publishMode?: 'local' | 'branch';
    repositoryAliases?: string[];
    flowRepositoryAlias?: string;
    /** Явный выбор адаптеров внешних гейтов: node_id → adapter_id (late binding). */
    externalGateBindings?: Record<string, string>;
    env?: Record<string, unknown>;
  } = {}): Promise<this> {
    if (!this.projectId) throw new Error('launchRun: call withProject() first');
    if (!flow) throw new Error('launchRun: no flow (call importFlow() or pass flow=)');
    const res = await this.request.post(`/api/projects/${this.projectId}/runs`, {
      headers: this.authHeaders(this.adminToken, this.idempotent()),
      data: {
        flow_canonical_name: flow,
        feature_request: featureRequest,
        publish_mode: publishMode,
        ai_session_mode: 'isolated_attempt_sessions',
        debug_mode: debugMode,
        ...(repositoryAliases ? { repository_aliases: repositoryAliases } : {}),
        ...(flowRepositoryAlias ? { flow_repository_alias: flowRepositoryAlias } : {}),
        ...(externalGateBindings ? { external_gate_bindings: externalGateBindings } : {}),
        ...(env ? { env } : {}),
      },
    });
    if (!res.ok()) throw new Error(`launchRun failed: HTTP ${res.status()} ${await res.text()}`);
    this.runId = ((await unwrap(res)) as { run_id: string }).run_id;
    return this;
  }

  async getRun(): Promise<Run> {
    return (await unwrap(await this.request.get(`/api/runs/${this.runId}`, { headers: this.authHeaders() }))) as Run;
  }
  async currentGateId(): Promise<string> {
    const run = await this.getRun();
    const gateId = run?.current_gate?.gate_id;
    if (!gateId) throw new Error(`no current_gate on run ${this.runId} (status=${run?.status})`);
    return gateId;
  }

  async waitForGate(kind: string | GatePredicate, timeoutMs = 30000): Promise<string> {
    const deadline = Date.now() + timeoutMs;
    const predicate: GatePredicate =
      typeof kind === 'function' ? (kind as GatePredicate) : (g) => g?.gate_kind === kind;
    for (;;) {
      const run = await this.getRun();
      if (run?.status === 'failed' || run?.status === 'error') {
        throw new Error(`run ${this.runId} reached ${run.status}: ${JSON.stringify(run?.error_message)}`);
      }
      if (predicate(run?.current_gate)) return run?.current_gate?.gate_id ?? '';
      if (Date.now() > deadline) {
        throw new Error(`waitForGate(${String(kind)}) timed out; last status=${run?.status}`);
      }
      await sleep(500);
    }
  }
  waitForFirstGate(timeoutMs = 30000): Promise<string> {
    return this.waitForGate((g) => !!g, timeoutMs);
  }

  async launchSmokeRun(): Promise<string> {
    await this.withProject();
    await this.importFlow('smoke');
    await this.launchRun();
    return this.waitForFirstGate();
  }
  async waitForStatus(status: string, timeoutMs = 30000): Promise<Run> {
    const deadline = Date.now() + timeoutMs;
    for (;;) {
      const run = await this.getRun();
      if (run?.status === status) return run;
      if (run?.status === 'failed' || run?.status === 'error') {
        throw new Error(`run ${this.runId} reached ${run.status} while waiting for ${status}: ${JSON.stringify(run?.error_message)}`);
      }
      if (Date.now() > deadline) {
        throw new Error(`waitForStatus(${status}) timed out; last status=${run?.status}`);
      }
      await sleep(500);
    }
  }

  async submitHumanInput({ summary = 'e2e_v2 summary', risk = 'low' }: { summary?: string; risk?: string } = {}): Promise<this> {
    const gate = (await this.getRun()).current_gate;
    if (!gate) throw new Error('submitHumanInput: no current_gate');
    const gateId = gate.gate_id;
    const expectedGateVersion = gate.resource_version ?? 0;
    const questionnaire = {
      kind: 'human-form',
      title: 'Release readiness questionnaire',
      fields: [
        { id: 'summary', type: 'textarea', label: 'Change summary', required: true, value: summary },
        { id: 'risk', type: 'radio', label: 'Risk level', required: true, options: ['low', 'medium', 'high'], value: risk },
        { id: 'areas', type: 'checkbox', label: 'Affected areas', options: ['backend', 'frontend', 'docs'], value: [] },
        { id: 'reviewer', type: 'text', label: 'Reviewer', value: '' },
      ],
    };
    const contentBase64 = Buffer.from(JSON.stringify(questionnaire), 'utf8').toString('base64');
    const res = await this.request.post(`/api/gates/${gateId}/submit-input`, {
      headers: this.authHeaders(this.adminToken, this.idempotent()),
      data: {
        expected_gate_version: expectedGateVersion,
        artifacts: [
          { artifact_key: 'questionnaire', path: 'input/questionnaire.json', scope: 'run', content_base64: contentBase64 },
        ],
        comment: 'e2e_v2 submit-input',
      },
    });
    if (!res.ok()) throw new Error(`submitHumanInput failed: HTTP ${res.status()} ${await res.text()}`);
    return this;
  }

  async advanceToApprovalGate({ summary, risk }: { summary?: string; risk?: string } = {}): Promise<this> {
    await this.submitHumanInput({ summary, risk });
    await this.waitForGate('human_approval');
    return this;
  }

  async requestRework({
    instruction,
    comment = '',
    keepChanges = true,
    sessionPolicy = 'new_session',
    actorToken = this.adminToken,
  }: {
    instruction: string;
    comment?: string;
    keepChanges?: boolean;
    sessionPolicy?: string;
    actorToken?: string;
  }): Promise<this> {
    const gate = (await this.getRun()).current_gate;
    if (!gate) throw new Error('requestRework: no current_gate');
    let discussionVersion: string | undefined;
    if (gate.gate_kind === 'human_approval') {
      const discussion = await this.request.get(`/api/runtime/gates/${gate.gate_id}/review-comments`, {
        headers: { ...this.authHeaders(actorToken), 'X-Include-Discussion-Version': 'true' },
      });
      if (!discussion.ok()) throw new Error(`read rework discussion failed: HTTP ${discussion.status()} ${await discussion.text()}`);
      const snapshot = await unwrap(discussion) as { discussion_version?: string };
      discussionVersion = snapshot.discussion_version;
      if (!discussionVersion) throw new Error('requestRework: no discussion_version on the current Gate');
    }
    const res = await this.request.post(`/api/gates/${gate.gate_id}/request-rework`, {
      // как и approve, request-rework требует канонический UUID-ключ идемпотентности
      headers: this.authHeaders(actorToken, this.idempotent()),
      data: {
        expected_gate_version: gate.resource_version ?? 0,
        comment,
        instruction,
        keep_changes: keepChanges,
        session_policy: sessionPolicy,
        reviewed_artifact_version_ids: [],
        ...(discussionVersion ? {
          expected_discussion_version: discussionVersion,
          manual_instruction: instruction,
          selected_message_ids: [],
        } : {}),
      },
    });
    if (!res.ok()) throw new Error(`requestRework failed: HTTP ${res.status()} ${await res.text()}`);
    return this;
  }

  async approve(comment = 'LGTM', actorToken = this.adminToken): Promise<this> {
    const gate = (await this.getRun()).current_gate;
    if (!gate) throw new Error('approve: no current_gate');
    const res = await this.request.post(`/api/gates/${gate.gate_id}/approve`, {
      // master (PR #22) требует канонический UUID-ключ идемпотентности на approve
      headers: this.authHeaders(actorToken, this.idempotent()),
      data: {
        expected_gate_version: gate.resource_version ?? 0,
        comment,
        reviewed_artifact_version_ids: [],
      },
    });
    if (!res.ok()) throw new Error(`approve failed: HTTP ${res.status()} ${await res.text()}`);
    return this;
  }

  async gatesInbox(token: string = this.adminToken): Promise<GateInboxItem[]> {
    const res = await this.request.get('/api/gates/inbox', { headers: this.authHeaders(token) });
    if (!res.ok()) throw new Error(`gatesInbox failed: HTTP ${res.status()} ${await res.text()}`);
    const data = (await unwrap(res)) as GateInboxItem[] | { items?: GateInboxItem[] };
    return Array.isArray(data) ? data : (data?.items ?? []);
  }

  async listUsers(): Promise<UserSummary[]> {
    const res = await this.request.get('/api/admin/users', { headers: this.authHeaders() });
    if (!res.ok()) throw new Error(`listUsers failed: HTTP ${res.status()} ${await res.text()}`);
    return ((await unwrap(res)) as UserSummary[]) ?? [];
  }
  async listTeams(): Promise<TeamSummary[]> {
    const res = await this.request.get('/api/admin/teams', { headers: this.authHeaders() });
    if (!res.ok()) throw new Error(`listTeams failed: HTTP ${res.status()} ${await res.text()}`);
    return ((await unwrap(res)) as TeamSummary[]) ?? [];
  }
  async listProjects(): Promise<ProjectSummary[]> {
    const res = await this.request.get('/api/projects', { headers: this.authHeaders() });
    if (!res.ok()) throw new Error(`listProjects failed: HTTP ${res.status()} ${await res.text()}`);
    return ((await unwrap(res)) as ProjectSummary[]) ?? [];
  }

  async listArtifacts(): Promise<Artifact[]> {
    const res = await this.request.get(`/api/runs/${this.runId}/artifacts`, { headers: this.authHeaders() });
    if (!res.ok()) throw new Error(`listArtifacts failed: HTTP ${res.status()} ${await res.text()}`);
    return ((await unwrap(res)) as Artifact[]) ?? [];
  }

  async artifactContent(artifactVersionId: string): Promise<string> {
    const res = await this.request.get(`/api/runs/${this.runId}/artifacts/${artifactVersionId}/content`, { headers: this.authHeaders() });
    if (!res.ok()) throw new Error(`artifactContent failed: HTTP ${res.status()} ${await res.text()}`);
    return ((await unwrap(res)) as { content?: string }).content ?? '';
  }

  async listAudit(): Promise<{ event_type?: string; payload?: unknown }[]> {
    const res = await this.request.get(`/api/runs/${this.runId}/audit`, { headers: this.authHeaders() });
    if (!res.ok()) throw new Error(`listAudit failed: HTTP ${res.status()} ${await res.text()}`);
    return ((await unwrap(res)) as { event_type?: string; payload?: unknown }[]) ?? [];
  }

  async runChanges(): Promise<RunChanges> {
    const res = await this.request.get(`/api/runs/${this.runId}/changes`, { headers: this.authHeaders() });
    if (!res.ok()) throw new Error(`runChanges failed: HTTP ${res.status()} ${await res.text()}`);
    return (await unwrap(res)) as RunChanges;
  }

  async runFile(path: string): Promise<RunFile> {
    const res = await this.request.get(`/api/runs/${this.runId}/file`, {
      params: { path },
      headers: this.authHeaders(),
    });
    if (!res.ok()) throw new Error(`runFile failed: HTTP ${res.status()} ${await res.text()}`);
    return (await unwrap(res)) as RunFile;
  }

  async saveRunFile(path: string, content: string, baseHash: string): Promise<string> {
    const res = await this.request.put(`/api/runs/${this.runId}/file`, {
      params: { path },
      headers: this.authHeaders(),
      data: { content, base_hash: baseHash },
    });
    if (!res.ok()) throw new Error(`saveRunFile failed: HTTP ${res.status()} ${await res.text()}`);
    return ((await unwrap(res)) as { hash?: string }).hash ?? '';
  }

  async cancelRun(): Promise<Run> {
    const res = await this.request.post(`/api/runs/${this.runId}/cancel`, { headers: this.authHeaders() });
    if (!res.ok()) throw new Error(`cancelRun failed: HTTP ${res.status()} ${await res.text()}`);
    return (await unwrap(res)) as Run;
  }

  async runRepositories(): Promise<RunRepository[]> {
    const run = await this.getRun();
    return run.repositories ?? [];
  }

  async getProject(id: string | null = this.projectId): Promise<ProjectSummary> {
    if (!id) throw new Error('getProject: no projectId');
    const res = await this.request.get(`/api/projects/${id}`, { headers: this.authHeaders() });
    if (!res.ok()) throw new Error(`getProject failed: HTTP ${res.status()} ${await res.text()}`);
    return (await unwrap(res)) as ProjectSummary;
  }

  async getProjectRules(id: string | null = this.projectId): Promise<ProjectRules> {
    if (!id) throw new Error('getProjectRules: no projectId');
    const res = await this.request.get(`/api/projects/${id}/rules`, { headers: this.authHeaders() });
    if (!res.ok()) throw new Error(`getProjectRules failed: HTTP ${res.status()} ${await res.text()}`);
    return (await unwrap(res)) as ProjectRules;
  }

  async patchProjectRepositories(repositories: ProjectRepository[]): Promise<ProjectSummary> {
    if (!this.projectId) throw new Error('patchProjectRepositories: no projectId');
    const current = await this.getProject();
    const res = await this.request.patch(`/api/projects/${this.projectId}`, {
      headers: this.authHeaders(),
      data: { repositories, resource_version: current.resource_version ?? 0 },
    });
    if (!res.ok()) throw new Error(`patchProjectRepositories failed: HTTP ${res.status()} ${await res.text()}`);
    return (await unwrap(res)) as ProjectSummary;
  }

  async createApiKey({ name, projectIds, actorUserId }: {
    name: string;
    projectIds: string[];
    actorUserId?: string;
  }): Promise<ApiKeyCreate> {
    const res = await this.request.post('/api/settings/api-keys', {
      headers: this.authHeaders(),
      data: {
        name,
        expires_at: '2099-01-01T00:00:00Z',
        allowed_project_ids: projectIds,
        key_type: actorUserId ? 'USER' : 'SYSTEM',
        actor_user_id: actorUserId,
      },
    });
    if (!res.ok()) throw new Error(`createApiKey failed: HTTP ${res.status()} ${await res.text()}`);
    return (await unwrap(res)) as ApiKeyCreate;
  }

  async continueTakeover(comment = 'e2e takeover continue'): Promise<this> {
    const gate = (await this.getRun()).current_gate;
    if (!gate) throw new Error('continueTakeover: no current_gate');
    const res = await this.request.post(`/api/gates/${gate.gate_id}/takeover/continue`, {
      headers: this.authHeaders(),
      data: {
        expected_gate_version: gate.resource_version ?? 0,
        comment,
        allow_unchanged_takeover: true,
      },
    });
    if (!res.ok()) throw new Error(`continueTakeover failed: HTTP ${res.status()} ${await res.text()}`);
    return this;
  }

  makeRepo(): string {
    return fixtureRepoUrl(execFileSync('bash', [MAKE_REPO_SCRIPT], { encoding: 'utf8' }).trim());
  }

  async userStorageStatePath(username: string): Promise<string> {
    const token = await this.userToken(username);
    const dir = resolve(__dirname, '../.auth');
    mkdirSync(dir, { recursive: true });
    const path = resolve(dir, `${username}.json`);
    const baseURL = process.env.E2E_BASE_URL || 'http://127.0.0.1:4173';
    writeFileSync(
      path,
      JSON.stringify({
        cookies: [],
        origins: [{ origin: baseURL, localStorage: [{ name: 'authToken', value: token }] }],
      }),
    );
    return path;
  }
}
