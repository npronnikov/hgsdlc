import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import type {
  CodeChange,
  CodeChangesData,
  CodeRepositoryGroup,
  DataSourceAdapter,
  DiffResult,
  FileData,
} from '../model/types';

/**
 * Вся state-логика код-поверхности: загрузка изменений/файла/диффа, выбор,
 * dirty-буфер правок, сохранение с оптимистичной блокировкой, guard против
 * затирания несохранённых правок при поллинге (refreshKey).
 *
 * Перенос frontend/src/components/code/useCodeWorkbench.js — 1:1.
 *
 * `focusPath` (опционально) — путь файла, который нужно авто-открыть на ПЕРВОЙ загрузке
 * changes (пока пользователь ещё ничего не выбрал сам). Используется гейтом, чтобы
 * восстановить поведение старого HumanGatePanel: авто-выбор focus_file_path на маунте.
 * Ручной выбор пользователя никогда не перетирается — авто-выбор срабатывает только пока
 * selectedPath ещё null.
 */

export type EditMode = 'readonly' | 'direct-save' | 'buffered';
export type ViewMode = 'diff' | 'file';

interface LoadViewOptions {
  background?: boolean;
  throwOnError?: boolean;
}

type ViewData = DiffResult & FileData;

export interface WorkbenchSummary {
  diffBase: string;
  filesChanged: number;
  added: number;
  removed: number;
  truncated: boolean;
}

export interface UseCodeWorkbenchArgs {
  dataSource: DataSourceAdapter;
  refreshKey?: number;
  reconcileKey?: number;
  backgroundRefreshEnabled?: boolean;
  editMode?: EditMode;
  /** Restore buffered drafts when their gate remounts the workbench. */
  initialBuffer?: Record<string, string>;
  focusPath?: string;
  resolveFocusOpenMode?: (args: {
    path: string;
    change?: CodeChange | null;
    reason?: string;
  }) => 'file' | 'diff';
}

export interface UseCodeWorkbenchResult {
  changes: CodeChange[];
  repositoryGroups: CodeRepositoryGroup[];
  runChanges: CodeChange[];
  summary: WorkbenchSummary;
  selectedPath: string | null;
  viewMode: ViewMode;
  viewData: ViewData | null;
  viewVersion: number;
  viewLoading: boolean;
  viewError: string;
  openDiff: (path: string) => void;
  openFile: (path: string) => Promise<void>;
  reloadSource: () => Promise<void>;
  isDirty: boolean;
  draftOutdated: boolean;
  editedContent: string;
  editedByPath: Record<string, string>;
  onEdit: (value: string | undefined) => void;
  save: () => Promise<boolean>;
  revert: () => void;
  saving: boolean;
  saveError: string;
}

