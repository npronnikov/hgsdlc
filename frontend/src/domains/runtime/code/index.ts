/**
 * Витрина кластера runtime/code (верстак кода + dataSources). Перенос из
 * frontend/src/components/code/ (Шаг D плана миграции). Используется другими доменами
 * (@domains/runtime/human-gate и др.) исключительно через эту витрину.
 *
 * Фикс auth-bypass: loadRaw в обоих адаптерах теперь идёт через apiRequestBlob
 * (401 → UNAUTHORIZED_EVENT), а не через сырой fetch() с ручным Bearer.
 */
export { CodeChangesWorkbench, type CodeChangesWorkbenchProps } from './ui/CodeChangesWorkbench';
export { default as FileEditorPane, type FileEditorPaneProps } from './ui/FileEditorPane';
export { default as DiffViewer, type DiffViewerProps } from './ui/DiffViewer';
export { default as ChangedFilesList } from './ui/ChangedFilesList';
export { default as CodeFileTree } from './ui/CodeFileTree';
export { default as FilePreview, previewKindForPath, type PreviewKind } from './ui/FilePreview';
export { default as FormArtifactEditor } from './ui/FormArtifactEditor';

export { useCodeWorkbench } from './hooks/useCodeWorkbench';
export type {
  UseCodeWorkbenchArgs,
  UseCodeWorkbenchResult,
  WorkbenchSummary,
} from './hooks/useCodeWorkbench';

export {
  createRunCodeDataSource,
  createGateCodeDataSource,
  encodeBase64,
  normalizeFocusFilePath,
} from './api';
export type {
  CodeChange,
  CodeChangesData,
  CodeDecoration,
  CodeContextMenuContext,
  CodeRepositoryGroup,
  CodeTreeData,
  CodeTreeNode,
  CreateGateCodeDataSourceOptions,
  DataSourceAdapter,
  DiffResult,
  FileData,
  SaveFileResult,
  SubmitBufferParams,
} from './api';

export {
  changeStatusMeta,
  formatChangeStat,
  diffBaseLabel,
  sortTreeNodes,
  baseName,
  normalizePath,
  matchesEditablePath,
  matchesAnyEditablePath,
  type ChangeStatusMeta,
} from './model';

export type { CodeRevisionContext, CodeSelectionContext, CodeDiffContext, ArtifactContext, FileSelectionContext, FileRevisionContext, FileDiffContext } from './model/types';
export { matchesSelection, selectionPath, selectionLabel, sameFile } from './model/selectionContext';

export type { InlineCodeThread } from './ui/InlineCodeThreads';
export { useInlineCodeThreadNavigation } from './ui/InlineCodeThreadContent';

export { styleProperties } from './model/designReview';
export type { VisualChange, VisualProposal, StyleTokens, StyleProperty, VisualReviewAnchor, VisualReviewTarget, DesignReviewFocus } from './model/designReview';
export type { DesignReviewInteraction, DesignReviewMarker } from './ui/designReviewInteraction';
export { visualTargetPath } from './model/designReview';
