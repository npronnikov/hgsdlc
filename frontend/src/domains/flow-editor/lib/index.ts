/**
 * Витрина lib-слоя домена flow-editor. Реэкспортирует чистые функции/типы,
 * используемые как внутри домена, так и снаружи.
 */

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
  DEFAULT_REWORK,
  DEFAULT_AI_ROUTING_TYPE,
  buildEdges,
  annotateNodeHandleRouteTypes,
  addParallelEdgeMetadata,
  addLoopBackEdgeMetadata,
  toNodeData,
  relayoutEditorNodes,
  parseFlowYaml,
  parseFlowYamlWithMeta,
  findFlowYamlNodeIdAtOffset,
} from './flowSerializer';

export {
  EXECUTION_CONTEXT_TYPES,
  AI_DYNAMIC_RESERVED_HANDLERS,
  RESERVED_REPOSITORY_ALIASES,
  validateFlow,
} from './flowValidator';

export { buildFlowLayout } from './flowLayout';

export {
  extractFlowRepositoryAliases,
  buildRepositoryAliasMapping,
  buildRepositoryMappingState,
  type RepositoryMappingState,
} from './flowRepositoryAliases';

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
