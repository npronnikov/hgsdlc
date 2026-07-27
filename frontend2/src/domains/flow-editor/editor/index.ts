/**
 * Витрина editor-слоя домена flow-editor.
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
