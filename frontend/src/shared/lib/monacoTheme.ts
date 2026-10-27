/**
 * Перенос frontend/src/utils/monacoTheme.js: тёмная/светлая тема Monaco + unicode
 * highlight (отключение неоднозначных символов для ru). Контракт 1:1, 14 потребителей.
 * monaco типизируется минимально — реальный редактор даёт runtime-инстансы.
 */

export const HG_MONACO_LIGHT = 'vs';
export const HG_MONACO_DARK = 'hg-vs-dark';

let unicodeSetupDone = false;
const HG_MONACO_UNICODE_OPTIONS = {
  unicodeHighlight: {
    ambiguousCharacters: false,
    allowedLocales: {
      ru: true,
    },
  },
};

// Сигнатуры — методами (не свойствами-функциями): strictFunctionTypes требует
// контравариантности свойств, а реальный monaco типизирован конкретнее
interface MonacoLike {
  editor?: {
    defineTheme?(name: string, theme: unknown): void;
    onDidCreateEditor?(cb: (editor: unknown) => void): void;
    getEditors?(): readonly unknown[];
    getDiffEditors?(): readonly ({
      getOriginalEditor?(): unknown;
      getModifiedEditor?(): unknown;
    })[];
  };
}

interface EditorLike {
  updateOptions?(opts: unknown): void;
}

function applyUnicodeHighlightOptions(editorInstance: unknown): void {
  const editor = editorInstance as EditorLike | null | undefined;
  if (!editor || typeof editor.updateOptions !== 'function') {
    return;
  }
  editor.updateOptions(HG_MONACO_UNICODE_OPTIONS);
}

export function configureMonacoThemes(monacoInstance: unknown): void {
  // unknown-параметр: реальные типы monaco меняются между версиями пакета,
  // контрвариантность сигнатур не должна ломать потребителей хелпера
  const monaco = monacoInstance as MonacoLike | null | undefined;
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

  // Гвард на уровне модуля: локальный monaco прилетает ESM-импортом, и его
  // namespace заморожен — писать маркер в сам объект (как в CDN-эпоху) нельзя
  if (unicodeSetupDone) {
    return;
  }
  unicodeSetupDone = true;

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
