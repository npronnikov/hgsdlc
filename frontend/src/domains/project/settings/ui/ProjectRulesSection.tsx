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
import { MonacoEditor as Editor } from '@shared/ui/MonacoEditor';
import { useTranslation } from 'react-i18next';

import {
  configureMonacoThemes,
  getMonacoThemeName,
  useThemeMode,
  ErrorSummary,
} from '@shared/index';
import { HeaderActionsPortal } from '@app/shell';

import {
  useProjectRules,
  PROJECT_RULES_TEMPLATE_OPTIONS,
  type ProjectRulesSaved,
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
  onRulesSaved?: ProjectRulesSaved;
}

export function ProjectRulesSection({ projectId, embedded = true, onRulesSaved }: ProjectRulesSectionProps): JSX.Element {
  const { t } = useTranslation();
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
    saveFeedback,
  } = useProjectRules(projectId, onRulesSaved);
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
                {t('common.save')}
              </Button>
            </Space>
          </div>
        </HeaderActionsPortal>
      ) : null}

      <div className="project-rules-settings-stack">
        {saveFeedback.hasErrors && (
          <ErrorSummary
            error={saveFeedback.summaryError}
            fallback={t('projectSettings.failedSaveRules')}
            style={{ marginBottom: 12 }}
          />
        )}
        {loading ? (
          <div className="project-rules-loading">
            <Spin />
          </div>
        ) : (
          <>
            <section className="project-rules-settings-section project-rules-editor-section">
              <div className="project-rules-bootstrap-section-header">
                <h3>{t('projectSettings.bootstrapTemplate')}</h3>
                <Dropdown
                  trigger={['click']}
                  menu={{
                    items: PROJECT_RULES_TEMPLATE_OPTIONS.map((item) => ({ key: item.key, label: t(item.labelKey) })),
                    onClick: ({ key }) => {
                      void loadRulesTemplate(key);
                    },
                  }}
                >
                  <Button loading={templateLoading} disabled={loading || saving}>
                    {t('projectSettings.loadBootstrapTemplate')}
                  </Button>
                </Dropdown>
              </div>
              <p>{t('projectSettings.bootstrapDesc')}</p>
              <div className="project-rules-setting-row project-rules-editor-row">
                <div className="project-rules-setting-row-header">
                  <div>
                    <div className="project-rules-setting-label">
                      {loadedTemplateTargetFile ? t('projectSettings.editorWithFile', { file: loadedTemplateTargetFile }) : t('projectSettings.editor')}
                    </div>
                    <div className="project-rules-setting-hint">
                      {t('projectSettings.editorHint')}
                    </div>
                  </div>
                  {loadedTemplateLabel ? (
                    <span className="rule-template-chip">{loadedTemplateLabel}</span>
                  ) : null}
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
                <h3>{t('projectSettings.generatedSectionTitle')}</h3>
                <Button
                  size="small"
                  icon={<DownOutlined className={generatedSectionOpen ? 'is-open' : ''} />}
                  aria-expanded={generatedSectionOpen}
                  aria-controls="project-rules-generated-section"
                  onClick={() => setGeneratedSectionOpen((open) => !open)}
                >
                  {generatedSectionOpen ? t('projectSettings.hideGeneratedSection') : t('projectSettings.showGeneratedSection')}
                </Button>
              </div>
              <p>
                {t('projectSettings.generatedSectionDesc')}
              </p>
              {generatedSectionOpen ? (
                <pre id="project-rules-generated-section" className="project-rules-generated-preview">
                  {generatedRepositoryRulesMarkdown || t('projectSettings.generatedSectionEmpty')}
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
