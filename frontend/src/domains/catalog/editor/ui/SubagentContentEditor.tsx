/**
 * SubagentContentEditor — Monaco-style редактор definition_content (markdown для qwen/gigacode/claude;
 * toml для codex) + Preview.
 *
 * Порт дословный из Card className="editor-panel" в SubagentEditor.jsx. ВАЖНО: frontend пока не
 * подключил @monaco-editor/react — здесь используется <Input.TextArea> с тем же className/structure.
 * Переключение на Monaco тривиально: заменить textarea на <Editor> в editor-pane-body.
 *
 * UI-only: состояние приходит через props от useSubagentEditor.
 */

import { useMemo } from 'react';
import { Card, Input, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import { MarkdownTable } from '@shared/index';
import { splitMarkdownFrontmatter } from '../../lib/frontmatter';
import { wrapFrontmatterBlock } from '../model/skillFrontmatter';

const { Text } = Typography;

export interface SubagentContentEditorProps {
  isEditing: boolean;
  codingAgent: string;
  subagentId: string;
  definitionContent: string;
  onDefinitionContentChange: (value: string) => void;
}

export function SubagentContentEditor(props: SubagentContentEditorProps): JSX.Element {
  const { isEditing, codingAgent, subagentId, definitionContent, onDefinitionContentChange } = props;
  const { t } = useTranslation();
  const isCodex = codingAgent === 'codex';

  const previewContent = useMemo(() => splitMarkdownFrontmatter(definitionContent), [definitionContent]);
  const frontmatterBlock = useMemo(
    () => wrapFrontmatterBlock(previewContent.frontmatter),
    [previewContent.frontmatter],
  );

  const sourceBlock = (
    <div className="editor-pane">
      <Text strong>{t('catalog.source')}</Text>
      <div className="editor-pane-body">
        <Input.TextArea
          value={definitionContent}
          onChange={(event) => onDefinitionContentChange(event.target.value)}
          autoSize={{ minRows: 25 }}
          style={{
            width: '100%',
            height: '100%',
            fontFamily: "'Monaco', 'Menlo', 'Ubuntu Mono', 'Consolas', 'source-code-pro', monospace",
            fontSize: 14,
            lineHeight: '25px',
          }}
        />
      </div>
    </div>
  );

  const previewBlock = (
    <div className="editor-pane">
      <Text strong>{t('catalog.preview')}</Text>
      <div className="editor-pane-body markdown-preview">
        {isCodex ? (
          <pre className="frontmatter-block">{definitionContent || ''}</pre>
        ) : (
          <>
            {frontmatterBlock && (
              <pre className="frontmatter-block">{frontmatterBlock}</pre>
            )}
            <ReactMarkdown remarkPlugins={[remarkGfm]} components={{ table: MarkdownTable }}>
              {previewContent.body || ''}
            </ReactMarkdown>
          </>
        )}
      </div>
    </div>
  );

  return (
    <Card className="editor-panel">
      {isEditing ? (
        <div className="editor-split">
          {sourceBlock}
          {previewBlock}
        </div>
      ) : (
        <div className="editor-pane">
          <Text className="muted">{isCodex ? `${subagentId || 'subagent'}.toml` : `${subagentId || 'subagent'}.md`}</Text>
          <div className="editor-pane-body markdown-preview">
            {isCodex ? (
              <pre className="frontmatter-block">{definitionContent || ''}</pre>
            ) : (
              <>
                {frontmatterBlock && (
                  <pre className="frontmatter-block">{frontmatterBlock}</pre>
                )}
                <ReactMarkdown remarkPlugins={[remarkGfm]} components={{ table: MarkdownTable }}>
                  {previewContent.body || ''}
                </ReactMarkdown>
              </>
            )}
          </div>
        </div>
      )}
    </Card>
  );
}
