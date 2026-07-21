/**
 * Витрина model-слоя домена runtime/run-detail.
 */

export type {
  AnyRecord,
  NodeModelLike,
  NodeExecutionLike,
  RunRepositoryLike,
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
  LiveGraphProps,
  NodeExecDurationProps,
  RunCodeEditorProps,
  HumanGatePanelProps,
} from './types';

export {
  DIRECT_PUSH_ERROR_HINTS,
  STATUS_COLORS,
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
