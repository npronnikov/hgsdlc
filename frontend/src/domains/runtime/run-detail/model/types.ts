/**
 * Типы домена runtime/run-detail. Сюда вынесены контракты, которыми обмениваются
 * слои model / api / hooks / ui кластера. Внешние домены подключают их только через
 * витрину `@domains/runtime/run-detail`.
 *
 * Источник: frontend/src/components/run/NodeDetailPanel.jsx (типы ослаблены намеренно,
 * т.к. run/node-execution приходят с бэка как разворачиваемая модель — подробнее в
 * комментариях к конкретному типу).
 */

/* eslint-disable @typescript-eslint/no-explicit-any */

/**
 * Универсальный «развёрнутый» объект run-модели. Бэкенд (runs/executions/artifacts)
 * присылает полупроизвольную структуру (payloads/audit events/etc), поэтому на границе
 * домена тип намеренно ослаблен. Компоненты, которым нужно конкретное поле, читают
 * его из AnyRecord напрямую.
 */
export type AnyRecord = Record<string, any>;

export interface NodeModelLike {
  id?: string;
  data?: AnyRecord;
  instruction?: string;
  executionContext?: AnyRecord[];
  producedArtifacts?: AnyRecord[];
  skillRefs?: string[];
  subagentRefs?: string[];
  nodeKind?: string;
  model?: string;
}

export interface NodeExecutionLike {
  current_line?: boolean;
  node_execution_id?: string;
  node_id?: string;
  started_at?: string;
  finished_at?: string;
  status?: string;
  attempt_no?: number;
  error_code?: string;
  error_message?: string;
  effective_model?: string;
  requested_model?: string;
  token_usage?: AnyRecord;
  step_summary_json?: unknown;
  node_kind?: string;
}

export interface RunRepositoryLike {
  alias?: string;
  repo_url?: string | null;
  target_branch?: string | null;
  work_branch?: string | null;
  publish_status?: string | null;
  publish_commit_sha?: string | null;
  push_status?: string | null;
  pr_status?: string | null;
  pr_url?: string | null;
  pr_number?: number | null;
}

/** Строка GET /runs/<id>/pr-states — живое состояние PR репозитория рана из SCM. */
export interface RunPrStateLike {
  alias?: string;
  pr_url?: string | null;
  pr_number?: number | null;
  merged?: boolean | null;
  closed?: boolean | null;
  merge_commit_sha?: string | null;
  unavailable?: boolean;
}

export interface RunLike {
  run_id?: string;
  worker_id?: string | null;
  workspace_root?: string | null;
  status?: string;
  feature_request?: string;
  feature_request_preview?: boolean;
  project_id?: string;
  started_at?: string;
  finished_at?: string;
  /** Момент зачистки воркспейса рана (retention/low-space): ретрай узлов после этого недоступен. */
  cleared_at?: string | null;
  publish_status?: string | null;
  publish_mode?: string | null;
  publish_error_step?: string | null;
  /** Серверный признак возможности сохранить текущее Git-дерево упавшего запуска. */
  failure_snapshot_available?: boolean | null;
  error_code?: string | null;
  error_message?: string | null;
  current_node_id?: string;
  flow_canonical_name?: string;
  target_branch?: string;
  work_branch?: string;
  acp_process_status?: string;
  acp_process_command?: string;
  acp_process_pid?: string | number;
  repositories?: RunRepositoryLike[];
  flow_snapshot?: { nodes?: Array<Record<string, unknown>>; start_node_id?: string } | null;
  current_gate?: { status?: string; can_open?: boolean; waiting_roles?: string[]; event_payload_pending?: boolean; gate_id?: string; gate_kind?: string; node_id?: string; payload?: AnyRecord } | null;
  retryable_node_error_codes?: unknown[];
  [key: string]: unknown;
}

/** Строка execution context после нормализации в useNodeDetail. */
export interface ExecutionContextRow {
  key: string;
  index: number;
  type: string;
  path: unknown;
  scope: unknown;
  sourceNodeId: unknown;
  required: unknown;
  transferMode: unknown;
  raw: AnyRecord;
}

/** Запись о скилле, привязанном к AI-ноду (загружается лениво по skill-ref). */
export interface LoadedSkill {
  ref: string;
  path: string | null;
  textContent: string;
  error: string;
}

/** Распарсенный canonical skill ref формата `<skillId>@<version>`. */
export interface ParsedSkillRef {
  ref: string;
  skillId: string;
  version: string;
}

/** Запись о produced-artifact после матчинга с реальным артефактом node. */
export interface ProducedArtifactRow {
  key: string;
  index: number;
  path: string;
  scope: string;
  required: boolean;
  modifiable: boolean;
  artifact: AnyRecord | null;
}

/** Audit-event (с бэка /runs/<id>/audit/query). */
export interface AuditEvent {
  event_id: string;
  sequence_no?: number;
  event_type?: string;
  event_time?: string;
  actor_id?: string;
  actor_type?: string;
  node_execution_id?: string;
  gate_id?: string;
  payload?: AnyRecord;
  [key: string]: unknown;
}

/** Audit query ответ. */
export interface AuditQueryResponse {
  events?: AuditEvent[];
  next_cursor?: string | null;
  has_more?: boolean;
}

/** Запись node-artifact (с бэка /runs/<id>/artifacts). */
export interface NodeArtifact {
  node_id?: string;
  artifact_key?: string;
  artifact_version_id?: string;
  version_no?: number;
  size_bytes?: number | null;
  path?: string;
  scope?: string;
  [key: string]: unknown;
}

/** Результат рендера AI-execution details: rendered prompt + skill refs. */
export interface AiExecutionDetails {
  renderedPrompt: string;
  skillRefs: string[];
  subagentRefs: string[];
}

/** Нормализованный step-summary (для таба Summary). */
export interface NormalizedStepSummary {
  content: string;
  language: string;
  invalidJson: boolean;
  isEmpty: boolean;
}

/** Props NodeDetailPanel. */
export interface NodeDetailPanelProps {
  canOperate?: boolean;
  onReadError?: (error: unknown) => void;
  nodeModel?: NodeModelLike | null;
  nodeExecution?: NodeExecutionLike | null;
  runId?: string | null;
  run?: RunLike | null;
  nodeExecutions?: NodeExecutionLike[];
  activeTabKey?: string | null;
  panelVisible?: boolean;
  canRecover?: boolean;
  canRetryPublish?: boolean;
  onTabChange?: ((key: string) => void) | null;
  /** Debug не показывает публикацию в виджете информации о run. */
  showPublicationTab?: boolean;
  onRunUpdated?: () => void | Promise<void>;
}

/** Props AuditTab. */
export interface AuditTabProps {
  runId?: string | null;
  nodeExecutions?: NodeExecutionLike[];
  preFilterNodeExecutionId?: string | null;
  hideNodeExecutionFilter?: boolean;
  autoRefresh?: boolean;
  enabled?: boolean;
  refreshIntervalMs?: number;
}

/** Props NodeExecDuration. */
export interface NodeExecDurationProps {
  exec?: NodeExecutionLike | null;
}

/** Props RunCodeEditor. */
export interface RunCodeEditorProps {
  runId?: string | null;
  runStatus?: string | null;
  takeoverMode?: string | null;
  /** Только в консоли запусков редактор разделён между двумя режимами и проверяет владельца Gate. */
  runConsole?: { active: boolean; gateId?: string | null };
}

/** Props HumanGatePanel (1:1 переэкспорт gate/GatePanel). */
export type HumanGatePanelProps = import('@domains/runtime/gate').GatePanelProps;
