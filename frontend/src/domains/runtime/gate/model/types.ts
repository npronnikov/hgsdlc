/**
 * Контракты данных кластера gate. Перенос неявного JS-контракта
 * frontend/src/components/run/gate/* в явные TS-типы. Только данные, без React/сети.
 */

import type { ExecutionContextEntry } from '@domains/runtime/lib';

/** Range редактора Monaco (для rework-запросов по выделению). */
export interface EditorRange {
  startLineNumber: number;
  startColumn: number;
  endLineNumber: number;
  endColumn: number;
}

/** Артефакт в контексте согласования или в наборе редактируемых входов гейта. */
export interface GateArtifact {
  artifact_key: string;
  source_node_id?: string;
  path: string;
  workspace_path?: string;
  scope?: string;
  required?: boolean;
  content?: string;
  [k: string]: unknown;
}

/** Запись об изменённом файле (git change / artifact / run-scope). */
export interface GateChange {
  path: string;
  workspace_path?: string;
  status?: string;
  added?: number;
  removed?: number;
  is_binary?: boolean;
  is_run_scope?: boolean;
  is_artifact?: boolean;
  artifact_key?: string;
  size_bytes?: number;
  checksum?: string;
  [k: string]: unknown;
}

/** Сводка по git-изменениям. */
export interface GateChangesSummary {
  files_changed?: number;
  added_lines?: number;
  removed_lines?: number;
  status_label?: string;
  [k: string]: unknown;
}

/** Ответ /gates/{id}/changes (полный). */
export interface GateChangesResponse {
  git_changes?: GateChange[];
  run_scope_changes?: GateChange[];
  git_summary?: GateChangesSummary;
  review_base_head_sha?: string;
  review_head_sha?: string;
  focus_file_path?: string;
  status_label?: string;
  truncated?: boolean;
  [k: string]: unknown;
}

/** Payload гейта (свободная структура). */
export interface GatePayload {
  human_input_artifacts?: GateArtifact[];
  execution_context_artifacts?: GateArtifact[];
  rework_keep_changes?: boolean;
  rework_discard_available?: boolean;
  rework_discard_unavailable_reason?: string;
  user_instructions?: string;
  takeover_mode?: string;
  takeover_branch?: string;
  takeover_base_head_sha?: string;
  [k: string]: unknown;
}

/** Сам гейт. */
export interface Gate {
  gate_id: string;
  gate_kind?: string;
  status?: string;
  latest_command_id?: string | null;
  resource_version?: number | string;
  node_id?: string;
  node_execution_id?: string;
  opened_at?: string;
  assignee_role?: string;
  payload?: GatePayload;
  [k: string]: unknown;
}

export interface GateClarification {
  gate_id: string;
  gate_kind: 'ai_clarification';
  gate_version: number;
  status: string;
  run_id: string;
  node_id: string;
  node_execution_id: string;
  turn_no: number;
  assignee_role?: string | null;
  form: unknown;
  form_version: string | number;
  can_answer: boolean;
  answered_by?: string | null;
  answered_at?: string | null;
  workspace_cleared: boolean;
  continuation_queued: boolean;
}

export interface AnswerClarificationRequest {
  expected_gate_version: number;
  request_id: string;
  answers: Record<string, unknown>;
}

export interface AnswerClarificationReceipt {
  gate_id: string;
  decision_id: string;
  run_status: string;
}

/** Run, в котором находится гейт. */
export interface GateRun {
  run_id?: string;
  id?: string;
  status?: string;
  current_node_id?: string;
  current_gate?: Gate;
  ai_session_mode?: string | null;
  flow_snapshot?: {
    nodes?: Array<{
      id: string;
      produced_artifacts?: GateArtifact[];
      producedArtifacts?: GateArtifact[];
      execution_context?: ExecutionContextEntry[];
      executionContext?: ExecutionContextEntry[];
      [k: string]: unknown;
    }>;
    [k: string]: unknown;
  };
  [k: string]: unknown;
}

/** Опция списка моделей (chat/models). */
export interface ChatModelOption {
  model_id?: string;
  modelId?: string;
  value?: string;
  name?: string;
  label?: string;
  description?: string;
  [k: string]: unknown;
}

