/**
 * Типы формы запуска прогона. Порт 1:1 из frontend/src/pages/RunLaunch.jsx (916 строк),
 * разложенного по доменной архитектуре frontend (ui/hooks/api/model).
 *
 * Контракт формы сохранён дословно: имена полей (project_id, flow_id, repository_aliases,
 * feature_request, publish_mode, gate_mode, ai_session_mode, env, ...) — это ключи
 * antd Form, ходящие в body POST /runs; их нельзя переименовывать.
 *
 * R5: model — чистый слой, НЕ импортирует api. Поэтому PipelineFlow/PipelineProject
 * объявлены здесь как структурные мини-типы (structural typing TypeScript разрешает
 * такое сужение — конкретные api-импорты из @domains/project/pipeline/api совместимы
 * по форме с этими объявлениями).
 */

// Launch-словарь (branch-оверрайды, alias-маппинг, опции селектов) каноничен в
// runtime/lib/launchTypes — общий для run-launch и schedule; здесь реэкспорт.
import type { UploadFile } from 'antd';
import type {
  RepositoryAliasMapping,
  RepositoryBranchOverrides,
} from '@domains/runtime/lib';

export type {
  FlowOption,
  NamedOption,
  RepositoryAliasMapping,
  RepositoryBranchOverrides,
} from '@domains/runtime/lib';

/** Окружение запуска: { ENV_KEY: 'value' }. Локальный тип — используется только внутри
 *  этого файла (RunLaunchFormValues.env); наружу не экспортируется. */
type RunLaunchEnvMap = Record<string, string>;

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

/** Снимок flow, извлекаемый из flow_yaml для предпросмотра графа. Локальный тип —
 *  используется только внутри этого файла (ParsedFlowYaml.snapshot, LaunchConfig.flowSnapshot);
 *  наружу не экспортируется. */
interface FlowSnapshotLite {
  env_fields?: import('@shared/lib/envVariables').EnvField[];
  groups?: import('../../lib/types').FlowGroup[];
  start_node_id: string;
  multirepository: boolean;
  nodes: unknown[];
}

/** Распарсенный flow_yaml с rawNodes для построения env-vars. */
export interface ParsedFlowYaml {
  snapshot: FlowSnapshotLite | null;
  rawNodes: Record<string, unknown>[];
}

/** Состояние launch-конфига после выбора flow. error=true — fetchFlowDetails упал
 *  (flow=null), префилл применяет flow-независимые поля по этому флагу. */
export interface LaunchConfig {
  /** Контекст завершённой загрузки: старый конфиг не означает готовность новой формы. */
  projectId?: string | null;
  flowId?: string;
  loading: boolean;
  flow: PipelineFlowLite | null;
  multirepository?: boolean;
  skills: string[];
  subagents: string[];
  flowSnapshot: FlowSnapshotLite | null;
  error?: boolean;
}

/** Значения формы RunLaunch (имена полей = ключи в POST /runs). */
export interface RunLaunchFormValues {
  project_id?: string;
  flow_id?: string;
  repository_aliases?: string[];
  flow_repository_alias?: string;
  repository_branch_overrides?: RepositoryBranchOverrides;
  feature_request?: string;
  publish_mode?: string;
  gate_mode?: string;
  ai_session_mode?: string;
  work_branch?: string;
  env?: RunLaunchEnvMap;
  run_model?: string;
  external_gate_bindings?: Record<string, string>;
  user_files?: UploadFile[];
  prev_user_files?: string[];
}

export interface CodingAgentModel {
  model_id: string;
  name?: string | null;
  description?: string | null;
}

export interface UnavailableModelNode {
  node_id: string;
  configured_model: string;
  effective_model: string;
}

export interface ModelCatalogConfirmation {
  schema_version: 1;
  profile_key: string;
  catalog_revision: number;
}

export interface RunModelPreflightResponse {
  available_models: CodingAgentModel[];
  selected_model: string;
  defaulted_node_ids: string[];
  unavailable_model_nodes: UnavailableModelNode[];
  catalog?: ModelCatalogConfirmation;
}

export interface McpRefIssue {
  node_id: string;
  mcp_ref: string;
  code: 'MCP_REF_NOT_FOUND' | 'MCP_REF_DISABLED';
}

/** Ответ GET /runs/{runId}/launch-params — сохранённые параметры запуска прогона. */
export interface RunLaunchParams {
  run_id: string;
  project_id: string;
  flow_canonical_name: string;
  flow_id: string;
  feature_request: string;
  ai_session_mode: string | null;
  publish_mode: string | null;
  gate_mode: string | null;
  run_model: string | null;
  external_gate_bindings?: Record<string, string>;
  debug_mode: boolean;
  env: Record<string, string>;
  outbound_hooks: string[];
  repository_aliases: string[];
  flow_repository_alias: string | null;
  repository_branch_overrides: RepositoryBranchOverrides;
  repository_alias_mapping: RepositoryAliasMapping | null;
  user_files?: string[];
}
