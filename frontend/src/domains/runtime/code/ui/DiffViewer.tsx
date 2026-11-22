import { useCallback, useEffect, useLayoutEffect, useRef } from 'react';
import { Empty } from 'antd';
import { useTranslation } from 'react-i18next';
import { MonacoEditor as Editor, MonacoDiffEditor as DiffEditor } from '@shared/ui/MonacoEditor';
import type * as MonacoTypes from 'monaco-editor';
import {
  configureMonacoThemes,
  getMonacoThemeName,
  useThemeMode,
} from '@shared/index';
import type { CodeContextMenuContext, CodeDecoration, CodeRevisionContext, CodeSelectionContext } from '../model/types';
import { matchesRevision } from '../model/selectionContext';
import { useInlineCodeThreads, type InlineCodeThread, type InlineCodeThreadAnchor } from './InlineCodeThreads';

type EditorConstructionOptions = MonacoTypes.editor.IStandaloneEditorConstructionOptions;
type DiffEditorConstructionOptions = MonacoTypes.editor.IDiffEditorConstructionOptions;

const READONLY_OPTIONS = {
  readOnly: true,
  contextmenu: false,
  minimap: { enabled: false },
  wordWrap: 'off' as const,
  automaticLayout: true,
  scrollBeyondLastLine: false,
  glyphMargin: false,
};

interface PlaceholderProps {
  text: string;
}

function Placeholder({ text }: PlaceholderProps): JSX.Element {
  return (
    <div style={{ display: 'grid', placeItems: 'center', height: '100%' }}>
      <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={text} />
    </div>
  );
}

/**
 * Shared read-only code viewer used by the run code editor (and reusable by gate review).
 * Перенос frontend/src/components/code/DiffViewer.jsx — 1:1. Рендерит Monaco diff
 * (side-by-side / inline), сырой patch или single-file, с заглушками для binary /
 * too-large / empty. Контракт сохранён дословно (className, структура, тексты).
 */
export interface DiffViewerProps {
  mode?: 'diff' | 'file';
  viewKey?: string;
  viewVersion?: number;
  diffMode?: 'side-by-side' | 'inline' | 'patch';
  language?: string;
  patch?: string;
  originalContent?: string;
  modifiedContent?: string;
  content?: string | null;
  binary?: boolean;
  tooLarge?: boolean;
  deleted?: boolean;
  emptyText?: string | null;
  readOnly?: boolean;
  onChange?: (value: string | undefined) => void;
  decorations?: CodeDecoration[];
  inlineThreads?: InlineCodeThread[];
  revisionContext?: CodeRevisionContext;
  jumpTo?: CodeSelectionContext | null;
  onContextMenu?: (ctx: CodeContextMenuContext) => void;
}

