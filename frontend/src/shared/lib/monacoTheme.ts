/**
 * Перенос frontend/src/utils/monacoTheme.js: тёмная/светлая тема Monaco + unicode
 * highlight (отключение неоднозначных символов для ru). Контракт 1:1, 14 потребителей.
 * monaco типизируется минимально — реальный редактор даёт runtime-инстансы.
 */

export const HG_MONACO_LIGHT = 'vs';
export const HG_MONACO_DARK = 'hg-vs-dark';

const HG_MONACO_UNICODE_SETUP_KEY = '__hgUnicodeHighlightConfigured';
const HG_MONACO_UNICODE_OPTIONS = {
  unicodeHighlight: {
    ambiguousCharacters: false,
    allowedLocales: {
      ru: true,
    },
  },
};

interface MonacoLike {
  editor?: {
    defineTheme?: (name: string, theme: unknown) => void;
    onDidCreateEditor?: (cb: (editor: unknown) => void) => void;
    getEditors?: () => unknown[];
    getDiffEditors?: () => Array<{
      getOriginalEditor?: () => unknown;
      getModifiedEditor?: () => unknown;
    }>;
  };
}

interface EditorLike {
  updateOptions?: (opts: unknown) => void;
}

function applyUnicodeHighlightOptions(editorInstance: unknown): void {
  const editor = editorInstance as EditorLike | null | undefined;
  if (!editor || typeof editor.updateOptions !== 'function') {
    return;
  }
  editor.updateOptions(HG_MONACO_UNICODE_OPTIONS);
}

export function configureMonacoThemes(monaco: MonacoLike | null | undefined): void {
  if (!monaco?.editor) {
    return;
  }

  monaco.editor.defineTheme?.(HG_MONACO_DARK, {
    base: 'vs-dark',
    inherit: true,
    colors: {
      'editor.background': '#111621',
      'editorGutter.background': '#111621',
      'diffEditor.diagonalFill': '#111621',
    },
    rules: [],
  });

  const store = monaco as unknown as Record<string, unknown>;
  if (store[HG_MONACO_UNICODE_SETUP_KEY]) {
    return;
  }
  store[HG_MONACO_UNICODE_SETUP_KEY] = true;

  if (typeof monaco.editor.onDidCreateEditor === 'function') {
    monaco.editor.onDidCreateEditor((editorInstance) => {
      applyUnicodeHighlightOptions(editorInstance);
    });
  }

  monaco.editor.getEditors?.().forEach((editorInstance) => {
    applyUnicodeHighlightOptions(editorInstance);
  });

  monaco.editor.getDiffEditors?.().forEach((diffEditorInstance) => {
    applyUnicodeHighlightOptions(diffEditorInstance);
    if (typeof diffEditorInstance.getOriginalEditor === 'function') {
      applyUnicodeHighlightOptions(diffEditorInstance.getOriginalEditor());
    }
    if (typeof diffEditorInstance.getModifiedEditor === 'function') {
      applyUnicodeHighlightOptions(diffEditorInstance.getModifiedEditor());
    }
  });
}

export function getMonacoThemeName(isDark: boolean): string {
  return isDark ? HG_MONACO_DARK : HG_MONACO_LIGHT;
}
