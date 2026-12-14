/**
 * Витрина runtime/lib — чистые утилиты, общие React-хуки и UI-хелперы, шарящиеся
 * между страницами runtime (run-console, run-detail, schedule, run-launch, inbox,
 * flow-editor, flow-debug, flow-graph).
 * Машиная граница: эти функции НЕ делают apiRequest (единственное
 * исключение — runTransports: транспорты run-эндпоинтов, общие для фич
 * домена) и не зависят от @domains/runtime/* (кроме себя).
 *
 * Источники:
 *   - runConsoleFormat:       utils/runConsoleFormat.js
 *   - runConsoleUserRequest:  utils/runConsoleUserRequest.js  (реэкспорт shared)
 *   - notifiedGates:          utils/notifiedGates.js
 *   - flow-утилиты (types/flowSerializer/flowValidator/flowLayout/
 *     flowRepositoryAliases/flowExecutionContext/humanInputArtifacts/
 *     applyFlowDelta/infoPanelHeight/envVariables) — lib бывшего домена
 *     flow-editor, влитого в runtime.
 *
 * Прочие runtime-утилиты из v1 разложены по доменам потребителей (R7, см. карту):
 *   - codeReview                  → runtime/code/model/codeReview.ts
 *   - lastRunStorage              → shared/lib/lastRunStorage.ts
 *   - repositoryLaunch            → project/pipeline/api/repositoryLaunch.ts
 *   - scmProviderRepositoryMatch  → project/lib/scmProviderRepositoryMatch.ts
 *   - ACTIVE_RUN_STATUSES         → shared/lib/ACTIVE_RUN_STATUSES.ts
 */

export {
  formatDate,
  formatTokenCount,
  formatDuration,
  resolveRunType,
  formatRunIdLabel,
  resolveRunProjectName,
  resolveWorkflowConfigAgent,
  normalizeSearch,
  isSamePollPayload,
  nodeTimelineColor,
  formatNodeExecutionDuration,
} from './runConsoleFormat';

export {
  postRun, retryPublish, recoverRun, fetchPrStates,
  createFailureSnapshot,
  type CaptureFailureSnapshotResponse, type FailureSnapshotResult, type FailureSnapshotRepositoryResult,
} from './runTransports';

export { encodeBase64 } from './base64';

export {
  buildSubmitInputPayload,
  type SubmitInputEditDraft,
  type SubmitInputPayloadArgs,
} from './submitInputPayload';

export { formatRunConsoleUserRequest } from './runConsoleUserRequest';

export { displayUserName } from './userFiles';

export { hasRunStartFailure } from './runStartFailure';

export {
  NOTIFIED_GATES_STORAGE_KEY,
  MAX_NOTIFIED_GATES,
  readNotifiedGatesFromSession,
  writeNotifiedGatesToSession,
  hasGateBeenNotified,
  markGateNotified,
} from './notifiedGates';

export type {
  FlowNodeKind,
  AiRoutingType,
  EdgeDirection,
  ExecutionContextEntry,
  ArtifactEntry,
  ReworkHandler,
  RetryPolicy,
  CustomHandler,
  FlowNodeData,
  FlowGraphNode,
  FlowGraphEdge,
  FlowEdgeData,
  FlowMetadata,
  FlowVersionOption,
  SelectOption,
  CatalogItem,
  FlowContextMenu,
  PendingConnection,
  ValidationIssue,
  FlowSnapshot,
} from './types';

export {
  extractSemanticEdges,
  normalizeTransitionSemantic,
  calculateWorkflowRanks,
  selectRankForwardEdges,
  classifyWorkflowGraph,
  allocateReusableLane,
  laneHasConflict,
  calculateGraphBounds,
  expandBounds,
  getNodeBounds,
  pointsToSvgPath,
  routeIntersectsNodes,
  segmentIntersectsBounds,
  simplifyOrthogonalPoints,
  DEFAULT_ROUTING_CONFIG,
  routeFeedbackEdges,
  buildWorkflowLayoutSignature,
  buildWorkflowRoutingInputSignature,
  buildWorkflowRoutingSignature,
  routeWorkflowGraph,
  isWorkflowLayoutDebugEnabled,
  logWorkflowLayoutDebug,
} from './workflow-layout';