/** Опция списка сессий (chat/models). */
export interface ChatSessionOption {
  session_id?: string;
  sessionId?: string;
  value?: string;
  label?: string;
  node_id?: string;
  nodeId?: string;
  attempt_no?: number;
  attemptNo?: number;
  [k: string]: unknown;
}

/** Запись буфера правок (path → edited content), поднимается из workbench. */
export type EditBufferEntry = Record<string, string>;

/** Takeover-конфигурация drawer'а (start/continue). */
export type TakeoverPanelConfigKind = 'start' | 'continueApprove' | 'continueReturn';
export type TakeoverContinuePanelConfigKind = Exclude<TakeoverPanelConfigKind, 'start'>;
export type TakeoverSubmitAction = 'takeover-start' | 'takeover-continue';

interface TakeoverPanelConfigBase {
  drawerTitle: string;
  kicker: string;
  title: string;
  description?: string | null;
  submitText: string;
  submitAction: TakeoverSubmitAction;
}

export type TakeoverPanelConfig =
  | (TakeoverPanelConfigBase & {
      mode: 'start';
      followUp?: null;
      submitAction: 'takeover-start';
      showExpectedRemoteHeadSha: false;
    })
  | (TakeoverPanelConfigBase & {
      mode: 'continue';
      completionMode: 'approve_and_continue';
      followUp?: null;
      outcomeColor: 'success';
      outcomeLabel: 'gate.flowWillContinue';
      submitAction: 'takeover-continue';
      showExpectedRemoteHeadSha: true;
    })
  | (TakeoverPanelConfigBase & {
      mode: 'continue';
      completionMode: 'return_to_gate';
      followUp: { text: string; tone: 'warning' };
      outcomeColor: 'warning';
      outcomeLabel: 'gate.gateRemainsOpen';
      submitAction: 'takeover-continue';
      showExpectedRemoteHeadSha: true;
    });

/** Local file/selection request for the separate human_input contract only. */
export interface ReworkRequest {
  id: string;
  path: string;
  scope: 'file' | 'selection' | string;
  instruction: string;
  selectedText: string;
  range: EditorRange | null;
  createdAt: number;
}

/** Контекст правого клика по редактору (для rework-меню). */
export interface GateContextMenuContext {
  selectedText?: string;
  range?: EditorRange | null;
  path?: string;
  x?: number;
  y?: number;
}

/** Takeover-review SHAs. */
export interface TakeoverReview {
  baseHeadSha: string;
  headSha: string;
}

/** Draft модалки добавления rework-запроса. */
export interface RequestDraft {
  scope: 'file' | 'selection';
  path: string;
  selectedText: string;
  range: EditorRange | null;
  instruction: string;
}

/** Панель action-drawer. */
export type ActionPanelKind = 'approve' | 'rework' | null;

/** Режим takeover-drawer. */
export type TakeoverPanelMode = 'start' | 'continue' | null;

/** Режим начала takeover. */
export type TakeoverStartMode = 'local' | 'ide';

/** Результат завершения takeover. */
export type TakeoverCompletionMode = 'approve_and_continue' | 'return_to_gate';

/** Параметры завершения takeover. */
export interface ContinueTakeoverOptions {
  allowUnchangedTakeover?: boolean;
  completionMode: TakeoverCompletionMode;
}

/** Результат команды запуска takeover. */
export type StartTakeoverResult =
  | { status: 'started'; mode: TakeoverStartMode }
  | { status: 'failed' };

/** Состояние submitting (какая мутация в полёте). */
export type SubmittingKind =
  | 'start-review'
  | 'review-decision'
  | 'approve'
  | 'rework'
  | 'submit'
  | 'takeover-start'
  | 'takeover-continue'
  | null;

/** Actor-specific read projection for one input gate. */
export interface InputGatePermissions {
  gate_id: string;
  run_id: string;
  gate_kind: 'human_input';
  phase: string;
  gate_version: number | string;
  permissions: { can_view_code: boolean; can_submit: boolean; can_rework: boolean; can_comment?: boolean };
}
