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
}) {
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);

  if (binary) {
    return <Placeholder text="Binary file — preview not available" />;
  }
  if (tooLarge) {
    return <Placeholder text="File is too large to display" />;
  }

  if (mode === 'file') {
    if (content == null) {
      return <Placeholder text={emptyText} />;
    }
    return (
      <Editor
        height="100%"
        beforeMount={configureMonacoThemes}
        theme={monacoTheme}
        language={language || 'plaintext'}
        value={content}
        onChange={onChange}
        options={{ ...READONLY_OPTIONS, readOnly }}
      />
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

  return (
    <DiffEditor
      height="100%"
      beforeMount={configureMonacoThemes}
      theme={monacoTheme}
      original={originalContent || ''}
      modified={modifiedContent || ''}
      language={language || 'plaintext'}
      options={{
        ...READONLY_OPTIONS,
        renderSideBySide: diffMode === 'side-by-side',
        useInlineViewWhenSpaceIsLimited: false,
      }}
    />
  );
}
