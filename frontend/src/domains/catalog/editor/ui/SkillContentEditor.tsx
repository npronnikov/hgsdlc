/**
 * SkillContentEditor — Monaco source + Markdown-preview редактора SKILL.md.
 * Порт 1:1 из левого Card className="editor-panel" в SkillEditor.jsx: Source слева,
 * Preview справа, двусторонний scroll-sync.
 *
 * Monaco подключён через @monaco-editor/react (как в RuntimeSettings):
 * тема — configureMonacoThemes (beforeMount) + useThemeMode; редактор + preview
 * синхронизируют прокрутку по соотношению (контракт 1:1 с v1, SkillEditor.jsx:901-1004).
 *
 * Только source/preview. Панель «Files» вынесена в SkillFilesPanel и кладётся
 * в side-panel.skill-side-stack над SkillBasicFields — восстановление v1-раскладки
 * (Files сверху, поля снизу), вместо Files-панели отдельной колонкой рядом с editor.
 *
 * Состояние приходит через props (useSkillEditor).
 */

import { useMemo, useRef, type UIEvent } from 'react';
import { MonacoEditor as Editor } from '@shared/ui/MonacoEditor';
import { Card, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import {
  configureMonacoThemes,
  getMonacoThemeName,
  useThemeMode,
  MarkdownTable,
} from '@shared/index';
import { parseEditorPreview, wrapFrontmatterBlock } from '../model/skillFrontmatter';

const { Text } = Typography;

// Минимальная структурная модель Monaco-редактора для scroll-sync (как в
// runtime/run-detail — полные monaco-типы не тащим в домен).
interface MonacoEditorLike {
  getLayoutInfo: () => { height: number };
  getScrollHeight: () => number;
  getScrollTop: () => number;
  setScrollTop: (value: number) => void;
  onDidScrollChange: (callback: () => void) => void;
}

export interface SkillContentEditorProps {
  isEditing: boolean;
  editorValue: string;
  selectedFilePath: string;
  onEditorValueChange: (value: string) => void;
}

export function SkillContentEditor(props: SkillContentEditorProps): JSX.Element {
  const { isEditing, editorValue, selectedFilePath, onEditorValueChange } = props;
  const { t } = useTranslation();
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);

  const editorRef = useRef<MonacoEditorLike | null>(null);
  const previewRef = useRef<HTMLDivElement | null>(null);
  // Анти-цикл scroll-sync: пока прокрутка выставляется программно, игнорируем
  // встречное событие, иначе editor↔preview раскачают друг друга.
  const isSyncingScroll = useRef(false);

  const previewContent = useMemo(() => parseEditorPreview(editorValue), [editorValue]);
  const frontmatterBlock = useMemo(
    () => wrapFrontmatterBlock(previewContent.frontmatter),
    [previewContent.frontmatter],
  );

  const previewNodes = (
    <>
      {selectedFilePath === 'SKILL.md' && frontmatterBlock && (
        <pre className="frontmatter-block">{frontmatterBlock}</pre>
      )}
      {selectedFilePath === 'SKILL.md' ? (
        <ReactMarkdown remarkPlugins={[remarkGfm]} components={{ table: MarkdownTable }}>
          {previewContent.body || ''}
        </ReactMarkdown>
      ) : (
        <pre className="frontmatter-block">{editorValue || ''}</pre>
      )}
    </>
  );

  // onMount редактора: сохраняем инстанс и вешаем editor→preview scroll-sync.
  // Контракт 1:1 с v1 (SkillEditor.jsx:912-933).
  const handleEditorMount = (editor: unknown): void => {
    const monacoEditor = editor as MonacoEditorLike;
    editorRef.current = monacoEditor;
    monacoEditor.onDidScrollChange(() => {
      if (isSyncingScroll.current) return;
      const previewEl = previewRef.current;
      if (!previewEl) return;
      const layout = monacoEditor.getLayoutInfo();
      const editorScrollRange = monacoEditor.getScrollHeight() - layout.height;
      const editorRatio = editorScrollRange > 0
        ? monacoEditor.getScrollTop() / editorScrollRange
        : 0;
      const previewScrollRange = previewEl.scrollHeight - previewEl.clientHeight;
      isSyncingScroll.current = true;
      previewEl.scrollTop = previewScrollRange * editorRatio;
      requestAnimationFrame(() => {
        isSyncingScroll.current = false;
      });
    });
  };

  // Прокрутка preview → editor (SkillEditor.jsx:957-972).
  const handlePreviewScroll = (event: UIEvent<HTMLDivElement>): void => {
    if (isSyncingScroll.current) return;
    const monacoEditor = editorRef.current;
    if (!monacoEditor) return;
    const target = event.currentTarget;
    const previewScrollRange = target.scrollHeight - target.clientHeight;
    const ratio = previewScrollRange > 0 ? target.scrollTop / previewScrollRange : 0;
    const layout = monacoEditor.getLayoutInfo();
    const editorScrollRange = monacoEditor.getScrollHeight() - layout.height;
    isSyncingScroll.current = true;
    monacoEditor.setScrollTop(editorScrollRange * ratio);
    requestAnimationFrame(() => {
      isSyncingScroll.current = false;
    });
  };

  return (
    <Card className="editor-panel">
      {isEditing ? (
        <div className="editor-split">
          <div className="editor-pane">
            <Text strong>{t('catalog.source')}</Text>
            <div className="editor-pane-body">
              <Editor
                height="100%"
                defaultLanguage="markdown"
                // Один Monaco-model на файл (model URI = path). Без path @monaco-editor/react
                // держит единую in-memory модель с общим undo-stack: после переключения A→B
                // Cmd/Ctrl+Z откатывал бы текст A, onChange записывал его в B → повреждение на
                // Save. Со сменой selectedFilePath подменяется модель (getOrCreateModel: свою
                // undo-историю и view-state каждая сохраняет). Префикс skill:// изолирует модели
                // от прочих редакторов (runtime code editor и т.п.), использующих пути как URI.
                path={`skill://${selectedFilePath}`}
                value={editorValue}
                onChange={(value) => onEditorValueChange(value ?? '')}
                beforeMount={configureMonacoThemes}
                onMount={handleEditorMount}
                theme={monacoTheme}
                options={{
                  minimap: { enabled: false },
                  selectionHighlight: false,
                  occurrencesHighlight: 'off',
                  renderLineHighlight: 'none',
                  fontFamily: "'Monaco', 'Menlo', 'Ubuntu Mono', 'Consolas', 'source-code-pro', monospace",
                  fontSize: 14,
                  lineHeight: 25,
                  wordWrap: 'on',
                  scrollBeyondLastLine: false,
                }}
              />
            </div>
          </div>
          <div className="editor-pane">
            <Text strong>{t('catalog.preview')}</Text>
            <div
              className="editor-pane-body markdown-preview"
              ref={previewRef}
              onScroll={handlePreviewScroll}
            >
              {previewNodes}
            </div>
          </div>
        </div>
      ) : (
        <div className="editor-pane">
          <Text className="muted">{t('catalog.preview')}</Text>
          <div className="editor-pane-body markdown-preview">
            {previewNodes}
          </div>
        </div>
      )}
    </Card>
  );
}
