import { useCallback, useEffect, useId, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { Alert, Button, Checkbox, Segmented, Space, Tag, Typography } from 'antd';
import { ApartmentOutlined, UnorderedListOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { usePermissionVisibility } from '@shared/rbac/PermissionVisibility';
import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { filePaneWidth } from '../model/paneWidths';
import ChangedFilesList from './ChangedFilesList';
import ChangedFilesTree from './ChangedFilesTree';
import CodeFileTree from './CodeFileTree';
import FileEditorPane from './FileEditorPane';
import type { InlineCodeThread } from './InlineCodeThreads';
import { useCodeWorkbench } from '../hooks/useCodeWorkbench';
import { readChangedFilesView, storeChangedFilesView, type ChangedFilesView } from '@domains/runtime/lib';
import { diffBaseLabel, matchesAnyEditablePath } from '../model/codeReview';
import type { CodeChange, CodeContextMenuContext, FileDiffContext, FileSelectionContext, CodeDecoration, DataSourceAdapter } from '../model/types';
import type { DesignReviewInteraction } from './designReviewInteraction';

const { Text } = Typography;

type Panel = 'editable' | 'changes' | 'run' | 'tree';
type DiffMode = 'side-by-side' | 'inline' | 'patch';
type EditMode = 'readonly' | 'direct-save' | 'buffered';
type EditPolicy = 'all' | 'editable-only' | 'none';
type DefaultPanel = 'changes' | 'tree' | 'run' | 'auto';

interface ModalLike {
  destroy: () => void;
}

function matchesCommentFile(change: CodeChange, context: FileSelectionContext, groupAlias = ''): boolean {
  if (context.contextType === 'RUN_ARTIFACT') return change.path === context.artifactContext.workspace_path || change.workspace_path === context.artifactContext.workspace_path;
  const alias = change.repo_alias || (typeof change.repository_alias === 'string' ? change.repository_alias : '') || groupAlias;
  if (alias && alias !== context.repositoryAlias) return false;
  const paths = [change.repo_path, change.file_path, change.path, change.workspace_path].filter((path): path is string => typeof path === 'string');
  const workspacePath = `${context.repositoryAlias}/${context.filePath}`;
  return paths.some(path => path === workspacePath || (!!alias && path === context.filePath));
}

type RepositoryGroupLite = { alias: string; changes: CodeChange[] };

function filterRepositoryGroups(
  repositoryGroups: RepositoryGroupLite[],
  listChanges: CodeChange[],
): RepositoryGroupLite[] {
  if (!Array.isArray(repositoryGroups) || repositoryGroups.length === 0) {
    return [];
  }
  const visiblePaths = new Set((listChanges || []).map((change) => change.path));
  return repositoryGroups
    .map((repository) => ({
      ...repository,
      changes: (repository.changes || []).filter((change) => visiblePaths.has(change.path)),
    }))
    .filter((repository) => repository.changes.length > 0);
}

export interface CodeChangesWorkbenchProps {
  dataSource: DataSourceAdapter;
  refreshKey?: number;
  backgroundRefreshEnabled?: boolean;
  showFullTree?: boolean;
  editMode?: EditMode;
  // gate capabilities (default: off — identical behavior to the Code tab):
  filterPaths?: string[] | null;
  actionPaths?: string[] | null;
  editablePaths?: string[] | null;
  editPolicy?: EditPolicy;
  editableTab?: boolean;
  runScopeTab?: boolean;
  /** Ordered workspace paths. An empty array means no referenced artifact resolved. */
  reviewArtifacts?: readonly { path: string; required: boolean }[];
  viewedTracking?: boolean;
  onViewedChange?: (paths: string[], total: number) => void;
  decorations?: CodeDecoration[];
  inlineThreads?: InlineCodeThread[];
  commentContexts?: FileSelectionContext[];
  contextMenu?: (ctx: CodeContextMenuContext) => void;
  contextMenuLabel?: string;
  fullFileContextMenuLabel?: string;
  onSourceReloadReady?: (reload: (() => Promise<void>) | null) => void;
  /** Expose the selected file's revert action in the enclosing gate toolbar. */
  onRevertReady?: (revert: (() => void) | null) => void;
  onVisibleDiffContext?: (context: FileDiffContext | null) => void;
  jumpTo?: FileSelectionContext | null;
  filesVisible?: boolean;
  filesOverlay?: boolean;
  onFileOpened?: (path: string) => void;
  forms?: boolean;
  onSelectPath?: (path: string) => void;
  /** Gate-owned drafts used to restore this surface after navigation. */
  initialBuffer?: Record<string, string>;
  onBufferChange?: (buffer: Record<string, string>) => void;
  focusPath?: string;
  resolveChangeOpenMode?: (args: { path: string; change?: CodeChange | null; panel?: Panel }) => 'file' | 'diff' | undefined;
  defaultPanel?: DefaultPanel;
  designReview?: DesignReviewInteraction;
  preferMarkdownPreview?: boolean;
}

/**
 * Shared "code changes" surface: a file panel (changed files or full tree) on the left
 * and a Monaco diff / file viewer (optionally editable) on the right. Parameterized by a
 * `dataSource` adapter so the same component can back the run code editor and (potentially)
 * the human gate review. `editMode` controls whether the file viewer is editable and shows
 * Save/Revert ('readonly' | 'direct-save' | 'buffered').
 *
 * Перенос frontend/src/components/code/CodeChangesWorkbench.jsx — 1:1. Контракт (className,
 * data-testid, структура DOM, тексты) сохранён дословно.
 */
export function CodeChangesWorkbench({
  dataSource,
  refreshKey = 0,
  backgroundRefreshEnabled = true,
  showFullTree = true,
  editMode = 'readonly',
  filterPaths = null,
  actionPaths = null,
  editablePaths = null,
  editPolicy = 'all',
  editableTab = false,
  runScopeTab = false,
  reviewArtifacts,
  viewedTracking = false,
  onViewedChange,
  decorations,
  inlineThreads,
  commentContexts,
  contextMenu,
  contextMenuLabel,
  fullFileContextMenuLabel,
  onVisibleDiffContext,
  onSourceReloadReady,
  onRevertReady,
  jumpTo,
  filesVisible = true,
  filesOverlay = false,
  onFileOpened,
  forms = false,
  onSelectPath,
  initialBuffer,
  onBufferChange,
  focusPath,
  resolveChangeOpenMode,
  defaultPanel = 'changes',
  designReview,
  preferMarkdownPreview = false,
}: CodeChangesWorkbenchProps): JSX.Element {
  const { t } = useTranslation();
  const headerId = useId();
  const visible = usePermissionVisibility();
  const canInteract = useRef(visible);
  canInteract.current = visible;
  const modal = usePermissionModal();
  const hasEditableTab =
    !!editableTab && Array.isArray(editablePaths) && editablePaths.length > 0;
  const [panel, setPanel] = useState<Panel>(() => {
    if (hasEditableTab) return 'editable';
    if (defaultPanel === 'run' && runScopeTab) return 'run';
    if (defaultPanel === 'tree' && showFullTree) return 'tree';
    return 'changes';
  });
  // Пользователь мог выбрать панель вручную — тогда авто-дефолт больше не навязываем.
  const userSelectedPanelRef = useRef(false);
  const handlePanelChange = useCallback((value: Panel) => {
    userSelectedPanelRef.current = true;
    setPanel(value);
  }, []);
  // editablePaths часто приходят async (после монтирования гейта). Ленивый useState-инициализатор
  // отрабатывает один раз и мог зафиксировать 'changes', пока набор был пуст. Как только Editable
  // становится доступен — делаем его дефолтом (если пользователь сам не переключился).
  useEffect(() => {
    if (hasEditableTab && !userSelectedPanelRef.current) {
      setPanel('editable');
    }
  }, [hasEditableTab]);
  const [commentsOnly, setCommentsOnly] = useState(false);
  const [allRunArtifacts, setAllRunArtifacts] = useState(false);
  // Вид панели изменённых файлов: «дерево» / «список» (дефолт «список»),
  // инициализация из localStorage и сохранение выбора при смене.
  const [changedView, setChangedView] = useState<ChangedFilesView>(() => readChangedFilesView());
  const handleChangedViewChange = useCallback((value: ChangedFilesView) => {
    setChangedView(value);
    storeChangedFilesView(value);
  }, []);
  const [diffMode, setDiffMode] = useState<DiffMode>('side-by-side');
  const surfaceRef = useRef<HTMLDivElement>(null);
  const [surfaceWidth, setSurfaceWidth] = useState(1440);
  useEffect(() => {
    const node = surfaceRef.current; if (!node) return;
    const update = () => { if (node.clientWidth > 0) setSurfaceWidth(node.clientWidth); };
    update(); const observer = new ResizeObserver(update); observer.observe(node); return () => observer.disconnect();
  }, []);
  const stackedFiles = commentContexts !== undefined && surfaceWidth < 640;
  const [leftWidth, setLeftWidth] = useState(320);
  const [viewedPaths, setViewedPaths] = useState<Set<string>>(() => new Set());

  const resolveOpenMode = useCallback(
    ({ path, change, panel: sourcePanel }: { path: string; change?: CodeChange | null; panel?: Panel }): 'file' | 'diff' => {
      if (typeof resolveChangeOpenMode === 'function') {
        const mode = resolveChangeOpenMode({ path, change, panel: sourcePanel });
        if (mode === 'file' || mode === 'diff') {
          return mode;
        }
      }
      return change ? 'diff' : 'file';
    },
    [resolveChangeOpenMode],
  );

  const wb = useCodeWorkbench({
    dataSource,
    refreshKey,
    backgroundRefreshEnabled,
    editMode,
    initialBuffer,
    focusPath: reviewArtifacts ? undefined : focusPath,
    resolveFocusOpenMode: ({ path, change }: { path: string; change?: CodeChange | null }) =>
      resolveOpenMode({ path, change, panel: hasEditableTab ? 'editable' : 'changes' }),
  });

  useEffect(() => {
    onSourceReloadReady?.(wb.reloadSource);
    return () => onSourceReloadReady?.(null);
  }, [onSourceReloadReady, wb.reloadSource]);

  // Гейтовая фильтрация: без filterPaths — все файлы (обратная совместимость вкладки Code).
  const visibleChanges = useMemo(() => {
    const changes = [...wb.changes];
    for (const thread of inlineThreads ?? []) {
      if (thread.context.contextType === 'RUN_ARTIFACT') continue;
      if (!thread.retainOnChange || changes.some(change => matchesCommentFile(change, thread.context))) continue;
      const { repositoryAlias, filePath } = thread.context;
      changes.push({ path: `${repositoryAlias}/${filePath}`, repo_alias: repositoryAlias, repo_path: filePath,
        status: 'present', added: 0, removed: 0 });
    }
    if (!Array.isArray(filterPaths) || filterPaths.length === 0) return changes;
    return changes.filter((c) => matchesAnyEditablePath(c.path, filterPaths));
  }, [wb.changes, filterPaths, inlineThreads]);

  // Файлы с несохранёнными правками в буфере — для точки-бейджа в списке изменений.
  const dirtyPaths = useMemo(() => new Set(Object.keys(wb.editedByPath || {})), [wb.editedByPath]);

  // Файлы, где гейт ждёт действия (editable-артефакты). Матчим суффикс-семантикой (как filterPaths)
  // против видимых изменений и передаём в список готовым Set точных путей для подсветки.
  const actionPathSet = useMemo(() => {
    if (!Array.isArray(actionPaths) || actionPaths.length === 0) return null;
    return new Set(
      visibleChanges.filter((c) => matchesAnyEditablePath(c.path, actionPaths)).map((c) => c.path),
    );
  }, [visibleChanges, actionPaths]);

  // Редактируем ли выбранный файл: политика задаётся явно, а editablePaths лишь предоставляет
  // список разрешённых путей для editable-only.
  const selectedEditable = useMemo(() => {
    if (editPolicy === 'none') {
      return false;
    }
    if (editPolicy === 'editable-only') {
      return (
        Array.isArray(editablePaths) &&
        !!wb.selectedPath &&
        matchesAnyEditablePath(wb.selectedPath, editablePaths)
      );
    }
    return true;
  }, [editPolicy, editablePaths, wb.selectedPath]);

  const selectedIsActionFile =
    editPolicy === 'editable-only'
      ? selectedEditable
      : !!actionPathSet && !!wb.selectedPath && actionPathSet.has(wb.selectedPath);

  const canRevert = visible && editMode === 'buffered' && selectedEditable && wb.isDirty && !wb.saving;
  const revert = wb.revert;
  useLayoutEffect(() => {
    onRevertReady?.(canRevert ? revert : null);
    return () => onRevertReady?.(null);
  }, [onRevertReady, canRevert, revert]);

  // viewed-tracking: помечаем выбранный (в скоупе видимых файлов) файл просмотренным.
  useEffect(() => {
    if (!viewedTracking || !wb.selectedPath) return;
    const inScope = visibleChanges.some((c) => c.path === wb.selectedPath);
    if (!inScope) return;
    setViewedPaths((prev) => {
      if (prev.has(wb.selectedPath as string)) return prev;
      const next = new Set(prev);
      next.add(wb.selectedPath as string);
      return next;
    });
  }, [viewedTracking, wb.selectedPath, visibleChanges]);

  useEffect(() => {
    if (!viewedTracking || !onViewedChange) return;
    onViewedChange(Array.from(viewedPaths), visibleChanges.length);
  }, [viewedTracking, onViewedChange, viewedPaths, visibleChanges.length]);

  // Уведомление наружу о смене выбранного файла (гейту нужно для decorations/submit-фокуса).
  useEffect(() => {
    if (onSelectPath && wb.selectedPath) onSelectPath(wb.selectedPath);
  }, [onSelectPath, wb.selectedPath]);

  // Lift-up dirty-буфера правок наружу (гейт собирает из него submit-input). По умолчанию
  // onBufferChange не задан → вкладка Code не затронута.
  useEffect(() => {
    if (onBufferChange) onBufferChange(wb.editedByPath || {});
  }, [onBufferChange, wb.editedByPath]);

  const startResize = useCallback(
    (event: React.MouseEvent) => {
      event.preventDefault();
      const startX = event.clientX;
      const startWidth = leftWidth;
      const onMove = (moveEvent: MouseEvent) => {
        const next = startWidth + (moveEvent.clientX - startX);
        setLeftWidth(Math.min(640, Math.max(180, next)));
      };
      const onUp = () => {
        window.removeEventListener('mousemove', onMove);
        window.removeEventListener('mouseup', onUp);
        document.body.style.cursor = '';
        document.body.style.userSelect = '';
      };
      document.body.style.cursor = 'col-resize';
      document.body.style.userSelect = 'none';
      window.addEventListener('mousemove', onMove);
      window.addEventListener('mouseup', onUp);
    },
    [leftWidth],
  );

  // Save-on-switch guard: только для direct-save (вкладка Code). В buffered-режиме (гейт) правки
  // копятся в буфере построчно и никогда не «теряются» при переключении файла — гейт собирает их
  // из editedByPath на Submit input, так что подтверждение там не нужно и не должно показываться.
  const guardedSelect = useCallback(
    (targetPath: string, opener: (path: string) => void) => {
      if (!canInteract.current) return;
      const dirtySwitch =
        editMode === 'direct-save' && wb.isDirty && !!wb.selectedPath && targetPath !== wb.selectedPath;
      if (!dirtySwitch) {
        opener(targetPath);
        return;
      }
      const fromPath = wb.selectedPath;
      // Третье действие («Отменить правки») не укладывается в стандартную пару OK/Cancel
      // antd Modal.confirm — рендерим все три кнопки в одном footer-ряду через render-prop
      // footer, сохраняя штатные OkBtn/CancelBtn (и их onOk/onCancel-проводку) и добавляя
      // рядом обычную antd-кнопку для discard.
      const holder: { modal?: ModalLike } = {};
      const discard = async () => {
        if (!canInteract.current) return;
        wb.revert();
        opener(targetPath);
        holder.modal?.destroy();
      };
      const confirmation = modal.confirm({
        title: t('code.unsavedChangesIn', { path: fromPath }),
        content: t('code.saveOrDiscardPrompt'),
        okText: t('common.save'),
        cancelText: t('common.cancel'),
        // Навигация к target происходит ТОЛЬКО при успешном save — иначе (ошибка/409 stale)
        // модалка остаётся открытой (reject держит antd Modal.confirm в состоянии ожидания),
        // пользователь видит saveError в FileEditorPane под текущим (ещё не закрытым) файлом
        // и может повторить Save или нажать Cancel/Отменить правки.
        async onOk() {
          if (!canInteract.current) return Promise.reject();
          const ok = await wb.save();
          if (!ok || !canInteract.current) return Promise.reject();
          opener(targetPath);
        },
        footer: (_, { OkBtn, CancelBtn }) => (
          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8, marginTop: 12 }}>
            <CancelBtn />
            <Button danger onClick={discard}>{t('code.discardEdits')}</Button>
            <OkBtn />
          </div>
        ),
      });
      holder.modal = confirmation;
    },
    [editMode, modal, t, wb],
  );

  const openSelectedPath = useCallback(
    (path: string, mode: 'file' | 'diff') => {
      guardedSelect(path, mode === 'file' ? wb.openFile : wb.openDiff);
    },
    [guardedSelect, wb.openDiff, wb.openFile],
  );

  const handleTreeSelect = useCallback(
    ({ path, changeStatus }: { path: string; changeStatus?: string | null }) => {
      guardedSelect(path, changeStatus ? wb.openDiff : wb.openFile);
      onFileOpened?.(path);
    },
    [guardedSelect, wb.openDiff, wb.openFile, onFileOpened],
  );

  const hasFilter = Array.isArray(filterPaths) && filterPaths.length > 0;
  const changesCount = hasFilter || runScopeTab || inlineThreads?.some(thread => thread.retainOnChange)
    ? visibleChanges.length : wb.summary.filesChanged;

  // Editable-панель (human_input): подмножество visibleChanges, совпадающее с декларированными
  // editable-артефактами ноды. Считается независимо от текущего выбранного panel, т.к. нужна и
  // для лейбла счётчика, и для самого списка при panel === 'editable'.
  const editableChanges = useMemo(() => {
    if (!hasEditableTab) return [];
    return visibleChanges.filter((c) => matchesAnyEditablePath(c.path, editablePaths as string[]));
  }, [hasEditableTab, visibleChanges, editablePaths]);

  const nonEditableChanges = useMemo(() => {
    if (!hasEditableTab) return visibleChanges;
    return visibleChanges.filter((c) => !matchesAnyEditablePath(c.path, editablePaths as string[]));
  }, [hasEditableTab, visibleChanges, editablePaths]);

  const runChanges = useMemo(() => wb.runChanges || [], [wb.runChanges]);
  // Match against the same snapshot used to render the list and load the file.
  const review = useMemo(() => {
    if (!reviewArtifacts) return null;
    const byPath = new Map(runChanges.map(change => [change.path, change]));
    const listed = new Map<string, CodeChange>();
    let unavailable = !reviewArtifacts.length;
    let firstRequired: string | undefined;
    for (const ref of reviewArtifacts) {
      const change = byPath.get(ref.path);
      if (!change || change.status === 'deleted') {
        unavailable = true;
        continue;
      }
      // Repeated paths keep one row, but each reference has its own priority.
      listed.set(change.path, change);
      if (ref.required) firstRequired ??= change.path;
    }
    const changes = Array.from(listed.values());
    return {
      changes,
      focus: reviewArtifacts.some(ref => ref.required) ? firstRequired : changes[0]?.path,
      unavailable,
    };
  }, [reviewArtifacts, runChanges]);
  const filteredRun = panel === 'run' && review !== null && !allRunArtifacts;
  const visibleRunChanges = filteredRun ? review.changes : runChanges;

  const toggleAllRunArtifacts = (checked: boolean) => {
    setAllRunArtifacts(checked);
    if (!checked && review && wb.selectedPath &&
        !review.changes.some(change => change.path === wb.selectedPath)) {
      if (review.focus) openSelectedPath(review.focus, 'file');
      else wb.clearSelection();
    }
  };

  useEffect(() => {
    if (userSelectedPanelRef.current) {
      return;
    }
    if (hasEditableTab) {
      setPanel('editable');
      return;
    }
    if (defaultPanel === 'run' && runScopeTab) {
      setPanel('run');
      return;
    }
    if (defaultPanel === 'tree' && showFullTree) {
      setPanel('tree');
      return;
    }
    if (defaultPanel === 'auto' && runScopeTab && visibleChanges.length === 0 && runChanges.length > 0) {
      setPanel('run');
      return;
    }
    setPanel('changes');
  }, [defaultPanel, hasEditableTab, runChanges.length, runScopeTab, showFullTree, visibleChanges.length]);

  const panelOptions = useMemo(() => {
    const opts: Array<{ label: string; value: Panel; title?: string }> = [];
    if (hasEditableTab) opts.push({ label: t('code.panelEditable', { count: editableChanges.length }), value: 'editable' });
    opts.push({
      label: runScopeTab ? t('code.panelChangesShort') : t('code.panelChanges', { count: changesCount }),
      value: 'changes',
      title: runScopeTab ? t('code.panelChangesHint') : undefined,
    });
    if (runScopeTab) opts.push({ label: t('code.panelArtifacts'), value: 'run', title: t('code.panelArtifactsHint') });
    if (showFullTree) opts.push({ label: t('code.panelFiles'), value: 'tree' });
    return opts;
  }, [hasEditableTab, editableChanges.length, changesCount, runScopeTab, showFullTree, t]);

  const panelChanges: CodeChange[] =
    panel === 'editable' ? editableChanges : panel === 'run' ? visibleRunChanges : nonEditableChanges;
  const filterCommentFiles = panel === 'changes' && commentContexts !== undefined && commentsOnly;
  const listChanges = filterCommentFiles
    ? panelChanges.filter(change => commentContexts.some(context => matchesCommentFile(change, context)))
    : panelChanges;
  const repositoryGroups = wb.repositoryGroups.map(group => ({ ...group, changes: [...group.changes] }));
  if (repositoryGroups.length) for (const change of listChanges) {
    if (repositoryGroups.some(group => group.changes.some(item => item.path === change.path))) continue;
    const group = repositoryGroups.find(group => group.alias === change.repo_alias);
    if (group) group.changes.push(change);
    else repositoryGroups.push({ alias: change.repo_alias || '', changes: [change] });
  }
  const listRepositoryGroups = (panel === 'run' ? [] : filterRepositoryGroups(repositoryGroups, listChanges))
    .map(group => filterCommentFiles ? { ...group, changes: group.changes.filter(change =>
      commentContexts.some(context => matchesCommentFile(change, context, group.alias))) } : group)
    .filter(group => group.changes.length > 0);

  // Keep the effect independent of the per-render selection guard. During initial
  // focus there is no previous selection to save or discard.
  const autoPath = defaultPanel === 'auto' && !focusPath ? runChanges[0]?.path : undefined;
  const initialRunPath = review ? review.focus : autoPath;
  const openRunFile = wb.openFile;
  useEffect(() => {
    if (visible && panel === 'run' && !wb.selectedPath && initialRunPath) void openRunFile(initialRunPath);
  }, [visible, panel, wb.selectedPath, initialRunPath, openRunFile]);

  const onSelectChange = useCallback(
    (path: string) => {
      const change =
        listChanges.find((item) => item.path === path) ||
        visibleChanges.find((item) => item.path === path) ||
        runChanges.find((item) => item.path === path) ||
        wb.changes.find((item) => item.path === path) ||
        null;
      openSelectedPath(path, resolveOpenMode({ path, change, panel }));
      onFileOpened?.(path);
    },
    [listChanges, openSelectedPath, panel, resolveOpenMode, runChanges, visibleChanges, wb.changes, onFileOpened],
  );

  const revealRunFile = useCallback((path: string) => {
    handlePanelChange('run');
    if (reviewArtifacts && !reviewArtifacts.some(ref => ref.path === path)) setAllRunArtifacts(true);
    void openRunFile(path);
  }, [handlePanelChange, reviewArtifacts, openRunFile]);

  const visualPreviewPaths = useMemo(() => [...visibleChanges, ...runChanges]
    .filter(change => change.status !== 'deleted' && /\.(?:html?|svg)$/i.test(change.path))
    .map(change => change.path), [visibleChanges, runChanges]);
  const htmlNavigationPaths = useMemo(() => visualPreviewPaths.filter(path => /\.html?$/i.test(path)), [visualPreviewPaths]);
  const onHtmlNavigate = useCallback((path: string) => {
    if (!canInteract.current || !visualPreviewPaths.includes(path)) return;
    if (path.startsWith('.hgsdlc/')) {
      guardedSelect(path, revealRunFile);
      onFileOpened?.(path);
    } else {
      userSelectedPanelRef.current = true;
      setPanel('changes');
      onSelectChange(path);
    }
  }, [visualPreviewPaths, onSelectChange, guardedSelect, revealRunFile, onFileOpened]);

  const designFocus = designReview?.focus;
  const openedDesignFocus = useRef<string>();
  const allChanges = wb.changes;
  const focusedSource = designFocus?.target.revision;
  const focusedPath = focusedSource?.contextType === 'RUN_ARTIFACT' ? focusedSource.artifactContext.workspace_path
    : focusedSource ? allChanges.find(change => change.path === `${focusedSource.repositoryAlias}/${focusedSource.filePath}`
      || change.path === focusedSource.filePath && (change.repo_alias === focusedSource.repositoryAlias || change.repository_alias === focusedSource.repositoryAlias))?.path
      : undefined;
  const visualSourceAvailable = !!focusedPath && visualPreviewPaths.includes(focusedPath);
  useEffect(() => {
    if (!designFocus || openedDesignFocus.current === designFocus.requestId || !canInteract.current || !visualSourceAvailable || !focusedPath) return;
    openedDesignFocus.current = designFocus.requestId;
    onHtmlNavigate(focusedPath);
  }, [designFocus, visualSourceAvailable, focusedPath, onHtmlNavigate]);

  const openedDiscussion = useRef<FileSelectionContext | null>(null);
  const openDiscussionDiff = wb.openDiff;
  const [acceptedJump, setAcceptedJump] = useState<FileSelectionContext | null>(null);
  useEffect(() => {
    if (!jumpTo) {
      openedDiscussion.current = null;
      setAcceptedJump(null);
      return;
    }
    if (openedDiscussion.current === jumpTo) return;
    openedDiscussion.current = jumpTo;
    if (jumpTo.contextType === 'RUN_ARTIFACT') {
      guardedSelect(jumpTo.artifactContext.workspace_path, (path) => {
        revealRunFile(path);
        setAcceptedJump(jumpTo);
      });
      return;
    }
    const target = allChanges.find((change) => change.file_path === jumpTo.filePath && change.repository_alias === jumpTo.repositoryAlias)
      ?? allChanges.find((change) => change.path === `${jumpTo.repositoryAlias}/${jumpTo.filePath}` || change.path === jumpTo.filePath);
    guardedSelect(target?.path ?? `${jumpTo.repositoryAlias}/${jumpTo.filePath}`, (path) => {
      openDiscussionDiff(path);
      setDiffMode((mode) => mode === 'patch' ? 'side-by-side' : mode);
      setAcceptedJump(jumpTo);
    });
  }, [jumpTo, guardedSelect, allChanges, openDiscussionDiff, revealRunFile, handlePanelChange]);

  const baseLabel = diffBaseLabel(wb.summary.diffBase, t);
  const showCommentsFilter = panel === 'changes' && commentContexts !== undefined;
  const changedViewToggle = (
    <Segmented
      size="small"
      name={`${headerId}-view`}
      data-testid="changed-files-view-toggle"
      style={{ flexShrink: 0 }}
      options={[
        {
          value: 'tree',
          label: runScopeTab ? <ApartmentOutlined aria-label={t('code.viewTree')} /> : t('code.viewTree'),
          title: t('code.viewTree'),
        },
        {
          value: 'list',
          label: runScopeTab ? <UnorderedListOutlined aria-label={t('code.viewList')} /> : t('code.viewList'),
          title: t('code.viewList'),
        },
      ]}
      value={changedView}
      onChange={(value) => handleChangedViewChange(value as ChangedFilesView)}
    />
  );

  return (
    <div ref={surfaceRef} style={{ display: 'flex', flexDirection: stackedFiles ? 'column' : 'row', height: '100%', minHeight: 0, minWidth: 0, position: 'relative', isolation: 'isolate' }}>
      <div role="region" aria-label={t('code.files')}
        style={{
          ...(filesOverlay ? { position: 'absolute', inset: 0, width: '100%', zIndex: 3, background: 'var(--surface, var(--bg, #fff))' } : { width: filePaneWidth(surfaceWidth, leftWidth) }),
          width: filesOverlay || stackedFiles ? '100%' : filePaneWidth(surfaceWidth, leftWidth),
          ...(stackedFiles ? { height: 180, maxHeight: '40%', borderBottom: '1px solid var(--border)' } : {}),
          ...(filesVisible ? {} : { display: 'none' }),
          flexShrink: 0,
          display: filesVisible ? 'flex' : 'none',
          flexDirection: 'column',
          minWidth: 0,
        }}
      >
        <div
          style={{
            padding: 8,
            borderBottom: '1px solid var(--border)',
            display: 'flex',
            flexDirection: 'column',
            gap: 6,
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
            <Segmented
              size="small"
              name={`${headerId}-panel`}
              options={panelOptions}
              value={panel}
              onChange={handlePanelChange}
              block
              style={{ flex: 1, minWidth: 0 }}
            />
            {runScopeTab && panel !== 'tree' && !filteredRun && changedViewToggle}
          </div>
          {panel === 'run' && review && (
            <>
              <Checkbox checked={allRunArtifacts} onChange={event => toggleAllRunArtifacts(event.target.checked)}>
                {t('code.allRunArtifacts')}
              </Checkbox>
              {wb.changesLoaded && review.unavailable && (
                <Alert type="warning" showIcon message={t('code.reviewArtifactsUnavailable')} />
              )}
            </>
          )}
          {panel !== 'tree' && (!runScopeTab || showCommentsFilter) && (
            <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
              {!runScopeTab && changedViewToggle}
              {showCommentsFilter && (
                <Checkbox checked={commentsOnly} onChange={event => setCommentsOnly(event.target.checked)}>
                  {t('gate.review.comments.filesWithComments')}
                </Checkbox>
              )}
            </div>
          )}
          <Space size={6} wrap>
            {baseLabel && <Tag color="blue" style={{ marginInlineEnd: 0 }}>{baseLabel}</Tag>}
            <Text type="secondary" style={{ fontSize: 12 }}>
              +{wb.summary.added} −{wb.summary.removed}
            </Text>
            {wb.summary.truncated && <Tag color="orange">{t('code.truncated')}</Tag>}
          </Space>
        </div>
        <div style={{ flex: 1, minHeight: 0 }}>
          {panel === 'tree' ? (
            <CodeFileTree dataSource={dataSource} onSelectFile={handleTreeSelect} />
          ) : changedView === 'tree' && !filteredRun ? (
            <ChangedFilesTree
              changes={listChanges}
              repositoryGroups={listRepositoryGroups}
              selectedPath={wb.selectedPath}
              onSelect={onSelectChange}
              dirtyPaths={dirtyPaths}
              actionPaths={actionPathSet}
            />
          ) : (
            <ChangedFilesList
              changes={listChanges}
              repositoryGroups={listRepositoryGroups}
              selectedPath={wb.selectedPath}
              onSelect={onSelectChange}
              dirtyPaths={dirtyPaths}
              actionPaths={actionPathSet}
            />
          )}
        </div>
      </div>

      <div
        role="separator"
        aria-orientation="vertical"
        onMouseDown={startResize}
        title={t('code.dragToResize')}
        style={{ display: filesVisible && !filesOverlay && !stackedFiles ? undefined : 'none', width: 5, flexShrink: 0, cursor: 'col-resize', background: 'var(--border)' }}
      />

      <div style={{ flex: 1, minWidth: 0, minHeight: 0, display: 'flex', flexDirection: 'column', position: 'relative', isolation: 'isolate', zIndex: 0 }}>
      {designFocus && !visualSourceAvailable && <Alert showIcon type="warning" message={t('designReview.anchorUnavailable')} description={designFocus.target.visualContext.quote} />}
      <FileEditorPane
        selectedPath={wb.selectedPath}
        viewMode={wb.viewMode}
        viewData={wb.viewData}
        viewVersion={wb.viewVersion}
        viewLoading={wb.viewLoading}
        viewError={wb.viewError}
        diffMode={diffMode}
        onDiffModeChange={setDiffMode}
        editMode={editMode}
        editedContent={wb.editedContent}
        isDirty={wb.isDirty}
        onEdit={wb.onEdit}
        onSave={wb.save}
        onRevert={onRevertReady ? undefined : wb.revert}
        saving={wb.saving}
        saveError={wb.saveError}
        dataSource={dataSource}
        hasChanges={wb.changes.some((c) => c.path === wb.selectedPath)}
        forms={forms}
        decorations={decorations}
        inlineThreads={inlineThreads}
        contextMenu={contextMenu}
        contextMenuLabel={contextMenuLabel}
        fullFileContextMenuLabel={fullFileContextMenuLabel}
        onVisibleDiffContext={onVisibleDiffContext}
        jumpTo={acceptedJump}
        isActionFile={selectedIsActionFile}
        fileEditable={selectedEditable}
        designReview={designReview}
        preferMarkdownPreview={preferMarkdownPreview}
        htmlNavigationPaths={htmlNavigationPaths}
        onHtmlNavigate={onHtmlNavigate}
      />
      </div>
    </div>
  );
}
