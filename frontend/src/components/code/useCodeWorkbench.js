import { useCallback, useEffect, useRef, useState } from 'react';

/**
 * Вся state-логика код-поверхности: загрузка изменений/файла/диффа, выбор,
 * dirty-буфер правок, сохранение с оптимистичной блокировкой, guard против
 * затирания несохранённых правок при поллинге (refreshKey).
 *
 * `focusPath` (опционально) — путь файла, который нужно авто-открыть на ПЕРВОЙ загрузке
 * changes (пока пользователь ещё ничего не выбрал сам). Используется гейтом, чтобы
 * восстановить поведение старого HumanGatePanel: авто-выбор focus_file_path на маунте.
 * Ручной выбор пользователя никогда не перетирается — авто-выбор срабатывает только пока
 * selectedPath ещё null.
 */
export function useCodeWorkbench({
  dataSource,
  refreshKey = 0,
  editMode = 'readonly',
  focusPath,
  resolveFocusOpenMode,
}) {
  const [changes, setChanges] = useState([]);
  const [repositoryGroups, setRepositoryGroups] = useState([]);
  const [runChanges, setRunChanges] = useState([]);
  const [summary, setSummary] = useState({ diffBase: '', filesChanged: 0, added: 0, removed: 0, truncated: false });
  const [selectedPath, setSelectedPath] = useState(null);
  const [viewMode, setViewMode] = useState('diff'); // 'diff' | 'file'
  const [viewData, setViewData] = useState(null);
  const [editedByPath, setEditedByPath] = useState({});
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState('');
  const requestRef = useRef(0);
  const [changesLoaded, setChangesLoaded] = useState(false);
  // Авто-фокус должен сработать не более одного раза (на первичной загрузке), даже если
  // changes перезагрузятся снова (refreshKey) до того, как пользователь успеет выбрать файл.
  const autoFocusedRef = useRef(false);

  const editable = editMode !== 'readonly';
  const isDirty = editable && selectedPath != null
    && Object.prototype.hasOwnProperty.call(editedByPath, selectedPath);
  const editedContent = isDirty
    ? editedByPath[selectedPath]
    : (viewData?.content ?? viewData?.modified_content ?? '');

  // Список изменений: грузим на маунте и на каждый refreshKey.
  useEffect(() => {
    let cancelled = false;
    dataSource.loadChanges().then((data) => {
      if (cancelled) return;
      setChanges(data.changes || []);
      setRepositoryGroups(data.repositories || []);
      setRunChanges(data.run_changes || []);
      setSummary({
        diffBase: data.diff_base || '', filesChanged: data.files_changed || 0,
        added: data.added || 0, removed: data.removed || 0, truncated: !!data.truncated,
      });
      setChangesLoaded(true);
    }).catch(() => { if (!cancelled) { setChanges([]); setRepositoryGroups([]); setRunChanges([]); setChangesLoaded(true); } });
    return () => { cancelled = true; };
  }, [dataSource, refreshKey]);

  const openDiff = useCallback((path) => {
    setSelectedPath(path); setViewMode('diff'); setSaveError('');
    const reqId = ++requestRef.current;
    dataSource.loadDiff(path).then((data) => {
      if (reqId === requestRef.current) setViewData(data);
    }).catch(() => { if (reqId === requestRef.current) setViewData(null); });
  }, [dataSource]);

  const openFile = useCallback((path) => {
    setSelectedPath(path); setViewMode('file'); setSaveError('');
    const reqId = ++requestRef.current;
    return dataSource.loadFile(path).then((data) => {
      if (reqId === requestRef.current) setViewData(data);
    }).catch(() => { if (reqId === requestRef.current) setViewData(null); });
  }, [dataSource]);

  // На refreshKey переоткрываем активный файл/дифф — но НЕ трогаем файл с правкой.
  useEffect(() => {
    if (!selectedPath) return;
    if (viewMode === 'diff') { openDiff(selectedPath); return; }
    const hasPendingEdit = Object.prototype.hasOwnProperty.call(editedByPath, selectedPath);
    if (!hasPendingEdit) openFile(selectedPath);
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
    const focusChange = changes.find((c) => c.path === focusPath)
      || runChanges.find((c) => c.path === focusPath)
      || null;
    const mode = typeof resolveFocusOpenMode === 'function'
      ? resolveFocusOpenMode({ path: focusPath, change: focusChange, reason: 'focus' })
      : (focusChange ? 'diff' : 'file');
    if (mode === 'file') openFile(focusPath); else openDiff(focusPath);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [changes, runChanges, changesLoaded, focusPath, resolveFocusOpenMode]);

  const onEdit = useCallback((value) => {
    if (!editable || selectedPath == null) return;
    setEditedByPath((prev) => ({ ...prev, [selectedPath]: value }));
  }, [editable, selectedPath]);

  const revert = useCallback(() => {
    if (selectedPath == null) return;
    setEditedByPath((prev) => {
      const next = { ...prev }; delete next[selectedPath]; return next;
    });
    setSaveError('');
  }, [selectedPath]);

  // Возвращает true при успешной записи, false при ошибке (buffer/saveError сохраняются в
  // catch-ветке — вызывающий код, например save-on-switch guard в CodeChangesWorkbench, должен
  // проверять результат и НЕ переходить к целевому файлу при false, чтобы не терять правку молча.
  const save = useCallback(async () => {
    if (!editable || !isDirty || typeof dataSource.saveFile !== 'function') return false;
    const path = selectedPath;
    const content = editedByPath[path];
    setSaving(true); setSaveError('');
    try {
      // Оптимистичная блокировка требует base_hash = sha текущего файла. У файлов, открытых как
      // ДИФФ (изменённые), viewData.hash отсутствует (diff-эндпоинт его не отдаёт) — тогда Save слал
      // base_hash=null и бэкенд отвечал 409 stale. Дочитываем актуальный hash через loadFile.
      let baseHash = viewData?.hash;
      if (baseHash == null && typeof dataSource.loadFile === 'function') {
        const fresh = await dataSource.loadFile(path);
        baseHash = fresh?.hash;
      }
      const res = await dataSource.saveFile(path, { content, baseHash });
      setViewData((prev) => ({ ...(prev || {}), content, hash: res.hash }));
      setEditedByPath((prev) => { const next = { ...prev }; delete next[path]; return next; });
      // Обновить список изменений после записи.
      dataSource.loadChanges().then((data) => {
        setChanges(data.changes || []);
        setRepositoryGroups(data.repositories || []);
      }).catch(() => {});
      return true;
    } catch (err) {
      setSaveError(err?.message || 'Save failed');
      return false;
    } finally {
      setSaving(false);
    }
  }, [editable, isDirty, dataSource, selectedPath, editedByPath, viewData]);

  return {
    changes, repositoryGroups, runChanges, summary, selectedPath, viewMode, viewData,
    openDiff, openFile, isDirty, editedContent, editedByPath, onEdit, save, revert, saving, saveError,
  };
}
