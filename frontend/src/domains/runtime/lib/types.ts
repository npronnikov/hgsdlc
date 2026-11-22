/**
 * Типы flow-инфраструктуры домена runtime (бывший домен flow-editor).
 * Единый источник для FlowNode/FlowEdge/FlowModel и т.д.
 *
 * Ручной TS-порт JS-структур v1 (frontend/src/components/flow/*, utils/flow*).
 * Большинство объектов хранится как «широкие» типы с индекс-сигнатурой, потому что
 * runtime-данные приходят из YAML и Monaco без строгих гарантий; валидация живёт в
 * flowValidator, а не в типах.
 */

import type { Node, Edge } from 'reactflow';

import type {
  FeedbackSide,
  LayoutEdgeKind,
  RoutedEdgeGeometry,
  RoutingKind,
  TransitionMetadata,
} from './workflow-layout/types';

/** Типы kind'ов flow-ноды (source: NODE_KIND_META keys). */
export type FlowNodeKind =
  | 'ai'
  | 'command'
  | 'human_input'
  | 'human_approval'
  | 'terminal'
  | (string & {});

/** Routing type AI-ноды: static (по on_success) или dynamic (по route из step-summary). */
export type AiRoutingType = 'static' | 'dynamic';

/** Session policy для on_rework / custom handler. Локальный тип — используется только
 *  внутри этого файла (CustomHandler.sessionPolicy); наружу не экспортируется. */
type SessionPolicy = 'new_session' | 'resume_previous_session' | '';

/** Run-status, отображаемый на ноде в LiveGraph. Локальный тип — используется только
 *  внутри этого файла (FlowNodeData.runStatus); наружу не экспортируется. */
type NodeRunStatus = 'running' | 'waiting_gate' | 'succeeded' | 'failed' | string;

/** Direction для связи (TB = вертикальный, LR = горизонтальный). */
export type EdgeDirection = 'TB' | 'LR';

export type FlowHandleRouteType = 'main' | 'rework' | 'outcome' | 'custom';

export type FlowHandleRouteTypes = Partial<Record<
  'mainSource'
  | 'mainTarget'
  | 'reworkSource'
  | 'reworkTarget'
  | 'loopSource'
  | 'loopTarget',
  FlowHandleRouteType
>>;

/** Запись execution_context ноды (source: parseFlowYaml / buildFlowYaml). */
export interface ExecutionContextEntry {
  type?: string;
  required?: boolean | null;
  scope?: string;
  transfer_mode?: string;
  node_id?: string;
  path?: string;
  modifiable?: boolean;
  [key: string]: unknown;
}

/** Запись produced_artifacts / expected_mutations. */
export interface ArtifactEntry {
  scope?: string;
  path?: string;
  required?: boolean | null;
  modifiable?: boolean;
  node_id?: string;
  [key: string]: unknown;
}

/** on_rework handler. sessionPolicy —宽松ная строка; валидация в flowValidator. */
export interface ReworkHandler {
  transition: string;
  maxLoopCount: number | null;
  keepChanges: boolean | null;
  sessionPolicy: string;
}

/** AI retry_policy. */
export interface RetryPolicy {
  attempts: number;
  onErrors: string[];
}

/** Custom on_* handler для AI dynamic routing. */
export interface CustomHandler {
  name: string;
  transition: string;
  maxLoopCount: number | null;
  sessionPolicy: SessionPolicy;
  keepChanges?: boolean | null;
}

/**
 * data flow-ноды в редакторе. Содержит user-editable поля + отображаемые бейджи
 * (isStart/isTerminal/runStatus/edgeDirection). Широкий тип — поля опциональны,
 * потому что разные kind'ы используют разные подмножества.
 */
