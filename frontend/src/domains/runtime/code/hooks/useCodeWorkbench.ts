import { useCallback, useEffect, useRef, useState } from 'react';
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
  editMode?: EditMode;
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
  isDirty: boolean;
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
  editMode = 'readonly',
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
  const [editedByPath, setEditedByPath] = useState<Record<string, string>>({});
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState('');
  const requestRef = useRef(0);
  const [changesLoaded, setChangesLoaded] = useState(false);
  // Авто-фокус должен сработать не более одного раза (на первичной загрузке), даже если
  // changes перезагрузятся снова (refreshKey) до того, как пользователь успеет выбрать файл.
  const autoFocusedRef = useRef(false);

  const editable = editMode !== 'readonly';
  const isDirty =
    editable &&
    selectedPath != null &&
    Object.prototype.hasOwnProperty.call(editedByPath, selectedPath);
  const editedContent: string = isDirty
    ? (editedByPath[selectedPath as string] ?? '')
    : viewData?.content ?? viewData?.modified_content ?? '';

  // Список изменений: грузим на маунте и на каждый refreshKey.
  useEffect(() => {
    let cancelled = false;
    dataSource
      .loadChanges()
      .then((data: CodeChangesData) => {
        if (cancelled) return;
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
        if (!cancelled) {
          setChanges([]);
          setRepositoryGroups([]);
          setRunChanges([]);
          setChangesLoaded(true);
        }
      });
    return () => {
      cancelled = true;
    };
  }, [dataSource, refreshKey]);

  const openDiff = useCallback(
    (path: string, { background = false }: LoadViewOptions = {}) => {
      const reqId = ++requestRef.current;
      if (!background) {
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
          if (reqId === requestRef.current) {
            setViewData(data as ViewData);
            if (background) setViewVersion((version) => version + 1);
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
          if (reqId === requestRef.current && !background) setViewLoading(false);
        });
    },
    [dataSource],
  );

  const openFile = useCallback(
    (path: string, { background = false }: LoadViewOptions = {}) => {
      const reqId = ++requestRef.current;
      if (!background) {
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
          if (reqId === requestRef.current) {
            setViewData(data as ViewData);
            if (background) setViewVersion((version) => version + 1);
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
          if (reqId === requestRef.current && !background) setViewLoading(false);
        });
    },
    [dataSource],
  );

  // На refreshKey переоткрываем активный файл/дифф, но НЕ трогаем файл с
  // несохранённой правкой.
  useEffect(() => {
    if (!selectedPath || viewLoading) return;
    if (viewMode === 'diff') {
      openDiff(selectedPath, { background: true });
      return;
    }
    const hasPendingEdit = Object.prototype.hasOwnProperty.call(editedByPath, selectedPath);
    if (!hasPendingEdit) openFile(selectedPath, { background: true });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [refreshKey]);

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
      setEditedByPath((prev) => ({ ...prev, [selectedPath]: value ?? '' }));
    },
    [editable, selectedPath],
  );

  const revert = useCallback(() => {
    if (selectedPath == null) return;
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
    if (!editable || !isDirty || typeof dataSource.saveFile !== 'function') return false;
    const path = selectedPath as string;
    const content = editedByPath[path] ?? '';
    setSaving(true);
    setSaveError('');
    try {
      // Оптимистичная блокировка требует base_hash = sha текущего файла. У файлов, открытых как
      // ДИФФ (изменённые), viewData.hash отсутствует (diff-эндпоинт его не отдаёт) — тогда Save слал
      // base_hash=null и бэкенд отвечал 409 stale. Дочитываем актуальный hash через loadFile.
      let baseHash = viewData?.hash;
      if (baseHash == null && typeof dataSource.loadFile === 'function') {
        const fresh = await dataSource.loadFile(path);
        baseHash = fresh?.hash;
      }
      const res = await dataSource.saveFile(path, { content, baseHash: baseHash ?? null });
      setViewData((previous) => ({ ...(previous || {}), content, hash: res.hash }) as ViewData);
      setEditedByPath((prev) => {
        const next = { ...prev };
        delete next[path];
        return next;
      });
      // Обновить список изменений после записи.
      dataSource
        .loadChanges()
        .then((data: CodeChangesData) => {
          setChanges(data.changes || []);
          setRepositoryGroups(data.repositories || []);
        })
        .catch(() => {});
      return true;
    } catch (err) {
      setSaveError((err as Error)?.message || 'Save failed');
      return false;
    } finally {
      setSaving(false);
    }
  }, [editable, isDirty, dataSource, selectedPath, editedByPath, viewData]);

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
    isDirty,
    editedContent,
    editedByPath,
    onEdit,
    save,
    revert,
    saving,
    saveError,
  };
}
