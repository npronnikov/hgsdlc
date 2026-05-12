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

function applyUnicodeHighlightOptions(editorInstance) {
  if (!editorInstance || typeof editorInstance.updateOptions !== 'function') {
    return;
  }
  editorInstance.updateOptions(HG_MONACO_UNICODE_OPTIONS);
}

export function configureMonacoThemes(monaco) {
  if (!monaco?.editor) {
    return;
  }

  monaco.editor.defineTheme(HG_MONACO_DARK, {
    base: 'vs-dark',
    inherit: true,
    colors: {
      'editor.background': '#111621',
      'editorGutter.background': '#111621',
      'diffEditor.diagonalFill': '#111621',
    },
    rules: [],
  });

  if (monaco[HG_MONACO_UNICODE_SETUP_KEY]) {
    return;
  }
  monaco[HG_MONACO_UNICODE_SETUP_KEY] = true;

  if (typeof monaco.editor.onDidCreateEditor === 'function') {
    monaco.editor.onDidCreateEditor((editorInstance) => {
      applyUnicodeHighlightOptions(editorInstance);
    });
  }

  if (typeof monaco.editor.getEditors === 'function') {
    monaco.editor.getEditors().forEach((editorInstance) => {
      applyUnicodeHighlightOptions(editorInstance);
    });
  }

  if (typeof monaco.editor.getDiffEditors === 'function') {
    monaco.editor.getDiffEditors().forEach((diffEditorInstance) => {
      applyUnicodeHighlightOptions(diffEditorInstance);
      if (typeof diffEditorInstance.getOriginalEditor === 'function') {
        applyUnicodeHighlightOptions(diffEditorInstance.getOriginalEditor());
      }
      if (typeof diffEditorInstance.getModifiedEditor === 'function') {
        applyUnicodeHighlightOptions(diffEditorInstance.getModifiedEditor());
      }
    });
  }
}

export function getMonacoThemeName(isDark) {
  return isDark ? HG_MONACO_DARK : HG_MONACO_LIGHT;
}