export default function DiffViewer({
  mode = 'diff',
  viewKey,
  viewVersion,
  diffMode = 'side-by-side',
  language,
  patch,
  originalContent,
  modifiedContent,
  content,
  binary = false,
  tooLarge = false,
  deleted = false,
  emptyText,
  readOnly = true,
  onChange,
  decorations,
  inlineThreads,
  revisionContext,
  jumpTo,
  onContextMenu,
}: DiffViewerProps): JSX.Element {
  const { t } = useTranslation();
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const resolvedEmptyText = emptyText ?? t('code.selectFileToView');
  const diffEditorRef = useRef<MonacoTypes.editor.IStandaloneDiffEditor | null>(null);
  const editorRef = useRef<MonacoTypes.editor.IStandaloneCodeEditor | null>(null);
  const sideEditors = useRef<Partial<Record<'BASE' | 'HEAD', MonacoTypes.editor.IStandaloneCodeEditor>>>({});
  const subscriptions = useRef<MonacoTypes.IDisposable[]>([]);
  const decorationIds = useRef<Record<'BASE' | 'HEAD', string[]>>({ BASE: [], HEAD: [] });
  const live = useRef({ decorations, revisionContext, jumpTo, onContextMenu });
  live.current = { decorations, revisionContext, jumpTo, onContextMenu };
  const viewStateOwnerRef = useRef<{
    saveViewState?: () => unknown;
    restoreViewState?: (state: unknown) => void;
  } | null>(null);
  const pendingViewStateRef = useRef<{ owner: NonNullable<typeof viewStateOwnerRef.current>; state: unknown } | null>(null);
  const previousViewRef = useRef({
    mode,
    viewKey,
    diffMode,
    viewVersion,
  });
  const hasRetainedThreads = inlineThreads?.some(thread => thread.retainOnChange
    && thread.context.repositoryAlias === revisionContext?.repositoryAlias
    && thread.context.filePath === revisionContext?.filePath);
  const showsEditor = !binary && !tooLarge && !deleted &&
    (mode === 'file' ? content != null :
      diffMode !== 'patch' && (!!patch || (originalContent || '') !== (modifiedContent || '') || !!hasRetainedThreads));

  // @monaco-editor/react при изменении controlled value вызывает setValue. Перед
  // этим пассивным effect сохраняем view state, а сразу после него восстанавливаем
  // scroll/cursor/selection. При переходе на другой файл view state не переносим.
  useLayoutEffect(() => {
    const previous = previousViewRef.current;
    const sameEditor =
      previous.mode === mode &&
      previous.viewKey === viewKey &&
      previous.diffMode === diffMode;
    const contentChanged = previous.viewVersion !== viewVersion;
    previousViewRef.current = {
      mode,
      viewKey,
      diffMode,
      viewVersion,
    };
    if (!showsEditor) {
      viewStateOwnerRef.current = null;
      pendingViewStateRef.current = null;
      return;
    }
    if (!sameEditor || !contentChanged) return;

    const owner = viewStateOwnerRef.current;
    const viewState = owner?.saveViewState?.();
    if (!owner || typeof owner.restoreViewState !== 'function' || viewState == null) return;
    pendingViewStateRef.current = { owner, state: viewState };
  }, [diffMode, mode, viewKey, viewVersion, showsEditor]);

  useEffect(() => {
    const pending = pendingViewStateRef.current;
    pendingViewStateRef.current = null;
    if (pending && viewStateOwnerRef.current === pending.owner) {
      pending.owner.restoreViewState?.(pending.state);
    }
  }, [diffMode, mode, viewKey, viewVersion]);

  const matchesModel = (context: CodeSelectionContext, side: 'BASE' | 'HEAD', editor: MonacoTypes.editor.IStandaloneCodeEditor) => {
    if (context.diffSide !== side || !matchesRevision(context, live.current.revisionContext)) return false;
    try {
      const model = editor.getModel();
      if (!model || model.isDisposed?.()) return false;
      const range = model.validateRange?.(context.range) ?? context.range;
      if (range.startLineNumber !== context.range.startLineNumber || range.startColumn !== context.range.startColumn
          || range.endLineNumber !== context.range.endLineNumber || range.endColumn !== context.range.endColumn) return false;
      return model.getValueInRange(context.range) === context.selectedText;
    } catch { return false; }
  };
  const resolveThreadAnchor = (thread: InlineCodeThread, side: 'BASE' | 'HEAD', editor: MonacoTypes.editor.IStandaloneCodeEditor): InlineCodeThreadAnchor | null => {
    const context = thread.context;
    if (matchesModel(context, side, editor)) return { context, outdated: false };
    const current = live.current.revisionContext;
    if (!thread.retainOnChange || context.diffSide !== side || !current
        || context.repositoryAlias !== current.repositoryAlias || context.filePath !== current.filePath) return null;
    try {
      const model = editor.getModel();
      if (!model || model.isDisposed()) return null;
      // Keep the saved coordinates and snippet intact. Only the display anchor is
      // clamped if the original line no longer exists in this version of the file.
      return { context: { ...context, range: model.validateRange(context.range) }, outdated: true };
    } catch { return null; }
  };
  const { refreshThreads, removeThreadZones, threadPortals } = useInlineCodeThreads(
    inlineThreads, showsEditor, sideEditors, resolveThreadAnchor, (context, editor) => {
      if (mode !== 'diff' || diffMode !== 'inline' || context.diffSide !== 'BASE') {
        return { editor, afterLineNumber: context.range.endLineNumber };
      }
      // Inline Monaco hides its original editor. Validate on BASE, then place the
      // discussion after the corresponding visible hunk in the modified editor.
      // Original inline rows live inside one Monaco-owned zone; public view zones
      // cannot split it. Show exact BASE text and line range at this hunk placement.
      const changes = diffEditorRef.current?.getLineChanges?.();
      const head = sideEditors.current.HEAD;
      if (!changes || !head) return null;
      const line = context.range.endLineNumber;
      let offset = 0;
      for (const change of changes) {
        if (change.originalEndLineNumber === 0) {
          if (line > change.originalStartLineNumber) offset += change.modifiedEndLineNumber - change.modifiedStartLineNumber + 1;
          continue;
        }
        if (line < change.originalStartLineNumber) break;
        if (line <= change.originalEndLineNumber) return { editor: head,
          afterLineNumber: change.modifiedEndLineNumber || change.modifiedStartLineNumber, showOriginalContext: true };
        offset = (change.modifiedEndLineNumber || change.modifiedStartLineNumber) - change.originalEndLineNumber;
      }
      return { editor: head, afterLineNumber: Math.max(0, line + offset), showOriginalContext: true };
    },
  );
  useEffect(() => { refreshThreads(); }, [refreshThreads, inlineThreads, revisionContext, mode, diffMode,
    viewKey, showsEditor, content, originalContent, modifiedContent]);
  const applyDecorations = useCallback(() => {
    for (const side of ['BASE', 'HEAD'] as const) {
      const editor = sideEditors.current[side];
      if (!editor?.getModel || !editor.deltaDecorations) continue;
      try {
        const model = editor.getModel();
        if (!model || model.isDisposed?.()) continue;
        const list = (live.current.decorations ?? []).filter((deco) => deco.context
          ? matchesModel(deco.context, side, editor) : side === 'HEAD');
        decorationIds.current[side] = editor.deltaDecorations(decorationIds.current[side], list.map((deco) => ({
          range: deco.context?.range ?? { startLineNumber: deco.startLineNumber || 1, startColumn: 1,
            endLineNumber: deco.startLineNumber || 1, endColumn: 1 },
          options: { isWholeLine: true, linesDecorationsClassName: 'human-gate-rework-marker-line',
            glyphMarginClassName: 'human-gate-rework-marker-glyph', glyphMarginHoverMessage: { value: deco.message || '' } },
        })));
      } catch { /* Monaco can dispose a model during layout. */ }
    }
  }, []);
  const applyJump = useCallback(() => {
    const context = live.current.jumpTo;
    const editor = context && sideEditors.current[context.diffSide];
    if (context && editor && matchesModel(context, context.diffSide, editor)) {
      editor.setSelection(context.range); editor.revealRangeInCenter(context.range); editor.focus();
    }
  }, []);
  useEffect(() => { applyDecorations(); }, [applyDecorations, decorations, revisionContext, content, originalContent, modifiedContent]);
  useEffect(() => { applyJump(); }, [applyJump, jumpTo]);

  const emitContext = (editor: MonacoTypes.editor.IStandaloneCodeEditor | null, side: 'BASE' | 'HEAD', x: number, y: number) => {
    const callback = live.current.onContextMenu;
    if (!callback) return;
    const selection = editor?.getSelection?.();
    const model = editor?.getModel?.();
    const range = selection && !selection.isEmpty() ? { startLineNumber: selection.startLineNumber,
      startColumn: selection.startColumn, endLineNumber: selection.endLineNumber, endColumn: selection.endColumn } : null;
    const selectedText = range && model ? model.getValueInRange(range) : '';
    const metadata = live.current.revisionContext;
    callback({ selectedText, range, x, y, ...(metadata && range && selectedText
      ? { selectionContext: { ...metadata, diffSide: side, range, selectedText } } : {}) });
  };
  const bindSide = (editor: MonacoTypes.editor.IStandaloneCodeEditor | null, side: 'BASE' | 'HEAD') => {
    if (!editor) return;
    sideEditors.current[side] = editor;
    const refresh = () => { applyDecorations(); refreshThreads(); applyJump(); };
    if (editor.onDidChangeModel) subscriptions.current.push(editor.onDidChangeModel(() => { applyDecorations(); refreshThreads(true); applyJump(); }));
    if (editor.onDidChangeModelContent) subscriptions.current.push(editor.onDidChangeModelContent(refresh));
    if (typeof editor.onContextMenu === 'function') subscriptions.current.push(editor.onContextMenu((event) => {
      if (!live.current.onContextMenu) return;
      event.event.preventDefault();
      emitContext(editor, side, event.event.posx, event.event.posy);
    }));
  };
  const clearEditors = useCallback(() => {
    removeThreadZones();
    subscriptions.current.forEach((subscription) => subscription.dispose()); subscriptions.current = [];
    for (const side of ['BASE', 'HEAD'] as const) {
      const editor = sideEditors.current[side];
      try { if (editor?.getModel?.() && !editor.getModel()?.isDisposed?.()) editor.deltaDecorations?.(decorationIds.current[side], []); }
      catch { /* Transient disposed model. */ }
    }
    sideEditors.current = {}; decorationIds.current = { BASE: [], HEAD: [] };
    diffEditorRef.current = null; editorRef.current = null; viewStateOwnerRef.current = null; pendingViewStateRef.current = null;
  }, [removeThreadZones]);
  useEffect(() => clearEditors, [clearEditors]);
  useEffect(() => { if (!showsEditor) clearEditors(); }, [showsEditor, clearEditors]);
  // Native wrapper fallback for viewers without Monaco's event port. Real diff events always identify their own side.
  const handleEditorContextMenu = (event: React.MouseEvent) => {
    if (typeof editorRef.current?.onContextMenu === 'function' || !onContextMenu) return;
    event.preventDefault(); emitContext(editorRef.current, 'HEAD', event.clientX, event.clientY);
  };

  if (binary) {
    return <Placeholder text={t('code.binaryNoPreview')} />;
  }
  if (tooLarge) {
    return <Placeholder text={t('code.fileTooLarge')} />;
  }
  if (deleted) {
    return <Placeholder text={t('code.fileDeletedNoHistory')} />;
  }

  // Гейт-возможности (декорации и/или контекстное меню) — общий флаг для file- и diff-режима,
  // определяет glyphMargin/contextmenu-опции Monaco. По умолчанию (без пропов) — false, поведение
  // вкладки Code (Diff/Preview/Patch, обычный Source) не меняется.
  const hasGateCapabilities =
    !!onContextMenu || (Array.isArray(decorations) && decorations.length > 0);

  if (mode === 'file') {
    if (content == null) {
      return <Placeholder text={resolvedEmptyText} />;
    }
    return (
      <div
        style={{ height: '100%' }}
        {...(onContextMenu ? { onContextMenu: handleEditorContextMenu } : {})}
      >
        <Editor
          height="100%"
          beforeMount={configureMonacoThemes}
          theme={monacoTheme}
          language={language || 'plaintext'}
          value={content}
          onChange={onChange}
          onMount={(editorInstance) => {
            clearEditors();
            editorRef.current = editorInstance;
            bindSide(editorInstance, 'HEAD');
            viewStateOwnerRef.current = editorInstance as unknown as {
              saveViewState: () => unknown;
              restoreViewState: (state: unknown) => void;
            };
            applyDecorations();
            applyJump();
            refreshThreads();
          }}
          options={{
            ...READONLY_OPTIONS,
            readOnly,
            contextmenu: onContextMenu ? false : READONLY_OPTIONS.contextmenu,
            glyphMargin: hasGateCapabilities ? true : READONLY_OPTIONS.glyphMargin,
          } as EditorConstructionOptions}
        />
        {threadPortals}
      </div>
    );
  }

  if (diffMode === 'patch') {
    if (!patch) {
      return <Placeholder text={t('code.noTextualDiff')} />;
    }
    return (
      <pre className="hg-patch-content" style={{ margin: 0, padding: 12, overflow: 'auto', height: '100%' }}>
        {patch}
      </pre>
    );
  }

  if (!patch && (originalContent || '') === (modifiedContent || '') && !hasRetainedThreads) {
    return <Placeholder text={t('code.noChangesInFile')} />;
  }

  // Each Monaco side owns its selection, model, event subscription and decorations.
  return (
    <div
      style={{ height: '100%' }}
      {...(onContextMenu ? { onContextMenu: handleEditorContextMenu } : {})}
    >
      <DiffEditor
        height="100%"
        beforeMount={configureMonacoThemes}
        theme={monacoTheme}
        original={originalContent || ''}
        modified={modifiedContent || ''}
        language={language || 'plaintext'}
        // @monaco-editor/react@4.7 в своём cleanup диспозит TextModel'и ДО диспоза виджета
        // (original.dispose(); modified.dispose(); затем diffEditor.dispose()), из-за чего Monaco
        // кидает "TextModel got disposed before DiffEditorWidget model got reset" при каждом
        // размонтировании DiffEditor (переключение с diff-файла на форму/preview/пустой выбор).
        // keepCurrentModel заставляет библиотеку НЕ диспозить модели — виджет закрывается штатно,
        // ошибка исчезает. Модели создаются заново на каждый маунт (контент всегда актуален), так что
        // единственная плата — их удержание в реестре Monaco до перезагрузки страницы.
        keepCurrentOriginalModel
        keepCurrentModifiedModel
        onMount={(diffEditorInstance) => {
          const inst = diffEditorInstance as MonacoTypes.editor.IStandaloneDiffEditor;
          const modifiedEditor = typeof inst?.getModifiedEditor === 'function' ? inst.getModifiedEditor() : null;
          clearEditors();
          diffEditorRef.current = inst;
          if (inst.onDidUpdateDiff) subscriptions.current.push(inst.onDidUpdateDiff(() => refreshThreads()));
          editorRef.current = modifiedEditor;
          bindSide(typeof inst.getOriginalEditor === 'function' ? inst.getOriginalEditor() : null, 'BASE');
          bindSide(modifiedEditor, 'HEAD');
          viewStateOwnerRef.current = inst as unknown as {
            saveViewState: () => unknown;
            restoreViewState: (state: unknown) => void;
          };
          applyDecorations();
          applyJump();
          refreshThreads();
        }}
        options={{
          ...READONLY_OPTIONS,
          renderSideBySide: diffMode === 'side-by-side',
          // The read-only diff has no revert actions, and a pending menu update can race with disposal.
          renderGutterMenu: false,
          useInlineViewWhenSpaceIsLimited: false,
          ignoreTrimWhitespace: false,
          contextmenu: onContextMenu ? false : READONLY_OPTIONS.contextmenu,
          glyphMargin: hasGateCapabilities ? true : READONLY_OPTIONS.glyphMargin,
        } as DiffEditorConstructionOptions}
      />
      {threadPortals}
    </div>
  );
}
