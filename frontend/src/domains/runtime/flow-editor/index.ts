/**
 * Витрина фичи flow-editor домена runtime.
 */

export { FlowEditorPage } from './ui/FlowEditorPage';
export { useFlowEditor, type UseFlowEditorResult } from './hooks/useFlowEditor';
export {
  emptyFlow,
  type FlowModel,
  type VersionEntry,
  getLatestVersion,
  getMaxPublishedMajor,
  getMaxPublishedMinorForMajor,
  getDraftForMajor,
} from './model';

// flow-api для внешних потребителей (runtime/flow-debug и др.): витрина фичи —
// единственная легальная точка входа в api-слой flow-editor (05-decision.md §5.6).
export {
  loadFlow,
  fetchFlowVersion,
  fetchVersions,
  querySkills,
  querySubagents,
  saveFlow,
  buildDraftSaveBody,
  type FlowApiResponse,
  type FlowVersionApiEntry,
  type SaveFlowBody,
} from './api';
