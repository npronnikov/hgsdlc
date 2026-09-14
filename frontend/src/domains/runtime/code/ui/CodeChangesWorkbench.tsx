import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Button, Modal, Segmented, Space, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import ChangedFilesList from './ChangedFilesList';
import CodeFileTree from './CodeFileTree';
import FileEditorPane from './FileEditorPane';
import { useCodeWorkbench } from '../hooks/useCodeWorkbench';
import { diffBaseLabel, matchesAnyEditablePath } from '../model/codeReview';
import type { CodeChange, CodeContextMenuContext, CodeDecoration, DataSourceAdapter } from '../model/types';

const { Text } = Typography;

type Panel = 'editable' | 'changes' | 'run' | 'tree';
type DiffMode = 'side-by-side' | 'inline' | 'patch';
type EditMode = 'readonly' | 'direct-save' | 'buffered';
type EditPolicy = 'all' | 'editable-only' | 'none';
type DefaultPanel = 'changes' | 'tree' | 'run' | 'auto';

interface ModalLike {
  destroy: () => void;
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
  viewedTracking?: boolean;
  onViewedChange?: (paths: string[], total: number) => void;
  decorations?: CodeDecoration[];
  contextMenu?: (ctx: CodeContextMenuContext) => void;
  forms?: boolean;
  onSelectPath?: (path: string) => void;
  onBufferChange?: (buffer: Record<string, string>) => void;
  focusPath?: string;
  resolveChangeOpenMode?: (args: { path: string; change?: CodeChange | null; panel?: Panel }) => 'file' | 'diff' | undefined;
  defaultPanel?: DefaultPanel;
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
  viewedTracking = false,
  onViewedChange,
  decorations,
  contextMenu,
  forms = false,
  onSelectPath,
  onBufferChange,
  focusPath,
  resolveChangeOpenMode,
  defaultPanel = 'changes',
}: CodeChangesWorkbenchProps): JSX.Element {
  const { t } = useTranslation();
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
  const [diffMode, setDiffMode] = useState<DiffMode>('side-by-side');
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
    focusPath,
    resolveFocusOpenMode: ({ path, change }: { path: string; change?: CodeChange | null }) =>
      resolveOpenMode({ path, change, panel: hasEditableTab ? 'editable' : 'changes' }),
  });

  // Гейтовая фильтрация: без filterPaths — все файлы (обратная совместимость вкладки Code).
  const visibleChanges = useMemo(() => {
    if (!Array.isArray(filterPaths) || filterPaths.length === 0) return wb.changes;
    return wb.changes.filter((c) => matchesAnyEditablePath(c.path, filterPaths));
  }, [wb.changes, filterPaths]);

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
        wb.revert();
        opener(targetPath);
        holder.modal?.destroy();
      };
      holder.modal = Modal.confirm({
        title: t('code.unsavedChangesIn', { path: fromPath }),
        content: t('code.saveOrDiscardPrompt'),
        okText: t('common.save'),
        cancelText: t('common.cancel'),
        // Навигация к target происходит ТОЛЬКО при успешном save — иначе (ошибка/409 stale)
        // модалка остаётся открытой (reject держит antd Modal.confirm в состоянии ожидания),
        // пользователь видит saveError в FileEditorPane под текущим (ещё не закрытым) файлом
        // и может повторить Save или нажать Cancel/Отменить правки.
        async onOk() {
          const ok = await wb.save();
          if (!ok) return Promise.reject();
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
    },
    [editMode, t, wb],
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
    },
    [guardedSelect, wb.openDiff, wb.openFile],
  );

  const hasFilter = Array.isArray(filterPaths) && filterPaths.length > 0;
  const changesCount = hasFilter || runScopeTab ? visibleChanges.length : wb.summary.filesChanged;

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
    const opts: Array<{ label: string; value: Panel }> = [];
    if (hasEditableTab) opts.push({ label: t('code.panelEditable', { count: editableChanges.length }), value: 'editable' });
    opts.push({ label: t('code.panelChanges', { count: changesCount }), value: 'changes' });
    if (runScopeTab) opts.push({ label: t('code.panelRun', { count: runChanges.length }), value: 'run' });
    if (showFullTree) opts.push({ label: t('code.panelFiles'), value: 'tree' });
    return opts;
  }, [hasEditableTab, editableChanges.length, changesCount, runScopeTab, runChanges.length, showFullTree, t]);

  const listChanges: CodeChange[] =
    panel === 'editable' ? editableChanges : panel === 'run' ? runChanges : nonEditableChanges;
  const listRepositoryGroups = panel === 'run' ? [] : filterRepositoryGroups(wb.repositoryGroups, listChanges);

  useEffect(() => {
    if (
      defaultPanel !== 'auto' ||
      panel !== 'run' ||
      wb.selectedPath ||
      focusPath ||
      runChanges.length === 0
    ) {
      return;
    }
    const firstRunChange = runChanges[0];
    if (!firstRunChange?.path) {
      return;
    }
    openSelectedPath(firstRunChange.path, 'file');
  }, [defaultPanel, focusPath, openSelectedPath, panel, runChanges, wb.selectedPath]);

  const onSelectChange = useCallback(
    (path: string) => {
      const change =
        listChanges.find((item) => item.path === path) ||
        visibleChanges.find((item) => item.path === path) ||
        runChanges.find((item) => item.path === path) ||
        wb.changes.find((item) => item.path === path) ||
        null;
      openSelectedPath(path, resolveOpenMode({ path, change, panel }));
    },
    [listChanges, openSelectedPath, panel, resolveOpenMode, runChanges, visibleChanges, wb.changes],
  );

  const baseLabel = diffBaseLabel(wb.summary.diffBase, t);

  return (
    <div style={{ display: 'flex', height: '100%', minHeight: 0 }}>
      <div
        style={{
          width: leftWidth,
          flexShrink: 0,
          display: 'flex',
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
          <Segmented size="small" options={panelOptions} value={panel} onChange={handlePanelChange} block />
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
        style={{ width: 5, flexShrink: 0, cursor: 'col-resize', background: 'var(--border)' }}
      />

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
        onRevert={wb.revert}
        saving={wb.saving}
        saveError={wb.saveError}
        dataSource={dataSource}
        hasChanges={wb.changes.some((c) => c.path === wb.selectedPath)}
        forms={forms}
        decorations={decorations}
        contextMenu={contextMenu}
        isActionFile={selectedIsActionFile}
        fileEditable={selectedEditable}
      />
    </div>
  );
}