export interface FlowNodeData {
  id?: string;
  title?: string;
  description?: string;
  groupId?: string;
  suppressRunPulse?: boolean;
  groupView?: {
    id: string;
    collapsed: boolean;
    onToggle?: () => void;
  };
  nodeKind?: FlowNodeKind;
  type?: FlowNodeKind;
  typeLabel?: string;
  variant?: string;
  instruction?: string;
  model?: string | null;
  executionContext?: ExecutionContextEntry[];
  producedArtifacts?: ArtifactEntry[];
  expectedMutations?: ArtifactEntry[];
  skillRefs?: string[];
  subagentRefs?: string[];
  mcpRefs?: string[];
  clarification?: { enabled: boolean; assignee?: string };
  allowedRoles?: string[];
  assignee?: string;
  reviewers?: string[];
  responseSchema?: string;
  retryPolicy?: RetryPolicy | null;
  routingType?: AiRoutingType;
  customHandlers?: CustomHandler[];
  adapterType?: string;
  onSuccess?: string | null;
  onSuccessMaxLoopCount?: number | null;
  onFailure?: string | null;
  onSubmit?: string | null;
  onApprove?: string | null;
  onRework?: ReworkHandler;
  isStart?: boolean;
  isTerminal?: boolean;
  runStatus?: NodeRunStatus;
  errorCode?: string;
  validationErrorCount?: number;
  /**
   * Сырой YAML-узел (как распарсен), для passthrough при save: buildFlowYaml
   * эмитит редактируемые поля из data, а ключи, которыми UI не управляет
   * (command_spec, поля гейтов, будущие поля сервера), переносит отсюда без потерь.
   * У нод, созданных в редакторе, отсутствует.
   */
  rawNode?: Record<string, unknown>;
  edgeDirection?: EdgeDirection;
  workflowRank?: number;
  handleRouteTypes?: FlowHandleRouteTypes;
  connectionInProgress?: boolean;
  connectionTargetState?: 'available' | 'existing' | 'unavailable';
  connectionExistingRoutes?: string[];
  transitionMetadata?: Record<string, TransitionMetadata>;
  [key: string]: unknown;
}

/** ReactFlow Node с FlowNodeData. */
export type FlowGraphNode = Node<FlowNodeData>;

/** data flow-edge (source: buildEdges). Локальный тип — используется только внутри
 *  этого файла (FlowGraphEdge); наружу не экспортируется. */
export interface FlowEdgeData {
  existingConnectionTooltip?: string;
  label?: string;
  routeType?: string;
  parallelEdgeIndex?: number;
  parallelEdgeCount?: number;
  loopBackEdgeIndex?: number;
  loopBackEdgeCount?: number;
  edgeDirection?: EdgeDirection;
  isBackward?: boolean;
  semantic?: string;
  layoutKind?: LayoutEdgeKind;
  routingKind?: RoutingKind;
  classifiedRoutingKind?: RoutingKind;
  sourceRank?: number;
  targetRank?: number;
  geometry?: RoutedEdgeGeometry;
  feedbackSide?: FeedbackSide;
  feedbackLane?: number;
  [key: string]: unknown;
}

/** ReactFlow Edge с FlowEdgeData. */
export type FlowGraphEdge = Edge<FlowEdgeData>;

/** Модель редактируемого flow-метаданных (flowMeta в useFlowEditor). */
export interface FlowGroup {
  id: string;
  title: string;
}

export interface FlowMetadata {
  envFields?: import('@shared/lib/envVariables').EnvField[];
  groups?: FlowGroup[];
  flowId: string;
  title: string;
  description: string;
  startNodeId: string;
  failureNodeId: string;
  codingAgent: string;
  canonicalName?: string;
  teamCode: string;
  platformCode: string;
  tags: string[];
  flowKind: string;
  riskLevel: string;
  scope: string;
  forkedFrom: string;
  lifecycleStatus: string;
  publicationStatus: string;
  status?: string;
  failOnMissingDeclaredOutput: boolean;
  failOnMissingExpectedMutation: boolean;
  multirepository: boolean;
  responseSchema: string;
  [key: string]: unknown;
}

/** Опция селекта версии flow. */
export interface FlowVersionOption {
  label: string;
  value: string;
  status: string;
  scope?: string;
  flowId?: string;
  resourceVersion?: number;
}

/** Опция селекта (skills/subagents/nodeIds). */
export interface SelectOption<T = string> {
  value: T;
  label: string;
  disabled?: boolean;
}

/** Каталожный элемент (skill/subagent/MCP server) после маппинга из API. */
export interface CatalogItem {
  key: string;
  name: string;
  description: string;
  scope: string;
  codingAgent?: string;
  status: string;
  lifecycleStatus?: string;
  version: string;
  canonical: string;
  enabled?: boolean;
  transport?: string;
  [key: string]: unknown;
}

/** Элемент контекстного меню ReactFlow. */
export interface FlowContextMenu {
  x: number;
  y: number;
  type: 'pane' | 'node';
  nodeId?: string;
}

/** Отложенный коннект (pendingConnection). */
export interface PendingConnection {
  source: string;
  target: string;
}

/** Структурированная проблема валидации. nodeId отсутствует для ошибок уровня Flow. */
export interface ValidationIssue {
  message: string;
  nodeId?: string;
  fromServer?: boolean;
  yamlPosition?: { line: number; column: number };
  yamlSource?: string;
}

/** Flow snapshot как приходит с бэкенда (для LiveGraph). */
export interface FlowSnapshot {
  env_fields?: import('@shared/lib/envVariables').EnvField[];
  groups?: FlowGroup[];
  nodes?: Array<Record<string, unknown>>;
  start_node_id?: string;
  startNodeId?: string;
  [key: string]: unknown;
}
