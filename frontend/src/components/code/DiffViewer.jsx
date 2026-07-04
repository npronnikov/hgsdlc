import { useCallback, useEffect, useRef } from 'react';
import { Empty } from 'antd';
import Editor, { DiffEditor } from '@monaco-editor/react';
import { configureMonacoThemes, getMonacoThemeName } from '../../utils/monacoTheme.js';
import { useThemeMode } from '../../theme/ThemeContext.jsx';

const READONLY_OPTIONS = {
  readOnly: true,
  contextmenu: false,
  minimap: { enabled: false },
  wordWrap: 'off',
  automaticLayout: true,
  scrollBeyondLastLine: false,
};

function Placeholder({ text }) {
  return (
    <div style={{ display: 'grid', placeItems: 'center', height: '100%' }}>
      <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={text} />
    </div>
  );
}

/**
 * Shared read-only code viewer used by the run code editor (and reusable by gate review).
 * Renders a Monaco diff (side-by-side / inline), a raw patch, or a single-file view,
 * with placeholders for binary / too-large / empty content.
 */
export default function DiffViewer({
  mode = 'diff',           // 'diff' | 'file'
  diffMode = 'side-by-side', // 'side-by-side' | 'inline' | 'patch'
  language,
  patch,
  originalContent,
  modifiedContent,
  content,
  binary = false,
  tooLarge = false,
  emptyText = 'Select a file to view',
  readOnly = true,
  onChange,
  // Гейт-возможности (Фаза 4, Task 5): опциональные glyph-декорации диапазонов и обработчик
  // правого клика по редактору (для контекстного меню "Request Rework"). По умолчанию не
  // заданы — поведение вкладки Code (Diff/Preview/Patch, обычный Source) не меняется.
  decorations,
  onContextMenu,
}) {
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  // file-режим (Editor) держит редактор напрямую в editorRef; diff-режим (DiffEditor) держит
  // ту же ссылку, но указывающую на МОДИФИЦИРОВАННУЮ панель (getModifiedEditor()) — так декорации
  // и right-click-выделение применяются к правой (modified) стороне диффа, паритет с удалённым
  // монолитом HumanGatePanel (modifiedEditorRef.current = editorInstance.getModifiedEditor()).
  const editorRef = useRef(null);
  const decorationIdsRef = useRef([]);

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
        const startLine = Number.isInteger(deco?.startLineNumber) && deco.startLineNumber > 0
          ? deco.startLineNumber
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

  useEffect(() => () => {
    const editor = editorRef.current;
    if (!editor || typeof editor.getModel !== 'function' || typeof editor.deltaDecorations !== 'function') {
      return;
    }
    try {
      const model = editor.getModel();
      if (!model || (typeof model.isDisposed === 'function' && model.isDisposed())) {
        return;
      }
      decorationIdsRef.current = editor.deltaDecorations(decorationIdsRef.current, []);
    } catch (_) {
      // ignore
    }
  }, []);

  // Общий обработчик right-click — переиспользуется file- и diff-режимом. Читает выделение из
  // editorRef.current (в diff-режиме это modified-панель), паритет с удалённым монолитом
  // (openAddRequestModalFromSelection читал selection из modifiedEditorRef).
  const handleEditorContextMenu = useCallback((event) => {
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
    const hasSelection = selection && !selection.isEmpty();
    if (!hasSelection || !model) {
      onContextMenu({ selectedText: '', range: null, x: event.clientX, y: event.clientY });
      return;
    }
    const selectedText = model.getValueInRange(selection) || '';
    onContextMenu({
      selectedText,
      range: {
        startLineNumber: selection.startLineNumber,
        startColumn: selection.startColumn,
        endLineNumber: selection.endLineNumber,
        endColumn: selection.endColumn,
      },
      x: event.clientX,
      y: event.clientY,
    });
  }, [onContextMenu]);

  if (binary) {
    return <Placeholder text="Binary file — preview not available" />;
  }
  if (tooLarge) {
    return <Placeholder text="File is too large to display" />;
  }

  // Гейт-возможности (декорации и/или контекстное меню) — общий флаг для file- и diff-режима,
  // определяет glyphMargin/contextmenu-опции Monaco. По умолчанию (без пропов) — false, поведение
  // вкладки Code (Diff/Preview/Patch, обычный Source) не меняется.
  const hasGateCapabilities = !!onContextMenu || (Array.isArray(decorations) && decorations.length > 0);

  if (mode === 'file') {
    if (content == null) {
      return <Placeholder text={emptyText} />;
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
            applyDecorations();
          }}
          onUnmount={() => {
            editorRef.current = null;
            decorationIdsRef.current = [];
          }}
          options={{
            ...READONLY_OPTIONS,
            readOnly,
            contextmenu: onContextMenu ? false : READONLY_OPTIONS.contextmenu,
            glyphMargin: hasGateCapabilities ? true : READONLY_OPTIONS.glyphMargin,
          }}
        />
      </div>
    );
  }

  if (diffMode === 'patch') {
    if (!patch) {
      return <Placeholder text="No textual diff for this file" />;
    }
    return (
      <pre className="hg-patch-content" style={{ margin: 0, padding: 12, overflow: 'auto', height: '100%' }}>
        {patch}
      </pre>
    );
  }

  if (!patch && (originalContent || '') === (modifiedContent || '')) {
    return <Placeholder text="No changes in this file" />;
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
          const modifiedEditor = typeof diffEditorInstance?.getModifiedEditor === 'function'
            ? diffEditorInstance.getModifiedEditor()
            : null;
          editorRef.current = modifiedEditor;
          applyDecorations();
        }}
        onUnmount={() => {
          editorRef.current = null;
          decorationIdsRef.current = [];
        }}
        options={{
          ...READONLY_OPTIONS,
          renderSideBySide: diffMode === 'side-by-side',
          useInlineViewWhenSpaceIsLimited: false,
          ignoreTrimWhitespace: false,
          contextmenu: onContextMenu ? false : READONLY_OPTIONS.contextmenu,
          glyphMargin: hasGateCapabilities ? true : READONLY_OPTIONS.glyphMargin,
        }}
      />
    </div>
  );
}
