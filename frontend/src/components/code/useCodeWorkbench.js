import { useCallback, useEffect, useRef, useState } from 'react';

/**
 * Вся state-логика код-поверхности: загрузка изменений/файла/диффа, выбор,
 * dirty-буфер правок, сохранение с оптимистичной блокировкой, guard против
 * затирания несохранённых правок при поллинге (refreshKey).
 */
export function useCodeWorkbench({ dataSource, refreshKey = 0, editMode = 'readonly' }) {
  const [changes, setChanges] = useState([]);
  const [summary, setSummary] = useState({ diffBase: '', filesChanged: 0, added: 0, removed: 0, truncated: false });
  const [selectedPath, setSelectedPath] = useState(null);
  const [viewMode, setViewMode] = useState('diff'); // 'diff' | 'file'
  const [viewData, setViewData] = useState(null);
  const [editedByPath, setEditedByPath] = useState({});
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState('');
  const requestRef = useRef(0);

  const editable = editMode !== 'readonly';
  const isDirty = editable && selectedPath != null
    && Object.prototype.hasOwnProperty.call(editedByPath, selectedPath);
  const editedContent = isDirty ? editedByPath[selectedPath] : (viewData?.content ?? '');

  // Список изменений: грузим на маунте и на каждый refreshKey.
  useEffect(() => {
    let cancelled = false;
    dataSource.loadChanges().then((data) => {
      if (cancelled) return;
      setChanges(data.changes || []);
      setSummary({
        diffBase: data.diff_base || '', filesChanged: data.files_changed || 0,
        added: data.added || 0, removed: data.removed || 0, truncated: !!data.truncated,
      });
    }).catch(() => { if (!cancelled) setChanges([]); });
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

  const save = useCallback(async () => {
    if (!editable || !isDirty || typeof dataSource.saveFile !== 'function') return;
    const path = selectedPath;
    const content = editedByPath[path];
    const baseHash = viewData?.hash;
    setSaving(true); setSaveError('');
    try {
      const res = await dataSource.saveFile(path, { content, baseHash });
      setViewData((prev) => ({ ...(prev || {}), content, hash: res.hash }));
      setEditedByPath((prev) => { const next = { ...prev }; delete next[path]; return next; });
      // Обновить список изменений после записи.
      dataSource.loadChanges().then((data) => setChanges(data.changes || [])).catch(() => {});
    } catch (err) {
      setSaveError(err?.message || 'Save failed');
    } finally {
      setSaving(false);
    }
  }, [editable, isDirty, dataSource, selectedPath, editedByPath, viewData]);

  return {
    changes, summary, selectedPath, viewMode, viewData,
    openDiff, openFile, isDirty, editedContent, editedByPath, onEdit, save, revert, saving, saveError,
  };
}