export type {
  FeedbackSide,
  ClassifiedWorkflowEdge,
  LayoutEdgeKind,
  Point,
  RoutedEdgeGeometry,
  RankedWorkflowGraph,
  RoutingKind,
  SemanticEdge,
  TransitionMetadata,
  TransitionSemantic,
  LaneReservation,
  RouteInterval,
  GraphBounds,
  NodeBounds,
  RoutingConfig,
  RoutedWorkflowGraph,
} from './workflow-layout';

export {
  DEFAULT_REWORK,
  DEFAULT_AI_ROUTING_TYPE,
  buildEdges,
  annotateNodeHandleRouteTypes,
  addParallelEdgeMetadata,
  addLoopBackEdgeMetadata,
  toNodeData,
  parseFlowYaml,
  parseFlowYamlWithMeta,
  findFlowYamlNodeIdAtOffset,
} from './flowSerializer';

export {
  EXECUTION_CONTEXT_TYPES,
  AI_DYNAMIC_RESERVED_HANDLERS,
  RESERVED_REPOSITORY_ALIASES,
  validateFlow,
  validateFlowIssues,
} from './flowValidator';

export { buildFlowGraphSeed } from './flowLayout';

export {
  buildFlowStructureSignature,
  buildFlowLayoutSignature,
  buildElkLayoutEdges,
  buildElkLayoutGraph,
  runFlowGraphElkLayout,
  finalizeFlowGraphLayout,
  layoutFlowGraphWithElk,
} from './flowElkLayout';

export {
  resolveNodeCollisions,
  type ResolveNodeCollisionsOptions,
} from './nodeCollisions';

export {
  extractFlowRepositoryAliases,
  buildRepositoryAliasMapping,
  buildRepositoryMappingState,
  mergeRepositoryAliasMappingForSelection,
  type RepositoryMappingState,
} from './flowRepositoryAliases';

export type {
  NamedOption,
  FlowOption,
  RepositoryAliasMapping,
  RepositoryBranchOverrides,
} from './launchTypes';

export { buildRepositoryBranchOverrides } from './repositoryBranchOverrides';

export {
  normalizeExecutionContextScope,
  shouldShowExecutionContextSourceNode,
  isExecutionContextSourceNodeRequired,
} from './flowExecutionContext';

export {
  normalizeNodeKind,
  normalizeArtifactScope,
  normalizeArtifactPath,
  artifactIdentityKey,
  buildPredecessorMap,
  buildHumanInputExecutionContextSyncContracts,
  buildHumanInputArtifactContracts,
  toDeclaredArtifactCountMap,
  toDeclaredArtifactKeySet,
  isManagedArtifactListEqual,
  isExecutionContextListEqual,
  syncHumanInputManagedOutputs,
  type ExecutionContextSyncContract,
  type HumanInputArtifactContract,
} from './humanInputArtifacts';

export {
  collectRequiredEnvVarsFromNodes,
  buildEnvObject,
} from './envVariables';

export {
  INFO_PANEL_DEFAULT_HEIGHT_RATIO,
  INFO_PANEL_MIN_HEIGHT_PX,
  GRAPH_PANEL_MIN_HEIGHT_PX,
  PANEL_RESIZER_HEIGHT_PX,
  readStoredInfoPanelHeight,
  storeInfoPanelHeight,
} from './infoPanelHeight';

export {
  CHANGED_FILES_VIEW_STORAGE_KEY,
  readChangedFilesView,
  storeChangedFilesView,
  type ChangedFilesView,
} from './changedFilesView';

export {
  useInfoPanelResize,
  type UseInfoPanelResizeArgs,
  type InfoPanelResizeController,
} from './useInfoPanelResize';

export { buildPanelsDropdownMenu, type PanelsDropdownMenuArgs } from './panelsDropdownMenu';

export { CenterCardShell, type CenterCardShellProps } from './CenterCardShell';
export { ExecutionTimelineEmptyState } from './ExecutionTimelineEmptyState';
export { CollapsiblePanel, type CollapsiblePanelProps } from './CollapsiblePanel';
