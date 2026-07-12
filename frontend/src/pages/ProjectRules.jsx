import { useEffect, useState } from 'react';
import {
  Button, Dropdown, Space, Spin,
} from 'antd';
import Editor from '@monaco-editor/react';
import { useParams } from 'react-router-dom';
import HeaderActionsPortal from '../components/HeaderActionsPortal.jsx';
import { apiRequest } from '../api/request.js';
import { message } from '../ui/notifications.js';
import { useThemeMode } from '../theme/ThemeContext.jsx';
import { configureMonacoThemes, getMonacoThemeName } from '../utils/monacoTheme.js';

const TEMPLATE_OPTIONS = [
  { key: 'claude', label: 'Claude bootstrap template' },
  { key: 'qwen', label: 'Qwen bootstrap template' },
  { key: 'gigacode', label: 'Gigacode bootstrap template' },
  { key: 'codex', label: 'Codex bootstrap template' },
];

const PROJECT_TYPE_LABELS = {
  MONOREPO: 'Monorepo',
  MULTIREPO: 'Multirepo',
};

export default function ProjectRules({ embedded = false }) {
  const { projectId } = useParams();
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [templateLoading, setTemplateLoading] = useState(false);
  const [resourceVersion, setResourceVersion] = useState(0);
  const [rulesBootstrapMarkdown, setRulesBootstrapMarkdown] = useState('');
  const [projectType, setProjectType] = useState('MONOREPO');
  const [repositories, setRepositories] = useState([]);
  const [generatedRepositoryRulesMarkdown, setGeneratedRepositoryRulesMarkdown] = useState('');
  const [loadedTemplateLabel, setLoadedTemplateLabel] = useState('');
  const [loadedTemplateTargetFile, setLoadedTemplateTargetFile] = useState('');

  useEffect(() => {
    let active = true;
    const loadProjectRules = async () => {
      setLoading(true);
      try {
        const response = await apiRequest(`/projects/${projectId}/rules`);
        if (!active) {
          return;
        }
        setRulesBootstrapMarkdown(response?.rules_bootstrap_markdown || '');
        setProjectType(response?.project_type || 'MONOREPO');
        setRepositories(Array.isArray(response?.repositories) ? response.repositories : []);
        setGeneratedRepositoryRulesMarkdown(response?.generated_repository_rules_markdown || '');
        setResourceVersion(response?.resource_version ?? 0);
        setLoadedTemplateLabel('');
        setLoadedTemplateTargetFile('');
      } catch (err) {
        if (!active) {
          return;
        }
        message.errorFrom(err, 'Failed to load project rules');
      } finally {
        if (active) {
          setLoading(false);
        }
      }
    };
    loadProjectRules();
    return () => {
      active = false;
    };
  }, [projectId]);

  const saveProjectRules = async () => {
    setSaving(true);
    try {
      const response = await apiRequest(`/projects/${projectId}/rules`, {
        method: 'PATCH',
        body: JSON.stringify({
          rules_bootstrap_markdown: rulesBootstrapMarkdown,
          resource_version: resourceVersion,
        }),
      });
      setRulesBootstrapMarkdown(response?.rules_bootstrap_markdown || '');
      setProjectType(response?.project_type || projectType);
      setRepositories(Array.isArray(response?.repositories) ? response.repositories : repositories);
      setGeneratedRepositoryRulesMarkdown(
        response?.generated_repository_rules_markdown || generatedRepositoryRulesMarkdown,
      );
      setResourceVersion(response?.resource_version ?? resourceVersion);
      message.success('Project rules saved');
    } catch (err) {
      message.errorFrom(err, 'Failed to save project rules');
    } finally {
      setSaving(false);
    }
  };

  const loadRulesTemplate = async (provider) => {
    setTemplateLoading(true);
    try {
      const response = await apiRequest(`/projects/${projectId}/rules/templates/${provider}`);
      setRulesBootstrapMarkdown(response?.template || '');
      setLoadedTemplateLabel(TEMPLATE_OPTIONS.find((item) => item.key === provider)?.label || '');
      setLoadedTemplateTargetFile(response?.target_file || '');
      message.success('Bootstrap template loaded');
    } catch (err) {
      message.errorFrom(err, 'Failed to load rules template');
    } finally {
      setTemplateLoading(false);
    }
  };

  const projectTypeLabel = PROJECT_TYPE_LABELS[projectType] || projectType || 'Monorepo';
  const repositoryAliases = repositories.map((repository) => repository.alias).filter(Boolean);

  return (
    <div className={`rule-editor-page${embedded ? ' is-embedded' : ''}`}>
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Space>
            <Button type="primary" onClick={saveProjectRules} loading={saving} disabled={loading || templateLoading}>
              Save
            </Button>
          </Space>
        </div>
      </HeaderActionsPortal>

      <div className="project-rules-settings-stack">
        {loading ? (
          <div className="project-rules-loading">
            <Spin />
          </div>
        ) : (
          <>
            <section className="project-rules-settings-section">
              <h3>Runtime rules bootstrap</h3>
              <p>
                {`Project type: ${projectTypeLabel}`}
                {repositoryAliases.length ? ` · Repositories: ${repositoryAliases.join(', ')}` : ''}
              </p>
              <div className="project-rules-policy-explainer">
                <span className="project-rules-setting-label">Runtime rules file</span>
                <span className="project-rules-setting-hint">
                  Runtime creates the bootstrap rules file at the run root for the selected coding agent.
                </span>
              </div>
            </section>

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
                        items: TEMPLATE_OPTIONS.map((item) => ({ key: item.key, label: item.label })),
                        onClick: ({ key }) => loadRulesTemplate(key),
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
                    height="100%"
                    defaultLanguage="markdown"
                    value={rulesBootstrapMarkdown}
                    onChange={(value) => setRulesBootstrapMarkdown(value ?? '')}
                    onMount={(editor, monaco) => {
                      if (monaco) {
                        configureMonacoThemes(monaco);
                        monaco.editor.setTheme(monacoTheme);
                      }
                    }}
                    options={{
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
                    }}
                    theme={monacoTheme}
                  />
                </div>
              </div>
            </section>

            <section className="project-rules-settings-section">
              <h3>Generated repository rules section</h3>
              <p>
                This section is added by runtime and cannot be edited here. Preview uses repositories configured for this project.
                At runtime, this section includes only repositories selected for the run.
              </p>
              <pre className="project-rules-generated-preview">
                {generatedRepositoryRulesMarkdown || '## Repository rules\n\nNo repositories configured.'}
              </pre>
            </section>
          </>
        )}
      </div>
    </div>
  );
}
