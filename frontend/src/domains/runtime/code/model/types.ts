/**
 * Контракты код-поверхности (верстак + dataSources). Перенос неявного JS-контракта
 * frontend/src/components/code/*.js(x) в явные TS-типы. Никакой сети/React — только данные.
 *
 * DataSourceAdapter — порт: абстракция, через которую CodeChangesWorkbench общается с
 * run- и gate-эндпоинтами. Конкретные адаптеры живут в runCodeDataSource.ts /
 * gateCodeDataSource.ts.
 */

/** Одна запись об изменённом файле (git change / artifact / run-scope). */
export interface CodeChange {
  /** Workspace-путь (с repo-префиксом, если репозиториев несколько). */
  path: string;
  /** Путь внутри репозитория (без alias-префикса). */
  repo_path?: string;
  repo_alias?: string;
  workspace_path?: string;
  status?: string;
  added?: number;
  removed?: number;
  is_binary?: boolean;
  is_artifact?: boolean;
  artifact_key?: string;
  is_run_scope?: boolean;
  produced?: boolean;
  size_bytes?: number;
  checksum?: string;
  [key: string]: unknown;
}

/** Группа изменений по репозиторию (мульти-репо workspace). */
export interface CodeRepositoryGroup {
  alias: string;
  changes: CodeChange[];
  files_changed?: number;
  added_lines?: number;
  removed_lines?: number;
}

/** Результат диффа по одному файлу. */
export interface CodeRevisionContext {
  contextType?: 'CODE';
  sourceKey?: string;
  repositoryAlias: string;
  filePath: string;
  baseSha: string;
  headSha: string;
}
export interface CodeSelectionContext extends CodeRevisionContext {
  diffSide: 'BASE' | 'HEAD';
  range: { startLineNumber: number; startColumn: number; endLineNumber: number; endColumn: number };
  selectedText: string;
}
export interface ArtifactContext {
  workspace_path: string;
  content_sha256: string;
  producer_node_id?: string | null;
  producer_node_execution_id?: string | null;
  producer_attempt_no?: number | null;
}
export interface ArtifactRevisionContext {
  contextType: 'RUN_ARTIFACT';
  artifactContext: ArtifactContext;
  sourceKey?: string;
  repositoryAlias?: never;
  filePath?: never;
  baseSha?: never;
  headSha?: never;
}
export type FileRevisionContext = CodeRevisionContext | ArtifactRevisionContext;
export type FileSelectionContext = CodeSelectionContext | (ArtifactRevisionContext & {
  /** Editor side only; never serialized as a Git side. */
  diffSide: 'BASE' | 'HEAD';
  range: CodeSelectionContext['range'];
  selectedText: string;
});
export type FileDiffContext = FileRevisionContext & {
  originalContent: string;
  modifiedContent: string;
  visibleSides: Array<'BASE' | 'HEAD'>;
};
/** Only the currently displayed content can authorize a jump. Commit HEAD can have uncommitted text. */
export interface CodeDiffContext extends CodeRevisionContext {
  originalContent: string;
  modifiedContent: string;
  visibleSides: Array<'BASE' | 'HEAD'>;
}
export interface CodeRevisionMetadata {
  artifact_context?: ArtifactContext | null;
  sourceKey?: string;
  repository_alias?: string | null;
  file_path?: string | null;
  base_sha?: string | null;
  head_sha?: string | null;
  is_working_tree?: boolean;
}
export interface DiffResult extends CodeRevisionMetadata {
  patch?: string;
  original_content?: string;
  modified_content?: string;
  is_binary?: boolean;
  too_large?: boolean;
  deleted?: boolean;
  language?: string;
  /** Распознан как human-form артефакт (FileEditorPane → FormArtifactEditor). */
  isForm?: boolean;
}

/** Результат загрузки файла (Source-режим). */
export interface FileData extends CodeRevisionMetadata {
  original_content?: string;
  content?: string;
  hash?: string;
  language?: string;
  is_binary?: boolean;
  too_large?: boolean;
  deleted?: boolean;
  isForm?: boolean;
  modified_content?: string;
  [key: string]: unknown;
}

/** Raw-байты файла (для бинарных превью). Локальный тип — используется только внутри
 *  этого файла (DataSourceAdapter.loadRaw); наружу не экспортируется. */
type RawResult = Blob;

/** Полный ответ loadChanges — то, что возвращает backend (после нормализации). */
export interface CodeChangesData {
  changes?: CodeChange[];
  repositories?: CodeRepositoryGroup[];
  run_changes?: CodeChange[];
  files_changed?: number;
  added?: number;
  removed?: number;
  diff_base?: string;
  truncated?: boolean;
  // gate-специфичные расширения контракта (потребляются HumanGatePanel):
  focusFilePath?: string;
  reviewBaseHeadSha?: string;
  reviewHeadSha?: string;
  statusLabel?: string;
  [key: string]: unknown;
}

/** Узел файлового дерева. */
export interface CodeTreeNode {
  kind: 'dir' | 'file';
  path: string;
  name: string;
  change_status?: string | null;
  produced?: boolean;
  children?: CodeTreeNode[];
  [key: string]: unknown;
}

/** Ответ loadTree. */
export interface CodeTreeData {
  nodes?: CodeTreeNode[];
  workspace_ready?: boolean;
  [key: string]: unknown;
}

/** Декорация строки в Monaco (glyph/line-маркер «Request Rework»). */
export interface CodeDecoration {
  startLineNumber?: number;
  message?: string;
  context?: FileSelectionContext;
}

/** Контекст правого клика по редактору (для rework-меню). */
export interface CodeContextMenuContext {
  selectedText?: string;
  range?: {
    startLineNumber: number;
    startColumn: number;
    endLineNumber: number;
    endColumn: number;
  } | null;
  x: number;
  y: number;
  path?: string;
  selectionContext?: FileSelectionContext;
}

/** Результат saveFile (run-адаптер). */
export interface SaveFileResult {
  hash?: string;
  [key: string]: unknown;
}

/** Параметр submitBuffer (gate-адаптер). Локальный тип — используется только внутри
 *  этого файла (SubmitBufferParams.edits); наружу не экспортируется. */
interface SubmitBufferEdit {
  artifactKey?: string;
  path: string;
  scope?: string;
  content: string;
}

export interface SubmitBufferParams {
  expectedGateVersion?: number | string;
  comment?: string | null;
  edits?: SubmitBufferEdit[];
}

/**
 * Порт (интерфейс) data-source адаптера. Поле `fullTree` и все методы, кроме
 * loadChanges/loadDiff/loadFile, опциональны — конкретные адаптеры реализуют разный
 * подмножество (run: saveFile+fullTree; gate: submitBuffer, без своего /raw).
 */
export interface DataSourceAdapter {
  /** Stable run/gate identity for retaining loaded changes across adapter recreation. */
  sourceKey?: string;
  fullTree: boolean;
  loadChanges(): Promise<CodeChangesData>;
  loadTree?(path?: string): Promise<CodeTreeData>;
  loadDiff(path: string): Promise<DiffResult>;
  loadFile(path: string): Promise<FileData>;
  loadRaw?(path: string): Promise<RawResult>;
  loadRegisteredArtifactPaths?(producer: ArtifactContext): Promise<readonly string[]>;
  saveFile?(path: string, payload: { content: string; baseHash: string | null }): Promise<SaveFileResult>;
  submitBuffer?(params: SubmitBufferParams): Promise<unknown>;
}
