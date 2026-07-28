// Доменные типы для e2e_v2 — контракты API-ответов, которые реально читают тесты.
// Включены только поля, используемые в World/тестах; прочие поля разрешены через index-signature,
// чтобы не ломаться при расширении API. Форма сверена с fixtures/api-world.ts.

export type RunStatus =
  | 'running'
  | 'awaiting_input'
  | 'human_approval'
  | 'awaiting_approval'
  | 'completed'
  | 'failed'
  | 'error'
  | 'human_takeover'
  | (string & {}); // открыто: backend может добавить новый статус

export type GateKind = 'human_input' | 'human_approval' | (string & {});

export interface Gate {
  gate_id: string;
  gate_kind: GateKind;
  status?: string;
  node_id?: string;
  resource_version?: number;
  payload?: unknown;
  [k: string]: unknown;
}

export interface RunRepository {
  alias: string;
  repo_url?: string;
  target_branch?: string;
  work_branch?: string;
  base_head_sha?: string | null;
  [k: string]: unknown;
}

export interface Run {
  run_id?: string;
  status: RunStatus;
  current_gate?: Gate | null;
  error_message?: string | null;
  repositories?: RunRepository[];
  [k: string]: unknown;
}

export interface Artifact {
  artifact_key: string;
  node_id?: string;
  kind?: string;
  artifact_version_id?: string;
  path?: string;
  version_no?: number;
  [k: string]: unknown;
}

export interface ProjectRepository {
  id?: string;
  alias: string;
  repo_url?: string;
  default_branch?: string;
  [k: string]: unknown;
}

export interface SubagentCatalogItem {
  subagent_id: string;
  status: string;
  [k: string]: unknown;
}

export interface SkillCatalogItem {
  skill_id: string;
  status: string;
  [k: string]: unknown;
}

export interface ProjectSummary {
  id: string;
  name: string;
  team_id?: string;
  repositories?: ProjectRepository[];
  resource_version?: number;
  [k: string]: unknown;
}

export interface ProjectRules {
  id?: string;
  project_type?: string;
  repositories?: ProjectRepository[];
  [k: string]: unknown;
}

export interface TeamSummary {
  id: string;
  name: string;
  status?: string;
  [k: string]: unknown;
}

export interface UserSummary {
  username: string;
  team_role?: string | null;
  global_role?: string | null;
  [k: string]: unknown;
}

export interface GateInboxItem {
  gate_id: string;
  run_id: string;
  gate_kind: GateKind;
  [k: string]: unknown;
}

//gate predicate: gate => boolean (для waitForGate)
export type GatePredicate = (gate: Gate | null | undefined) => boolean;