export function useCodeWorkbench({
  dataSource,
  refreshKey = 0,
  reconcileKey,
  backgroundRefreshEnabled = true,
  editMode = 'readonly',
  initialBuffer,
  focusPath,
  resolveFocusOpenMode,
}: UseCodeWorkbenchArgs): UseCodeWorkbenchResult {
  const [changes, setChanges] = useState<CodeChange[]>([]);
  const [repositoryGroups, setRepositoryGroups] = useState<CodeRepositoryGroup[]>([]);
  const [runChanges, setRunChanges] = useState<CodeChange[]>([]);
  const [summary, setSummary] = useState<WorkbenchSummary>({
    diffBase: '',
    filesChanged: 0,
    added: 0,
    removed: 0,
    truncated: false,
  });
  const [selectedPath, setSelectedPath] = useState<string | null>(null);
  const [viewMode, setViewMode] = useState<ViewMode>('diff');
  const [viewData, setViewData] = useState<ViewData | null>(null);
  const [viewVersion, setViewVersion] = useState(0);
  const [viewLoading, setViewLoading] = useState(false);
  const [viewError, setViewError] = useState('');
  const [editedByPath, setEditedByPath] = useState<Record<string, string>>(() => initialBuffer ?? {});
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState('');
  const requestRef = useRef(0);
  const selectedPathRef = useRef<string | null>(null);
  const selectedModeRef = useRef<ViewMode>('diff');
  const backgroundRequestRef = useRef<number | null>(null);
  const editRevisionRef = useRef(0);
  // The draft's base must survive re-opening its file or diff.
  const draftBasesRef = useRef<Record<string, {
    content?: string;
    hash?: string | null;
    revision: number;
  }>>({});
  const backgroundEpochRef = useRef(0);
  const changesRequestRef = useRef<{ initial: boolean } | null>(null);
  const changesSourceRef = useRef<DataSourceAdapter | null>(null);
  const pendingChangesRefreshRef = useRef(false);
  const pendingViewRefreshRef = useRef(false);
  const [changesRetry, setChangesRetry] = useState(0);
  const [viewRetry, setViewRetry] = useState(0);
  useLayoutEffect(() => {
    changesSourceRef.current = null;
    changesRequestRef.current = null;
    return () => {
      changesRequestRef.current = null;
    };
  }, [dataSource]);
  useLayoutEffect(() => {
    backgroundEpochRef.current += 1;
    backgroundRequestRef.current = null;
    if (!changesRequestRef.current?.initial) changesRequestRef.current = null;
    pendingChangesRefreshRef.current = false;
    pendingViewRefreshRef.current = false;
    return () => { backgroundEpochRef.current += 1; };
  }, [backgroundRefreshEnabled, dataSource]);
  const [changesLoaded, setChangesLoaded] = useState(false);
  // Авто-фокус должен сработать не более одного раза (на первичной загрузке), даже если
  // changes перезагрузятся снова (refreshKey) до того, как пользователь успеет выбрать файл.
  const autoFocusedRef = useRef(false);
  const sourceIdentity = dataSource.sourceKey ?? dataSource;
  const activeSourceRef = useRef(sourceIdentity);
  const sourceEpochRef = useRef(0);
  useLayoutEffect(() => {
    sourceEpochRef.current += 1;
    if (activeSourceRef.current !== sourceIdentity) {
      activeSourceRef.current = sourceIdentity;
      requestRef.current += 1;
      selectedPathRef.current = null;
      draftBasesRef.current = {};
      autoFocusedRef.current = false;
      setSelectedPath(null);
      setViewData(null);
      setViewLoading(false);
      setViewError('');
      setEditedByPath({});
      setSaving(false);
      setSaveError('');
      setChanges([]);
      setRepositoryGroups([]);
      setRunChanges([]);
      setSummary({ diffBase: '', filesChanged: 0, added: 0, removed: 0, truncated: false });
      setChangesLoaded(false);
    }
    return () => { sourceEpochRef.current += 1; requestRef.current += 1; };
  }, [sourceIdentity]);
  const visibleDataRef = useRef(viewData);
  useLayoutEffect(() => { visibleDataRef.current = viewData; }, [viewData]);
  const applyLoadedView = useCallback((data: ViewData, background: boolean) => {
    const previous = visibleDataRef.current;
    if (background && previous &&
      [...new Set([...Object.keys(previous), ...Object.keys(data)])]
        .every(key => Object.is(previous[key], data[key]))) return;
    visibleDataRef.current = data;
    setViewData(data);
    if (background) setViewVersion(version => version + 1);
  }, []);

  const editable = editMode !== 'readonly';
  const isDirty =
    selectedPath != null &&
    Object.prototype.hasOwnProperty.call(editedByPath, selectedPath);
  const editedContent: string = isDirty
    ? (editedByPath[selectedPath as string] ?? '')
    : viewData?.content ?? viewData?.modified_content ?? '';

  // Список изменений: грузим на маунте и на каждый refreshKey.
  useEffect(() => {
    const initial = changesSourceRef.current !== dataSource;
    if (!initial && !backgroundRefreshEnabled) return;
    if (changesRequestRef.current) {
      pendingChangesRefreshRef.current = true;
      return;
    }
    changesSourceRef.current = dataSource;
    const request = { initial };
    const epoch = backgroundEpochRef.current;
    changesRequestRef.current = request;
    dataSource
      .loadChanges()
      .then((data: CodeChangesData) => {
        if (changesRequestRef.current !== request ||
          (!initial && epoch !== backgroundEpochRef.current)) return;
        setChanges(data.changes || []);
        setRepositoryGroups(data.repositories || []);
        setRunChanges(data.run_changes || []);
        setSummary({
          diffBase: data.diff_base || '',
          filesChanged: data.files_changed || 0,
          added: data.added || 0,
          removed: data.removed || 0,
          truncated: !!data.truncated,
        });
        setChangesLoaded(true);
      })
      .catch(() => {
        if (changesRequestRef.current === request &&
          (initial || epoch === backgroundEpochRef.current)) {
          setChangesLoaded(true);
        }
      })
      .finally(() => {
        if (changesRequestRef.current !== request) return;
        changesRequestRef.current = null;
        if (pendingChangesRefreshRef.current) {
          pendingChangesRefreshRef.current = false;
          setChangesRetry(value => value + 1);
        }
      });
  }, [dataSource, refreshKey, backgroundRefreshEnabled, changesRetry]);

  const openDiff = useCallback(
    (path: string, { background = false }: LoadViewOptions = {}) => {
      if (activeSourceRef.current !== sourceIdentity) return;
      const reqId = ++requestRef.current;
      const epoch = backgroundEpochRef.current;
      const editRevision = editRevisionRef.current;
      backgroundRequestRef.current = background ? reqId : null;
      if (!background) {
        selectedPathRef.current = path;
        selectedModeRef.current = 'diff';
        pendingViewRefreshRef.current = false;
        setSelectedPath(path);
        setViewMode('diff');
        setSaveError('');
        setViewLoading(true);
        setViewError('');
        setViewData(null);
      }
      dataSource
        .loadDiff(path)
        .then((data: DiffResult) => {
          if (reqId === requestRef.current && (!background ||
            (epoch === backgroundEpochRef.current && editRevision === editRevisionRef.current))) {
            applyLoadedView(data as ViewData, background);
            setViewError('');
          }
        })
        .catch((error: unknown) => {
          if (reqId === requestRef.current && !background) {
            setViewData(null);
            setViewError((error as Error)?.message || 'Failed to load file');
          }
        })
        .finally(() => {
          if (backgroundRequestRef.current === reqId) backgroundRequestRef.current = null;
          if (reqId === requestRef.current && !background) setViewLoading(false);
          if (reqId === requestRef.current && epoch === backgroundEpochRef.current &&
            pendingViewRefreshRef.current) {
            pendingViewRefreshRef.current = false;
            setViewRetry(value => value + 1);
          }
        });
    },
    [dataSource, applyLoadedView, sourceIdentity],
  );

  const openFile = useCallback(
    (path: string, { background = false, throwOnError = false }: LoadViewOptions = {}) => {
      if (activeSourceRef.current !== sourceIdentity) return throwOnError
        ? Promise.reject(new Error('Source changed while reloading')) : Promise.resolve();
      const reqId = ++requestRef.current;
      const epoch = backgroundEpochRef.current;
      const editRevision = editRevisionRef.current;
      backgroundRequestRef.current = background ? reqId : null;
      if (!background) {
        selectedPathRef.current = path;
        selectedModeRef.current = 'file';
        pendingViewRefreshRef.current = false;
        setSelectedPath(path);
        setViewMode('file');
        setSaveError('');
        setViewLoading(true);
        setViewError('');
        setViewData(null);
      }
      return dataSource
        .loadFile(path)
        .then((data: FileData) => {
          if (reqId === requestRef.current && (!background ||
            (epoch === backgroundEpochRef.current && editRevision === editRevisionRef.current))) {
            applyLoadedView(data as ViewData, background);
            setViewError('');
          } else if (throwOnError) {
            throw new Error('Source changed while reloading');
          }
        })
        .catch((error: unknown) => {
          if (reqId === requestRef.current && !background) {
            setViewData(null);
            setViewError((error as Error)?.message || 'Failed to load file');
          }
          if (throwOnError) throw error;
        })
        .finally(() => {
          if (backgroundRequestRef.current === reqId) backgroundRequestRef.current = null;
          if (reqId === requestRef.current && !background) setViewLoading(false);
          if (reqId === requestRef.current && epoch === backgroundEpochRef.current &&
            pendingViewRefreshRef.current) {
            pendingViewRefreshRef.current = false;
            setViewRetry(value => value + 1);
          }
        });
    },
    [dataSource, applyLoadedView, sourceIdentity],
  );

  const reloadSource = useCallback(async () => {
    const path = selectedPathRef.current;
    if (!path) throw new Error('No Source selected');
    await openFile(path, { throwOnError: true });
  }, [openFile]);

  // На refreshKey переоткрываем активный файл/дифф, но НЕ трогаем файл с
  // несохранённой правкой.
  useEffect(() => {
    if (!backgroundRefreshEnabled || !selectedPath || viewLoading) return;
    if (isDirty && reconcileKey === undefined) return;
    if (backgroundRequestRef.current !== null) {
      pendingViewRefreshRef.current = true;
      return;
    }
    if (viewMode === 'diff') {
      openDiff(selectedPath, { background: true });
      return;
    }
    openFile(selectedPath, { background: true });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [refreshKey, viewRetry]);

  // Авто-фокус focusPath на первичной загрузке changes (пока пользователь ничего не выбрал
  // сам). Ждём changesLoaded, чтобы не судить "нет в changes" по ещё-не-загруженному []
  // (иначе всегда попадали бы в openFile вместо openDiff). Срабатывает максимум один раз за
  // время жизни хука (autoFocusedRef), чтобы не перевыбирать файл повторно на каждом
  // refreshKey-бампе и не затирать ручной выбор.
  useEffect(() => {
    if (!focusPath || !changesLoaded || autoFocusedRef.current || selectedPath) return;
    autoFocusedRef.current = true;
    const focusChange =
      changes.find((c) => c.path === focusPath) ||
      runChanges.find((c) => c.path === focusPath) ||
      null;
    const mode =
      typeof resolveFocusOpenMode === 'function'
        ? resolveFocusOpenMode({ path: focusPath, change: focusChange, reason: 'focus' })
        : focusChange
          ? 'diff'
          : 'file';
    if (mode === 'file') openFile(focusPath);
    else openDiff(focusPath);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [changes, runChanges, changesLoaded, focusPath, resolveFocusOpenMode]);

  const onEdit = useCallback(
    (value: string | undefined) => {
      if (!editable || selectedPath == null) return;
      editRevisionRef.current += 1;
      const base = draftBasesRef.current[selectedPath];
      draftBasesRef.current[selectedPath] = {
        content: base ? base.content : viewData?.content ?? viewData?.modified_content,
        hash: base ? base.hash : viewData?.hash,
        revision: editRevisionRef.current,
      };
      setEditedByPath((prev) => ({ ...prev, [selectedPath]: value ?? '' }));
    },
    [editable, selectedPath, viewData],
  );

  const revert = useCallback(() => {
    if (selectedPath == null) return;
    delete draftBasesRef.current[selectedPath];
    setEditedByPath((prev) => {
      const next = { ...prev };
      delete next[selectedPath];
      return next;
    });
    setSaveError('');
  }, [selectedPath]);

  // Возвращает true при успешной записи, false при ошибке (buffer/saveError сохраняются в
  // catch-ветке — вызывающий код, например save-on-switch guard в CodeChangesWorkbench, должен
  // проверять результат и НЕ переходить к целевому файлу при false, чтобы не терять правку молча.
  const save = useCallback(async (): Promise<boolean> => {
    if (activeSourceRef.current !== sourceIdentity) return false;
    if (!editable || !isDirty || typeof dataSource.saveFile !== 'function') return false;
    const path = selectedPath as string;
    const content = editedByPath[path] ?? '';
    const base = draftBasesRef.current[path];
    const sourceEpoch = sourceEpochRef.current;
    setSaving(true);
    setSaveError('');
    try {
      // A diff response has no hash. Use a fresh hash only if the accompanying file
      // still matches the content from which the draft was made.
      let baseHash = base?.hash;
      if (baseHash == null && typeof dataSource.loadFile === 'function') {
        const fresh = await dataSource.loadFile(path);
        const baseContent = base?.content;
        if (typeof baseContent !== 'string' || fresh.content !== baseContent || !fresh.hash) {
          throw new Error('Save conflict: file changed since opening. Reload before saving.');
        }
        baseHash = fresh?.hash;
      }
      if (sourceEpoch !== sourceEpochRef.current) return false;
      const res = await dataSource.saveFile(path, { content, baseHash: baseHash ?? null });
      if (sourceEpoch !== sourceEpochRef.current) return false;
      if (selectedPathRef.current === path) {
        if (selectedModeRef.current === 'diff') {
          // Save has no Git base or patch. Reload the whole diff after the write,
          // superseding any navigation request that may have read pre-save data.
          openDiff(path);
        } else {
          // A same-file reopen may still contain the pre-save snapshot. Publish the
          // saved text before clearing its draft and ignore that older read's result.
          requestRef.current += 1;
          backgroundRequestRef.current = null;
          pendingViewRefreshRef.current = false;
          setViewLoading(false);
          setViewError('');
          setViewData((previous) => ({
            ...(previous || viewData || {}), content, modified_content: content, hash: res.hash,
          }) as ViewData);
        }
      }
      const currentBase = draftBasesRef.current[path];
      if (currentBase && currentBase.revision === base?.revision) {
        delete draftBasesRef.current[path];
        setEditedByPath((prev) => {
          const next = { ...prev };
          delete next[path];
          return next;
        });
      } else if (currentBase) {
        // The server saved the submitted snapshot; newer local edits remain dirty.
        draftBasesRef.current[path] = { ...currentBase, content, hash: res.hash };
      }
      // Обновить список изменений после записи.
      dataSource
        .loadChanges()
        .then((data: CodeChangesData) => {
          if (sourceEpoch !== sourceEpochRef.current) return;
          setChanges(data.changes || []);
          setRepositoryGroups(data.repositories || []);
        })
        .catch(() => {});
      return true;
    } catch (err) {
      if (sourceEpoch === sourceEpochRef.current) setSaveError((err as Error)?.message || 'Save failed');
      return false;
    } finally {
      if (sourceEpoch === sourceEpochRef.current) setSaving(false);
    }
  }, [editable, isDirty, dataSource, selectedPath, editedByPath, viewData, openDiff, sourceIdentity]);

  const draft = selectedPath ? draftBasesRef.current[selectedPath] : undefined;
  const draftOutdated = !!draft && !!viewData && (draft.hash && viewData.hash
    ? draft.hash !== viewData.hash : draft.content !== (viewData.content ?? viewData.modified_content));

  return {
    changes,
    repositoryGroups,
    runChanges,
    summary,
    selectedPath,
    viewMode,
    viewData,
    viewVersion,
    viewLoading,
    viewError,
    openDiff,
    openFile,
    reloadSource,
    isDirty,
    draftOutdated,
    editedContent,
    editedByPath,
    onEdit,
    save,
    revert,
    saving,
    saveError,
  };
}
