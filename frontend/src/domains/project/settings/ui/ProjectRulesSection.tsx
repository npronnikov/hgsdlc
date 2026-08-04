/**
 * ProjectRulesSection — секция редактора project rules (bootstrap markdown
 * + OCC resource_version + загрузка шаблонов по провайдеру + preview
 * сгенерированной секции).
 *
 * Порт 1:1 из frontend/src/pages/ProjectRules.jsx (220 строк) с тем же
 * DOM/className-контрактом. Состояние и API вынесены в useProjectRules.
 */

import { useState } from 'react';
import { Button, Dropdown, Space, Spin } from 'antd';
import { DownOutlined } from '@ant-design/icons';
import Editor from '@monaco-editor/react';

import {
  configureMonacoThemes,
  getMonacoThemeName,
  useThemeMode,
} from '@shared/index';
import { HeaderActionsPortal } from '@app/shell';

import {
  useProjectRules,
  PROJECT_RULES_TEMPLATE_OPTIONS,
} from '../hooks/useProjectRules';

const BOOTSTRAP_EDITOR_HEIGHT = '360px';

const BOOTSTRAP_EDITOR_OPTIONS: Record<string, unknown> = {
  minimap: { enabled: false },
  selectionHighlight: false,
  occurrencesHighlight: 'off',
  wordHighlight: 'off',
  wordHighlightDelay: 0,
  renderLineHighlight: 'none',
  fontFamily: "'Monaco', 'Menlo', 'Ubuntu Mono', 'Consolas', 'source-code-pro', monospace",
  fontSize: 13,
  lineHeight: 20,
  wordWrap: 'on',
  scrollBeyondLastLine: false,
  automaticLayout: true,
};

export interface ProjectRulesSectionProps {
  projectId: string | undefined;
  /** Показывать Save в HeaderActionsPortal (встроенный режим в ProjectSettingsPage). */
  embedded?: boolean;
}

export function ProjectRulesSection({ projectId, embedded = true }: ProjectRulesSectionProps): JSX.Element {
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const {
    loading,
    saving,
    templateLoading,
    rulesBootstrapMarkdown,
    generatedRepositoryRulesMarkdown,
    loadedTemplateLabel,
    loadedTemplateTargetFile,
    setRulesBootstrapMarkdown,
    saveProjectRules,
    loadRulesTemplate,
  } = useProjectRules(projectId);
  const [generatedSectionOpen, setGeneratedSectionOpen] = useState<boolean>(false);

  return (
    <div className="rule-editor-page is-embedded">
      {embedded ? (
        <HeaderActionsPortal>
          <div className="page-header page-header-controls">
            <Space>
              <Button
                type="primary"
                onClick={saveProjectRules}
                loading={saving}
                disabled={loading || templateLoading}
              >
                Save
              </Button>
            </Space>
          </div>
        </HeaderActionsPortal>
      ) : null}

      <div className="project-rules-settings-stack">
        {loading ? (
          <div className="project-rules-loading">
            <Spin />
          </div>
        ) : (
          <>
            <section className="project-rules-settings-section project-rules-editor-section">
              <h3>Bootstrap template</h3>
              <p>Editable project instructions placed before the generated repository rules section.</p>
              <div className="project-rules-setting-row project-rules-editor-row">
                <div className="project-rules-setting-row-header">
                  <div>
                    <div className="project-rules-setting-label">
                      {loadedTemplateTargetFile ? `Editor · ${loadedTemplateTargetFile}` : 'Editor'}
                    </div>
                    <div className="project-rules-setting-hint">
                      Edit bootstrap instructions or load a provider-specific starting template.
                    </div>
                  </div>
                  <div className="project-rules-editor-actions">
                    {loadedTemplateLabel ? (
                      <span className="rule-template-chip">{loadedTemplateLabel}</span>
                    ) : null}
                    <Dropdown
                      trigger={['click']}
                      menu={{
                        items: PROJECT_RULES_TEMPLATE_OPTIONS.map((item) => ({ key: item.key, label: item.label })),
                        onClick: ({ key }) => {
                          void loadRulesTemplate(key);
                        },
                      }}
                    >
                      <Button
                        size="small"
                        loading={templateLoading}
                        disabled={loading || saving}
                      >
                        Load bootstrap template
                      </Button>
                    </Dropdown>
                  </div>
                </div>
                <div className="project-rules-editor-frame">
                  <Editor
                    height={BOOTSTRAP_EDITOR_HEIGHT}
                    defaultLanguage="markdown"
                    value={rulesBootstrapMarkdown}
                    onChange={(value) => setRulesBootstrapMarkdown(value ?? '')}
                    beforeMount={configureMonacoThemes}
                    theme={monacoTheme}
                    options={BOOTSTRAP_EDITOR_OPTIONS}
                  />
                </div>
              </div>
            </section>

            <section className="project-rules-settings-section">
              <div className="project-rules-generated-section-header">
                <h3>Generated repository rules section</h3>
                <Button
                  size="small"
                  icon={<DownOutlined className={generatedSectionOpen ? 'is-open' : ''} />}
                  aria-expanded={generatedSectionOpen}
                  aria-controls="project-rules-generated-section"
                  onClick={() => setGeneratedSectionOpen((open) => !open)}
                >
                  {generatedSectionOpen ? 'Hide generated section' : 'Show generated section'}
                </Button>
              </div>
              <p>
                This section is added by runtime and cannot be edited here. Preview uses repositories configured for this project.
                At runtime, this section includes only repositories selected for the run.
              </p>
              {generatedSectionOpen ? (
                <pre id="project-rules-generated-section" className="project-rules-generated-preview">
                  {generatedRepositoryRulesMarkdown || '## Repository rules\n\nNo repositories configured.'}
                </pre>
              ) : null}
            </section>
          </>
        )}
      </div>
    </div>
  );
}

export default ProjectRulesSection;
