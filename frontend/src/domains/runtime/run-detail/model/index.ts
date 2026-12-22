/**
 * Витрина model-слоя домена runtime/run-detail.
 */

export type {
  AnyRecord,
  NodeModelLike,
  NodeExecutionLike,
  RunRepositoryLike,
  RunPrStateLike,
  RunLike,
  ExecutionContextRow,
  LoadedSkill,
  ParsedSkillRef,
  ProducedArtifactRow,
  AuditEvent,
  AuditQueryResponse,
  NodeArtifact,
  AiExecutionDetails,
  NormalizedStepSummary,
  NodeDetailPanelProps,
  AuditTabProps,
  NodeExecDurationProps,
  RunCodeEditorProps,
  HumanGatePanelProps,
} from './types';

export {
  DIRECT_PUSH_ERROR_HINTS,
  PUBLISH_ERROR_HINTS,
  STATUS_COLORS,
  READONLY_MONACO_VIEWER_OPTIONS,
  shortSha,
  formatDateTime,
  formatElapsedDuration,
  formatRunElapsed,
  parseCanonicalSkillRef,
  normalizeStepSummary,
  normalizeScope,
  normalizePath,
  pathMatchesDeclaration,
  buildProducedArtifactRows,
  makeErroredSkill,
} from './runDetailUtils';
export { publication } from './publication';
