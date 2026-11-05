/**
 * Типы для расписаний. Порт 1:1 из frontend/src/pages/Schedule.jsx (1103 строки).
 *
 * Расписание (Schedule) — cron-конфигурация периодического запуска flow.
 * В PATCH/POST используется тот же body-контракт, что и в /runs (port from Schedule.jsx:427).
 *
 * R5: model — чистый слой, НЕ импортирует api. Launch-словарь (branch-оверрайды,
 * alias-маппинг, опции селектов) каноничен в runtime/lib/launchTypes (общий для
 * run-launch и schedule) и берётся оттуда type-only; локальны только cron-типы
 * (SchedulePayload/ScheduleRecord/ScheduleEnvMap).
 */

import type { RepositoryAliasMapping, RepositoryBranchOverrides } from '@domains/runtime/lib';

export type {
  RepositoryAliasMapping,
  RepositoryBranchOverrides,
  NamedOption,
  FlowOption,
} from '@domains/runtime/lib';

/** Окружение запуска (buildEnvObject возвращает Record<string, unknown>).
 *  Локальный тип — используется только внутри этого файла (SchedulePayload.env);
 *  наружу не экспортируется. */
type ScheduleEnvMap = Record<string, unknown>;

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
  env?: ScheduleEnvMap;
  debug_mode?: boolean;
  cron_expr?: string;
  timezone?: string;
  overlap_strategy?: string;
  repository_aliases?: string[];
  repository_alias_mapping?: RepositoryAliasMapping;
  flow_repository_alias?: string;
  repository_branch_overrides?: RepositoryBranchOverrides;
  external_gate_bindings?: Record<string, string>;
  [key: string]: unknown;
}

/** Исход ручного trigger (O01): created — run закоммичен (не завершён), failed — с safe-причиной. */
export type ScheduleTriggerResult =
  | { status: 'created'; run_id?: string | null }
  | { status: 'failed'; error?: { code?: string; message?: string; violations?: unknown; errors?: unknown } };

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
  last_launch_error_code?: string | null;
  /** Safe-проекция диагностики последней попытки (O01); null — ошибок не было. */
  last_launch_error?: { code?: string; message?: string; violations?: unknown; errors?: unknown } | null;
  /** Достоверный исход ручного trigger (O01): присутствует только в ответе trigger. */
  trigger_result?: ScheduleTriggerResult;
  external_gate_bindings?: Record<string, string>;
  next_fire_at?: string | null;
  repository_aliases?: string[];
  repository_alias_mapping?: RepositoryAliasMapping;
  repository_branch_overrides?: RepositoryBranchOverrides;
  flow_repository_alias?: string;
  target_branch?: string;
  feature_request?: string;
  publish_mode?: string;
  work_branch?: string;
  debug_mode?: boolean;
  env_json?: string;
  queue_one_pending?: boolean;
  [key: string]: unknown;
}
