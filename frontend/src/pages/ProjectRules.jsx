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

const MATERIALIZATION_OPTIONS = [
  {
    value: 'REPO_DEFINED',
    label: 'Repo defined',
    summary: 'Use repo file',
    explanation: 'Runtime keeps the repository rules file as the active source. If no file is present in the repo, no rules are applied.',
  },
  {
    value: 'PROJECT_DEFINED',
    label: 'Project defined',
    summary: 'Overrides from this settings',
    explanation: 'Runtime materializes this rules into agent rules file.',
  },
];

const TEMPLATE_OPTIONS = [
  { key: 'claude', label: 'Claude rules template' },
  { key: 'qwen', label: 'Qwen rules template' },
  { key: 'gigacode', label: 'Gigacode rules template' },
  { key: 'codex', label: 'Codex rules template' },
];

export default function ProjectRules({ embedded = false }) {
  const { projectId } = useParams();
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [templateLoading, setTemplateLoading] = useState(false);
  const [resourceVersion, setResourceVersion] = useState(0);
  const [rulesMarkdown, setRulesMarkdown] = useState('');
  const [rulesMaterializationPolicy, setRulesMaterializationPolicy] = useState('REPO_DEFINED');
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
        setRulesMarkdown(response?.rules_markdown || '');
        setRulesMaterializationPolicy(response?.rules_materialization_policy || 'REPO_DEFINED');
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
          rules_markdown: rulesMarkdown,
          rules_materialization_policy: rulesMaterializationPolicy,
          resource_version: resourceVersion,
        }),
      });
      setRulesMarkdown(response?.rules_markdown || '');
      setRulesMaterializationPolicy(response?.rules_materialization_policy || 'REPO_DEFINED');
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
      setRulesMarkdown(response?.template || '');
      setLoadedTemplateLabel(TEMPLATE_OPTIONS.find((item) => item.key === provider)?.label || '');
      setLoadedTemplateTargetFile(response?.target_file || '');
      message.success('Rules template loaded');
    } catch (err) {
      message.errorFrom(err, 'Failed to load rules template');
    } finally {
      setTemplateLoading(false);
    }
  };

  const selectedMaterializationOption = MATERIALIZATION_OPTIONS.find(
    (item) => item.value === rulesMaterializationPolicy,
  ) || MATERIALIZATION_OPTIONS[0];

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
              <h3>Materialization policy</h3>
              <p>Defines which project rules runtime applies during flow execution.</p>
              <div className="project-rules-policy-list">
                {MATERIALIZATION_OPTIONS.map((option) => (
                  <button
                    key={option.value}
                    type="button"
                    className={`project-rules-policy-card ${rulesMaterializationPolicy === option.value ? 'is-selected' : ''}`}
                    onClick={() => setRulesMaterializationPolicy(option.value)}
                    disabled={loading || saving || templateLoading}
                  >
                    <span className="project-rules-policy-title">{option.label}</span>
                    <span className="project-rules-policy-summary">{option.summary}</span>
                  </button>
                ))}
              </div>
              <div className="project-rules-policy-explainer">
                <span className="project-rules-setting-label">{selectedMaterializationOption.label}</span>
                <span className="project-rules-setting-hint">{selectedMaterializationOption.explanation}</span>
              </div>
            </section>

            <section className="project-rules-settings-section project-rules-editor-section">
              <h3>Rules editor</h3>
              <p>Markdown rules used by runtime when project-defined rules are selected.</p>
              <div className="project-rules-setting-row project-rules-editor-row">
                <div className="project-rules-setting-row-header">
                  <div>
                    <div className="project-rules-setting-label">
                      {loadedTemplateTargetFile ? `Editor · ${loadedTemplateTargetFile}` : 'Editor'}
                    </div>
                    <div className="project-rules-setting-hint">
                      Edit project rules or load a provider-specific template.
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
                        Load template
                      </Button>
                    </Dropdown>
                  </div>
                </div>
                <div className="project-rules-editor-frame">
                  <Editor
                    height="100%"
                    defaultLanguage="markdown"
                    value={rulesMarkdown}
                    onChange={(value) => setRulesMarkdown(value ?? '')}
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
          </>
        )}
      </div>
    </div>
  );
}
