import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { Alert, Button, Segmented, Space, Spin, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { detectLanguage } from '@shared/lib/detectLanguage';
import DiffViewer from './DiffViewer';
import type { InlineCodeThread } from './InlineCodeThreads';
import { revisionContext, sameFile } from '../model/selectionContext';
import FilePreview, { previewKindForPath } from './FilePreview';
import FormArtifactEditor from './FormArtifactEditor';
import { visualRevision } from '../model/designReview';
import type { DesignReviewInteraction } from './designReviewInteraction';
import type { CodeContextMenuContext, CodeDecoration, FileDiffContext, FileSelectionContext, DataSourceAdapter, DiffResult, FileData } from '../model/types';

const { Text } = Typography;
const PATH_ELLIPSIS = '...';

interface ComputedStyleLike {
  font?: string;
  fontStyle?: string;
  fontVariant?: string;
  fontWeight?: string;
  fontSize?: string;
  lineHeight?: string;
  fontFamily?: string;
}

function buildFontShorthand(style: ComputedStyleLike): string {
  if (style.font) return style.font;
  return [
    style.fontStyle,
    style.fontVariant,
    style.fontWeight,
    `${style.fontSize}/${style.lineHeight}`,
    style.fontFamily,
  ]
    .filter(Boolean)
    .join(' ');
}

function formatPathForWidth(
  path: string,
  maxWidth: number,
  measureText: (value: string) => number,
): string {
  if (!path || maxWidth <= 0 || measureText(path) <= maxWidth) {
    return path;
  }

  const normalizedPath = String(path);
  const separators = /[\\/]/;
  const segments = normalizedPath.split(separators);
  const fileName = segments[segments.length - 1] || normalizedPath;

  if (measureText(fileName) > maxWidth) {
    const suffix = `${PATH_ELLIPSIS}${fileName}`;
    if (measureText(suffix) <= maxWidth) {
      return suffix;
    }

    let low = 0;
    let high = fileName.length;
    let best = fileName.slice(-1);
    while (low <= high) {
      const mid = Math.floor((low + high) / 2);
      const candidate = `${PATH_ELLIPSIS}${fileName.slice(-mid)}`;
      if (measureText(candidate) <= maxWidth) {
        best = candidate;
        low = mid + 1;
      } else {
        high = mid - 1;
      }
    }
    return best;
  }

  const separatorIndex = Math.max(
    normalizedPath.lastIndexOf('/'),
    normalizedPath.lastIndexOf('\\'),
  );
  const directory = separatorIndex >= 0 ? normalizedPath.slice(0, separatorIndex) : '';
  const compactFileName = `${PATH_ELLIPSIS}/${fileName}`;

  if (!directory || measureText(compactFileName) > maxWidth) {
    return compactFileName;
  }

  let low = 0;
  let high = directory.length;
  let best = compactFileName;
  while (low <= high) {
    const mid = Math.floor((low + high) / 2);
    const prefix = directory.slice(0, mid);
    const candidate = prefix ? `${prefix}/${PATH_ELLIPSIS}/${fileName}` : compactFileName;
    if (measureText(candidate) <= maxWidth) {
      best = candidate;
      low = mid + 1;
    } else {
      high = mid - 1;
    }
  }

  return best;
}

type ReworkMenuState = { open: false; x: number; y: number; ctx: null } | {
  open: true;
  x: number;
  y: number;
  ctx: CodeContextMenuContext | null;
};

interface ReworkContextMenuProps {
  reworkMenu: ReworkMenuState;
  contextMenu?: (ctx: CodeContextMenuContext) => void;
  onClose: () => void;
  label?: string;
}

/**
 * "Request Rework" popup + click-outside backdrop — вынесено из JSX Source/Diff веток (DRY),
 * т.к. обе вкладки теперь предоставляют идентичное контекстное меню поверх DiffViewer.
 */
function ReworkContextMenu({ reworkMenu, contextMenu, onClose, label }: ReworkContextMenuProps): JSX.Element | null {
  const { t } = useTranslation();
  if (!reworkMenu.open || !contextMenu) return null;
  return (
    <>
      <div
        className="human-gate-rework-context-menu"
        style={{
          position: 'fixed',
          left: reworkMenu.x,
          top: reworkMenu.y,
          zIndex: 1500,
          background: 'var(--surface)',
          border: '1px solid var(--border)',
          borderRadius: 6,
          padding: 6,
          boxShadow: '0 8px 24px rgba(0,0,0,0.16)',
        }}
      >
        <Button
          type="text"
          danger
          onClick={() => {
            onClose();
            if (reworkMenu.ctx) contextMenu(reworkMenu.ctx);
          }}
        >
          {label || t('gate.requestReworkTitle')}
        </Button>
      </div>
      <div onClick={onClose} style={{ position: 'fixed', inset: 0, zIndex: 1400 }} />
    </>
  );
}

type EditMode = 'readonly' | 'direct-save' | 'buffered';
type DiffMode = 'side-by-side' | 'inline' | 'patch';
type ViewMode = 'diff' | 'file';
type ActiveTab = 'diff' | 'source' | 'preview';

export interface FileEditorPaneProps {
  selectedPath?: string | null;
  viewMode: ViewMode;
  viewData?: (DiffResult & FileData) | null;
  viewVersion?: number;
  viewLoading?: boolean;
  viewError?: string;
  diffMode: DiffMode;
  onDiffModeChange: (mode: DiffMode) => void;
  editMode?: EditMode;
  /** Only the Run editor may keep showing a local draft after takeover ends. */
  showReadOnlyDraft?: boolean;
  draftOutdated?: boolean;
  editedContent?: string;
  isDirty?: boolean;
  onEdit?: (value: string | undefined) => void;
  onSave?: () => Promise<boolean> | boolean;
  onRevert?: () => void;
  saving?: boolean;
  saveError?: string;
  dataSource: DataSourceAdapter;
  hasChanges?: boolean;
  forms?: boolean;
  decorations?: CodeDecoration[];
  inlineThreads?: InlineCodeThread[];
  contextMenu?: (ctx: CodeContextMenuContext) => void;
  contextMenuLabel?: string;
  fullFileContextMenuLabel?: string;
  onVisibleDiffContext?: (context: FileDiffContext | null) => void;
  jumpTo?: FileSelectionContext | null;
  isActionFile?: boolean;
  fileEditable?: boolean;
  designReview?: DesignReviewInteraction;
  preferMarkdownPreview?: boolean;
  htmlNavigationPaths?: readonly string[];
  onHtmlNavigate?: (path: string) => void;
}

/**
 * Правый пейн код-поверхности: тумблер Diff | Source | Preview, заголовок с diff-режимом
 * и Save/Revert + просмотрщик/редактор/preview.
 *
 * Перенос frontend/src/components/code/FileEditorPane.jsx — 1:1.
 */
export default function FileEditorPane({
  selectedPath,
  viewMode,
  viewData,
  viewVersion,
  viewLoading = false,
  viewError = '',
  diffMode,
  onDiffModeChange,
  editMode = 'readonly',
  showReadOnlyDraft = false,
  draftOutdated = false,
  editedContent,
  isDirty = false,
  onEdit,
  onSave,
  onRevert,
  saving = false,
  saveError = '',
  dataSource,
  hasChanges = true,
  forms = false,
  decorations,
  inlineThreads,
  contextMenu,
  contextMenuLabel,
  fullFileContextMenuLabel,
  onVisibleDiffContext,
  jumpTo,
  isActionFile = false,
  fileEditable = true,
  designReview,
  preferMarkdownPreview = false,
  htmlNavigationPaths,
  onHtmlNavigate,
}: FileEditorPaneProps): JSX.Element {
  const { t } = useTranslation();
  const editable = editMode !== 'readonly' && fileEditable;
  const visibleDirty = isDirty && (editable || showReadOnlyDraft);
  const isFormRecord = forms && !!viewData?.isForm;
  const showFormEditor = isFormRecord && !!selectedPath && !viewLoading && !viewError;
  const detectedLanguage = detectLanguage(selectedPath);
  const language = detectedLanguage === 'plaintext' ? viewData?.language ?? detectedLanguage : detectedLanguage;
  const previewKind = previewKindForPath(selectedPath);
  const canPreview = !isFormRecord && !!previewKind
    && (previewKind !== 'html' || !(viewData?.deleted || viewData?.too_large || viewData?.is_binary));
  const canDiff = !isFormRecord && !!hasChanges && !!selectedPath;
  const [reworkMenu, setReworkMenu] = useState<ReworkMenuState>({
    open: false,
    x: 0,
    y: 0,
    ctx: null,
  });

  // Файл, ждущий действия и редактируемый, всегда открываем в Source (чтобы сразу редактировать).
  const openEditable = editable && isActionFile && !isFormRecord;
  // Визуальные форматы (mermaid .mmd, .dbml, изображения svg/png/jpeg) открываем сразу в Preview —
  // их редко смотрят как исходник/дифф. Markdown исключён: его чаще читают как текст/дифф. Для
  // action-файла Preview не навязываем (нужно редактировать).
  const previewFirst = canPreview && (previewKind !== 'markdown' || preferMarkdownPreview) && !openEditable;

  const defaultTab: ActiveTab = openEditable
    ? 'source'
    : previewFirst
      ? 'preview'
      : viewMode === 'diff' && canDiff
        ? 'diff'
        : 'source';
  const [activeTab, setActiveTab] = useState<ActiveTab>(defaultTab);
  const designFocus = designReview?.focus;
  const handledDesignFocus = useRef<string>();
  useEffect(() => {
    if (!designFocus || !selectedPath || handledDesignFocus.current === designFocus.requestId) return;
    const source = designFocus.target.revision;
    const selected = visualRevision(viewData, dataSource.sourceKey);
    if (!selected || (source.contextType === 'RUN_ARTIFACT'
      ? selected.contextType !== 'RUN_ARTIFACT' || selected.artifactContext.workspace_path !== source.artifactContext.workspace_path
      : selected.contextType === 'RUN_ARTIFACT' || selected.repositoryAlias !== source.repositoryAlias || selected.filePath !== source.filePath)) return;
    handledDesignFocus.current = designFocus.requestId;
    setActiveTab('preview');
  }, [designFocus, selectedPath, viewData, dataSource.sourceKey]);
  const [formView, setFormView] = useState<{ path?: string | null; tab: 'form' | 'json' }>();
  const formTab = formView?.path === selectedPath ? formView?.tab ?? 'form' : 'form';

  // Tracks the previous selectedPath/viewMode so the effect below can tell a real *transition*
  // (new file opened, or parent explicitly flipped viewMode) apart from an unrelated re-render
  // that merely recomputes canDiff/canPreview (e.g. polling refreshes `hasChanges`). Only a
  // transition should pull activeTab onto viewMode; a stable viewMode must never override a
  // manual Preview/Source selection made by the user.
  const prevSelectedPathRef = useRef<string | null | undefined>(selectedPath);
  const prevViewModeRef = useRef<ViewMode>(viewMode);
  const pathContainerRef = useRef<HTMLDivElement | null>(null);
  const [displayPath, setDisplayPath] = useState(selectedPath || '—');

  useEffect(() => {
    const pathChanged = selectedPath !== prevSelectedPathRef.current;
    const viewModeChanged = viewMode !== prevViewModeRef.current;

    if (pathChanged || viewModeChanged) {
      // Real transition (new file selected, and/or parent-driven viewMode changed): follow the
      // same default-tab rule as initial mount (preview-first for visual formats, else viewMode).
      setActiveTab(defaultTab);
    } else if (activeTab === 'diff' && !canDiff) {
      // No transition — only invalidate the current tab if it became unavailable.
      setActiveTab('source');
    } else if (activeTab === 'preview' && !canPreview) {
      setActiveTab('source');
    }

    prevSelectedPathRef.current = selectedPath;
    prevViewModeRef.current = viewMode;
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [selectedPath, viewMode, canDiff, canPreview]);

  const showEditActions = editable && (isFormRecord || activeTab === 'source') && !!selectedPath;

  useLayoutEffect(() => {
    const node = pathContainerRef.current;
    if (!node) {
      setDisplayPath(selectedPath || '—');
      return undefined;
    }

    let frameId: number | null = null;
    const canvas = document.createElement('canvas');
    const context = canvas.getContext('2d');

    const recalculate = () => {
      if (!selectedPath || !context || !pathContainerRef.current) {
        setDisplayPath(selectedPath || '—');
        return;
      }

      const containerNode = pathContainerRef.current;
      const textNode = (containerNode.firstElementChild as HTMLElement) || containerNode;
      const availableWidth = containerNode.clientWidth;
      if (availableWidth <= 0) {
        setDisplayPath(selectedPath);
        return;
      }

      context.font = buildFontShorthand(window.getComputedStyle(textNode) as unknown as ComputedStyleLike);
      const measureText = (value: string) => context.measureText(value).width;
      setDisplayPath(formatPathForWidth(selectedPath, availableWidth, measureText));
    };

    const scheduleRecalculate = () => {
      if (frameId !== null) {
        cancelAnimationFrame(frameId);
      }
      frameId = requestAnimationFrame(() => {
        frameId = null;
        recalculate();
      });
    };

    scheduleRecalculate();

    let observer: ResizeObserver | undefined;
    if (typeof ResizeObserver !== 'undefined') {
      observer = new ResizeObserver(scheduleRecalculate);
      observer.observe(node);
    }
    window.addEventListener('resize', scheduleRecalculate);

    return () => {
      if (frameId !== null) {
        cancelAnimationFrame(frameId);
      }
      observer?.disconnect();
      window.removeEventListener('resize', scheduleRecalculate);
    };
  }, [selectedPath, activeTab, diffMode, showEditActions, canDiff, showFormEditor]);

  const metadata = useMemo(() => revisionContext(viewData), [viewData]);
  const fileDiscussionCount = inlineThreads?.filter(thread => sameFile(thread.context, metadata)).length ?? 0;
  const handledJump = useRef<FileSelectionContext | null>(null);
  useEffect(() => {
    // An accepted discussion click is explicit navigation, even to the already open file.
    // Consume it once after loading so polling never overrides a later manual tab selection.
    if (!jumpTo || handledJump.current === jumpTo || viewLoading || (!canDiff && !isFormRecord && jumpTo.contextType !== 'RUN_ARTIFACT')
        || !sameFile(jumpTo, metadata)) return;
    handledJump.current = jumpTo;
    setActiveTab(isFormRecord || jumpTo.contextType === 'RUN_ARTIFACT' ? 'source' : 'diff');
    if (isFormRecord) setFormView({ path: selectedPath, tab: 'json' });
  }, [jumpTo, metadata, viewLoading, canDiff, isFormRecord, selectedPath]);
  const visibleContext = useMemo<FileDiffContext | null>(() => {
    if (!metadata || !selectedPath || viewLoading || viewError || (isFormRecord && formTab !== 'json') || activeTab === 'preview'
        || (activeTab === 'diff' && (diffMode === 'patch' || (!viewData?.patch && !visibleDirty
          && (viewData?.original_content ?? '') === (viewData?.modified_content ?? '')))) || viewData?.is_binary || viewData?.too_large || viewData?.deleted) return null;
    return { ...metadata, originalContent: viewData?.original_content ?? '',
      modifiedContent: visibleDirty ? editedContent ?? '' : viewData?.content ?? viewData?.modified_content ?? '',
      visibleSides: activeTab === 'source' ? ['HEAD'] : ['BASE', 'HEAD'] };
  }, [metadata, selectedPath, viewLoading, viewError, isFormRecord, formTab, activeTab, diffMode, viewData, visibleDirty, editedContent]);
  useEffect(() => {
    onVisibleDiffContext?.(visibleContext);
    return () => onVisibleDiffContext?.(null);
  }, [onVisibleDiffContext, visibleContext]);

  const tabOptions: Array<{ label: string; value: ActiveTab }> = [];
  if (canDiff) tabOptions.push({ label: t('code.tabDiff'), value: 'diff' });
  tabOptions.push({ label: t('code.tabSource'), value: 'source' });
  if (canPreview) tabOptions.push({ label: t('code.tabPreview'), value: 'preview' });
  // Save имеет смысл только когда data source умеет писать на диск (direct-save). В buffered-режиме
  // (гейт) правки авто-копятся в буфере и уходят на «Submit input» — отдельная кнопка Save там
  // ничего не делала и только путала; оставляем Revert (сброс правок файла) + подсказку.
  const canSave = editMode === 'direct-save';

  // Паритет с удалённым монолитом (HumanGatePanel): контекстное меню "Request Rework" должно
  // закрываться не только по клику на overlay, но и по скроллу где угодно на странице (capture),
  // иначе меню "плавает" оторванным от курсора при скролле списка файлов/диффа.
  useEffect(() => {
    if (!reworkMenu.open) {
      return undefined;
    }
    const close = () => setReworkMenu({ open: false, x: 0, y: 0, ctx: null });
    window.addEventListener('scroll', close, true);
    return () => {
      window.removeEventListener('scroll', close, true);
    };
  }, [reworkMenu.open]);

  const renderSourceEditor = (onChange?: (value: string | undefined) => void) => (
    <div style={{ position: 'relative', height: '100%' }}>
      <DiffViewer
        mode="file"
        viewKey={selectedPath || undefined}
        viewVersion={viewVersion}
        language={language}
        content={visibleDirty ? (editedContent ?? '') : (viewData?.content ?? viewData?.modified_content ?? null)}
        readOnly={!editable}
        onChange={onChange}
        binary={!!viewData?.is_binary}
        tooLarge={!!viewData?.too_large}
        deleted={!!viewData?.deleted}
        decorations={decorations}
        inlineThreads={inlineThreads}
        revisionContext={metadata}
        jumpTo={jumpTo}
        onContextMenu={
          contextMenu
            ? (ctx) => {
                if ((contextMenuLabel || fullFileContextMenuLabel) && (ctx.selectedText
                  ? !contextMenuLabel || visibleDirty || !ctx.selectionContext : !fullFileContextMenuLabel)) return;
                setReworkMenu({ open: true, x: ctx.x, y: ctx.y, ctx: { ...ctx, path: selectedPath || '' } });
              }
            : undefined
        }
      />
      <ReworkContextMenu
        reworkMenu={reworkMenu}
        label={reworkMenu.ctx?.selectedText ? contextMenuLabel : fullFileContextMenuLabel}
        contextMenu={contextMenu}
        onClose={() => setReworkMenu({ open: false, x: 0, y: 0, ctx: null })}
      />
    </div>
  );

  const renderToolbar = (formViewSwitch?: ReactNode) => (
      <div
        style={{
          padding: '6px 10px',
          borderBottom: '1px solid var(--border)',
          display: 'flex',
          alignItems: 'center',
          flexShrink: 0,
          gap: 12,
        }}
      >
        <div ref={pathContainerRef} style={{ flex: 1, minWidth: 0, overflow: 'hidden' }}>
          <Text
            className="mono"
            title={selectedPath || ''}
            style={{ display: 'block', minWidth: 0, fontSize: 12, whiteSpace: 'nowrap', overflow: 'hidden' }}
          >
            {displayPath}
          </Text>
        </div>
        {selectedPath && tabOptions.length > 1 && (
          <Segmented size="small" value={activeTab} onChange={setActiveTab} options={tabOptions} />
        )}
        {activeTab === 'diff' && selectedPath && (
          <Segmented
            size="small"
            value={diffMode}
            onChange={onDiffModeChange}
            options={[
              { label: t('code.diffSideBySide'), value: 'side-by-side' },
              { label: t('code.diffInline'), value: 'inline' },
              { label: t('code.diffPatch'), value: 'patch' },
            ]}
          />
        )}
        {showEditActions && (onRevert || canSave || saveError || visibleDirty) && (
          <Space size={6}>
            {saveError && <Text type="danger" style={{ fontSize: 12 }}>{saveError}</Text>}
            {!canSave && visibleDirty && (
              <Text type="secondary" style={{ fontSize: 12 }}>{t('code.editsAppliedOnSubmit')}</Text>
            )}
            {onRevert && <Button size="small" onClick={onRevert} disabled={!visibleDirty || saving}>{t('code.revertBtn')}</Button>}
            {canSave && (
              <Button size="small" type="primary" onClick={onSave} disabled={!visibleDirty} loading={saving}>
                {t('common.save')}
              </Button>
            )}
          </Space>
        )}
        {formViewSwitch}
      </div>
  );

  return (
    <div style={{ flex: 1, minWidth: 0, minHeight: 0, display: 'flex', flexDirection: 'column' }}>
      {visibleDirty && draftOutdated && <div role="alert" style={{ padding: 8 }}>{t('simpleRun.draftOutdated')}</div>}
      {visibleDirty && !editable && <div role="note" style={{ padding: 8 }}>{t('simpleRun.readOnlyDraft')}</div>}
      {!showFormEditor && renderToolbar()}
      <div style={{ flex: 1, minHeight: 0, minWidth: 0, position: 'relative',
        overflow: activeTab === 'preview' && previewKind !== 'html' && previewKind !== 'svg' && previewKind !== 'image' ? 'auto' : 'hidden' }}>
        {!selectedPath ? (
          <DiffViewer mode="file" content={null} emptyText={t('code.selectFileToViewChanges')} />
        ) : viewLoading ? (
          <div role="status" style={{ height: '100%', display: 'grid', placeItems: 'center' }}>
            <Space direction="vertical" align="center">
              <Spin />
              <Text type="secondary">{t('common.loading')}</Text>
            </Space>
          </div>
        ) : viewError ? (
          <div style={{ padding: 16 }}>
            <Alert
              type="error"
              showIcon
              message={t('code.failedToLoadFile')}
              description={viewError}
            />
          </div>
        ) : isFormRecord ? (
          <FormArtifactEditor
            content={visibleDirty ? (editedContent ?? '') : (viewData?.content ?? '')}
            onChange={editable ? onEdit : undefined}
            readOnly={!editable}
            tab={formTab}
            onTabChange={tab => setFormView({ path: selectedPath, tab })}
            discussionCount={fileDiscussionCount}
            renderToolbar={renderToolbar}
            renderJsonEditor={onChange => renderSourceEditor(editable ? onChange : undefined)}
          />
        ) : activeTab === 'preview' && (previewKind === 'html' || previewKind === 'svg') ? (
          <div style={{ position: 'absolute', inset: 0, minHeight: 0 }}>
            <FilePreview path={selectedPath} dataSource={dataSource}
              content={visibleDirty ? editedContent : viewData?.content ?? viewData?.modified_content}
              repositoryAlias={viewData?.repository_alias} revision={visibleDirty || viewData?.too_large || viewData?.is_binary || viewData?.deleted ? undefined : visualRevision(viewData, dataSource.sourceKey)}
              workingTree={viewData?.is_working_tree} interaction={designReview} navigationPaths={htmlNavigationPaths} onSelectPath={onHtmlNavigate} />
          </div>
        ) : activeTab === 'preview' && previewKind === 'image' ? (
          <div style={{ position: 'absolute', inset: 0, boxSizing: 'border-box', minHeight: 0, minWidth: 0, padding: 12,
            display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
            <FilePreview path={selectedPath} dataSource={dataSource} />
          </div>
        ) : activeTab === 'preview' ? (
          <div style={{ padding: 12 }}>
            <FilePreview path={selectedPath} dataSource={dataSource}
              content={visibleDirty ? editedContent : viewData?.content ?? viewData?.modified_content} />
          </div>
        ) : activeTab === 'source' ? (
          renderSourceEditor(editable ? onEdit : undefined)
        ) : (
          // Diff-вкладка (гейт human_approval открывает файлы через openDiff → viewMode='diff' →
          // эта вкладка активна ПО УМОЛЧАНИЮ) — декорации/контекстное меню должны быть доступны
          // здесь так же, как на Source, иначе ревьюер на дефолтной вкладке не видит rework-маркеры
          // и не может добавить rework-запрос без ручного переключения на Source (регресс).
          <div style={{ position: 'relative', height: '100%' }}>
            <DiffViewer
              mode="diff"
              viewKey={selectedPath}
              viewVersion={viewVersion}
              diffMode={diffMode}
              language={language}
              // Когда есть несохранённые правки (buffered/direct-save), дифф должен считаться от
              // отредактированного буфера, а не от серверного modified_content — иначе Diff-вкладка
              // расходится с тем, что показывает Source. Серверный patch при этом устаревает, поэтому
              // в patch-режиме его не показываем (side-by-side/inline пересчитываются Monaco сами).
              patch={visibleDirty ? undefined : viewData?.patch}
              originalContent={viewData?.original_content}
              modifiedContent={visibleDirty ? editedContent ?? '' : viewData?.modified_content}
              binary={!!viewData?.is_binary}
              tooLarge={!!viewData?.too_large}
              deleted={!!viewData?.deleted}
              decorations={decorations}
              inlineThreads={inlineThreads}
              revisionContext={metadata}
              jumpTo={jumpTo}
              onContextMenu={
                contextMenu
                  ? (ctx) => {
                      if ((contextMenuLabel || fullFileContextMenuLabel) && (ctx.selectedText
                        ? !contextMenuLabel || visibleDirty || !ctx.selectionContext : !fullFileContextMenuLabel)) return;
                      setReworkMenu({
                        open: true,
                        x: ctx.x,
                        y: ctx.y,
                        ctx: { ...ctx, path: selectedPath },
                      });
                    }
                  : undefined
              }
            />
            <ReworkContextMenu
              reworkMenu={reworkMenu}
              label={reworkMenu.ctx?.selectedText ? contextMenuLabel : fullFileContextMenuLabel}
              contextMenu={contextMenu}
              onClose={() => setReworkMenu({ open: false, x: 0, y: 0, ctx: null })}
            />
          </div>
        )}
      </div>
    </div>
  );
}
