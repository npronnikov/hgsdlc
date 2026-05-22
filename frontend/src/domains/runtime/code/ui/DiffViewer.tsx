import { useCallback, useEffect, useLayoutEffect, useRef } from 'react';
import { Empty } from 'antd';
import { useTranslation } from 'react-i18next';
import Editor, { DiffEditor } from '@monaco-editor/react';
import type * as MonacoTypes from 'monaco-editor';
import {
  configureMonacoThemes,
  getMonacoThemeName,
  useThemeMode,
} from '@shared/index';
import type { CodeContextMenuContext, CodeDecoration } from '../model/types';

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
  onContextMenu,
}: DiffViewerProps): JSX.Element {
  const { t } = useTranslation();
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const resolvedEmptyText = emptyText ?? t('code.selectFileToView');
  // file-режим (Editor) держит редактор напрямую в editorRef; diff-режим (DiffEditor) держит
  // ту же ссылку, но указывающую на МОДИФИЦИРОВАННУЮ панель (getModifiedEditor()) — так декорации
  // и right-click-выделение применяются к правой (modified) стороне диффа, паритет с удалённым
  // монолитом HumanGatePanel (modifiedEditorRef.current = editorInstance.getModifiedEditor()).
  const editorRef = useRef<MonacoTypes.editor.IStandaloneCodeEditor | null>(null);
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
  const showsEditor = !binary && !tooLarge && !deleted &&
    (mode === 'file' ? content != null :
      diffMode !== 'patch' && (!!patch || (originalContent || '') !== (modifiedContent || '')));
  const decorationIdsRef = useRef<string[]>([]);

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

  // Общая логика применения декораций — переиспользуется file- и diff-режимом (DRY): единственная
  // разница между режимами — ЧТО лежит в editorRef (сам Editor vs modified-панель DiffEditor).
  const applyDecorations = useCallback(() => {
    const editor = editorRef.current;
    if (!editor || typeof editor.getModel !== 'function' || typeof editor.deltaDecorations !== 'function') {
      return;
    }
    try {
      const model = editor.getModel();
      if (!model || (typeof model.isDisposed === 'function' && model.isDisposed())) {
        return;
      }
      const list = Array.isArray(decorations) ? decorations : [];
      const monacoDecorations = list.map((deco) => {
        const startLine = Number.isInteger(deco?.startLineNumber) && (deco?.startLineNumber as number) > 0
          ? (deco?.startLineNumber as number)
          : 1;
        return {
          range: {
            startLineNumber: startLine,
            startColumn: 1,
            endLineNumber: startLine,
            endColumn: 1,
          },
          options: {
            isWholeLine: true,
            linesDecorationsClassName: 'human-gate-rework-marker-line',
            glyphMarginClassName: 'human-gate-rework-marker-glyph',
            glyphMarginHoverMessage: { value: deco?.message || '' },
          },
        };
      });
      decorationIdsRef.current = editor.deltaDecorations(decorationIdsRef.current, monacoDecorations);
    } catch (_) {
      // ignore Monaco transient dispose races during layout recalculation
    }
  }, [decorations]);

  useEffect(() => {
    applyDecorations();
  }, [applyDecorations, content, originalContent, modifiedContent]);

  // Размонтирование: сбрасываем editorRef (паритет onUnmount из v1, которого нет в
  // @monaco-editor/react@4.6.0) и снимаем декорации с ещё-живого редактора.
  useEffect(
    () => () => {
      const editor = editorRef.current;
      if (editor && typeof editor.getModel === 'function' && typeof editor.deltaDecorations === 'function') {
        try {
          const model = editor.getModel();
          if (model && !(typeof model.isDisposed === 'function' && model.isDisposed())) {
            decorationIdsRef.current = editor.deltaDecorations(decorationIdsRef.current, []);
          }
        } catch (_) {
          // ignore
        }
      }
      editorRef.current = null;
      viewStateOwnerRef.current = null;
      pendingViewStateRef.current = null;
      decorationIdsRef.current = [];
    },
    [],
  );

  // Общий обработчик right-click — переиспользуется file- и diff-режимом. Читает выделение из
  // editorRef.current (в diff-режиме это modified-панель), паритет с удалённым монолитом
  // (openAddRequestModalFromSelection читал selection из modifiedEditorRef).
  const handleEditorContextMenu = useCallback(
    (event: React.MouseEvent) => {
      if (!onContextMenu) return;
      const editor = editorRef.current;
      if (!editor || typeof editor.getSelection !== 'function') {
        event.preventDefault();
        onContextMenu({ selectedText: '', range: null, x: event.clientX, y: event.clientY });
        return;
      }
      event.preventDefault();
      const selection = editor.getSelection();
      const model = typeof editor.getModel === 'function' ? editor.getModel() : null;
      const hasSelection = !!selection && typeof selection.isEmpty === 'function' && !selection.isEmpty();
      if (!hasSelection || !model) {
        onContextMenu({ selectedText: '', range: null, x: event.clientX, y: event.clientY });
        return;
      }
      const selectedText = model.getValueInRange?.(selection) || '';
      onContextMenu({
        selectedText,
        range: {
          startLineNumber: selection!.startLineNumber,
          startColumn: selection!.startColumn,
          endLineNumber: selection!.endLineNumber,
          endColumn: selection!.endColumn,
        },
        x: event.clientX,
        y: event.clientY,
      });
    },
    [onContextMenu],
  );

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
            editorRef.current = editorInstance;
            viewStateOwnerRef.current = editorInstance as unknown as {
              saveViewState: () => unknown;
              restoreViewState: (state: unknown) => void;
            };
            applyDecorations();
          }}
          options={{
            ...READONLY_OPTIONS,
            readOnly,
            contextmenu: onContextMenu ? false : READONLY_OPTIONS.contextmenu,
            glyphMargin: hasGateCapabilities ? true : READONLY_OPTIONS.glyphMargin,
          } as EditorConstructionOptions}
        />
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

  if (!patch && (originalContent || '') === (modifiedContent || '')) {
    return <Placeholder text={t('code.noChangesInFile')} />;
  }

  // Паритет с удалённым монолитом (HumanGatePanel): декорации/right-click-меню на diff-вкладке
  // вешаются на МОДИФИЦИРОВАННУЮ панель DiffEditor (getModifiedEditor()), а не на сам DiffEditor
  // instance — Monaco's DiffEditor не поддерживает deltaDecorations/getSelection напрямую.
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
          editorRef.current = modifiedEditor;
          viewStateOwnerRef.current = inst as unknown as {
            saveViewState: () => unknown;
            restoreViewState: (state: unknown) => void;
          };
          applyDecorations();
        }}
        options={{
          ...READONLY_OPTIONS,
          renderSideBySide: diffMode === 'side-by-side',
          useInlineViewWhenSpaceIsLimited: false,
          ignoreTrimWhitespace: false,
          contextmenu: onContextMenu ? false : READONLY_OPTIONS.contextmenu,
          glyphMargin: hasGateCapabilities ? true : READONLY_OPTIONS.glyphMargin,
        } as DiffEditorConstructionOptions}
      />
    </div>
  );
}
