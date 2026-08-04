/**
 * Типы для расписаний. Порт 1:1 из frontend/src/pages/Schedule.jsx (1103 строки).
 *
 * Расписание (Schedule) — cron-конфигурация периодического запуска flow.
 * В PATCH/POST используется тот же body-контракт, что и в /runs (port from Schedule.jsx:427).
 *
 * R5: model — чистый слой, НЕ импортирует api. Поэтому PipelineFlow/PipelineProject
 * объявлены как структурные мини-типы (совместимы по форме с @domains/project/pipeline/api).
 */

/** Окружение запуска (buildEnvObject возвращает Record<string, unknown>).
 *  Локальный тип — используется только внутри этого файла (SchedulePayload.env);
 *  наружу не экспортируется. */
type ScheduleEnvMap = Record<string, unknown>;

/** Бранч-оверрайды вида { [alias]: 'branch' }. */
export type RepositoryBranchOverrides = Record<string, string>;

/** Маппинг flow-alias → project-alias. */
export type RepositoryAliasMapping = Record<string, string>;

/** Минимальная запись проекта (полная приходит из /projects). */
export interface PipelineProjectLite {
  id: string;
  name?: string;
  status?: string;
  scm_provider_id?: string;
  repo_url?: string;
  default_branch?: string;
  repositories?: { alias?: string; repo_url?: string; default_branch?: string }[];
  [key: string]: unknown;
}

/** Минимальная запись flow (полная приходит из /flows[/:id]). */
export interface PipelineFlowLite {
  flow_id: string;
  canonical_name?: string;
  title?: string;
  coding_agent?: string | null;
  status?: string;
  lifecycle_status?: string;
  flow_yaml?: string;
  multirepository?: boolean;
  [key: string]: unknown;
}

/** Body создания/обновления расписания (POST/PATCH /run-schedules[/:id]). */
export interface SchedulePayload {
  project_id?: string;
  target_branch?: string;
  flow_canonical_name?: string;
  feature_request?: string;
  ai_session_mode?: string;
  publish_mode?: string;
  gate_mode?: string;
  work_branch?: string;
  pr_commit_strategy?: string;
  env?: ScheduleEnvMap;
  debug_mode?: boolean;
  cron_expr?: string;
  timezone?: string;
  overlap_strategy?: string;
  repository_aliases?: string[];
  repository_alias_mapping?: RepositoryAliasMapping;
  flow_repository_alias?: string;
  repository_branch_overrides?: RepositoryBranchOverrides;
  [key: string]: unknown;
}

/** Запись расписания из GET /run-schedules. */
export interface ScheduleRecord {
  id: string;
  project_id: string;
  flow_canonical_name: string;
  cron_expr: string;
  timezone?: string;
  overlap_strategy?: string;
  gate_mode?: string;
  status?: string;
  last_run_id?: string | null;
  last_run_status?: string | null;
  next_fire_at?: string | null;
  repository_aliases?: string[];
  repository_alias_mapping?: RepositoryAliasMapping;
  repository_branch_overrides?: RepositoryBranchOverrides;
  flow_repository_alias?: string;
  target_branch?: string;
  feature_request?: string;
  publish_mode?: string;
  work_branch?: string;
  pr_commit_strategy?: string;
  debug_mode?: boolean;
  env_json?: string;
  queue_one_pending?: boolean;
  [key: string]: unknown;
}

/** Опция селекта проекта/flow. */
export interface NamedOption {
  value: string;
  label: string;
}

/** Опция flow с canonical_name. */
export interface FlowOption extends NamedOption {
  canonicalName: string;
}
