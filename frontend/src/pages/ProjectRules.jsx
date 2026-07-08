import { useEffect, useMemo, useRef, useState } from 'react';
import {
  Button, Card, Dropdown, Space, Spin, Typography,
} from 'antd';
import { DownOutlined, FileTextOutlined } from '@ant-design/icons';
import Editor from '@monaco-editor/react';
import { useParams } from 'react-router-dom';
import HeaderActionsPortal from '../components/HeaderActionsPortal.jsx';
import MarkdownPreview from '../components/MarkdownPreview.jsx';
import { apiRequest } from '../api/request.js';
import { message } from '../ui/notifications.js';
import { useThemeMode } from '../theme/ThemeContext.jsx';
import { configureMonacoThemes, getMonacoThemeName } from '../utils/monacoTheme.js';
import { splitMarkdownFrontmatter } from '../utils/frontmatter.js';

const { Text, Title } = Typography;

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

export default function ProjectRules() {
  const { projectId } = useParams();
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const editorRef = useRef(null);
  const previewRef = useRef(null);
  const isSyncingScroll = useRef(false);
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [templateLoading, setTemplateLoading] = useState(false);
  const [resourceVersion, setResourceVersion] = useState(0);
  const [rulesMarkdown, setRulesMarkdown] = useState('');
  const [rulesMaterializationPolicy, setRulesMaterializationPolicy] = useState('REPO_DEFINED');
  const [loadedTemplateLabel, setLoadedTemplateLabel] = useState('');
  const [loadedTemplateTargetFile, setLoadedTemplateTargetFile] = useState('');
  const [showTemplatePickerState, setShowTemplatePickerState] = useState(false);
  const previewContent = useMemo(() => splitMarkdownFrontmatter(rulesMarkdown), [rulesMarkdown]);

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
        setShowTemplatePickerState(!response?.rules_markdown?.trim());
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
      setShowTemplatePickerState(false);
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
    <div className="rule-editor-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Space>
            <Dropdown
              trigger={['click']}
              menu={{
                items: TEMPLATE_OPTIONS.map((item) => ({ key: item.key, label: item.label })),
                onClick: ({ key }) => loadRulesTemplate(key),
              }}
            >
              <Button
                loading={templateLoading}
                disabled={loading || saving}
                icon={<DownOutlined />}
                iconPosition="end"
              >
                Load template
              </Button>
            </Dropdown>
            <Button type="primary" onClick={saveProjectRules} loading={saving} disabled={loading || templateLoading}>
              Save
            </Button>
          </Space>
        </div>
      </HeaderActionsPortal>

      <div className="split-layout rule-editor-layout">
        <Card className="editor-panel">
          {loading ? (
            <div className="editor-pane-body" style={{ display: 'grid', placeItems: 'center' }}>
              <Spin />
            </div>
          ) : showTemplatePickerState ? (
            <div className="project-rules-empty-grid">
              <div className="project-rules-empty-pane">
                <div className="project-rules-empty-icon">
                  <FileTextOutlined />
                </div>
                <Text strong>Select a template</Text>
                <Text className="muted">Choose `Load template` to start with rules markdown for the target agent.</Text>
              </div>
              <div className="project-rules-empty-pane">
                <div className="project-rules-empty-icon">
                  <FileTextOutlined />
                </div>
                <Text strong>Preview appears here</Text>
                <Text className="muted">After template selection the page opens editor and preview side by side.</Text>
              </div>
            </div>
          ) : (
            <div className="editor-split">
              <div className="editor-pane">
                <div className="rule-editor-pane-header">
                  <Text strong>{loadedTemplateTargetFile ? `Editor · ${loadedTemplateTargetFile}` : 'Editor'}</Text>
                  {loadedTemplateLabel ? (
                    <span className="rule-template-chip">{loadedTemplateLabel}</span>
                  ) : null}
                </div>
                <div className="editor-pane-body">
                  <Editor
                    height="100%"
                    defaultLanguage="markdown"
                    value={rulesMarkdown}
                    onChange={(value) => setRulesMarkdown(value ?? '')}
                    onMount={(editor, monaco) => {
                      editorRef.current = editor;
                      if (monaco) {
                        configureMonacoThemes(monaco);
                        monaco.editor.setTheme(monacoTheme);
                      }
                      editor.onDidScrollChange(() => {
                        if (isSyncingScroll.current) return;
                        const previewEl = previewRef.current;
                        if (!previewEl) return;
                        const layout = editor.getLayoutInfo();
                        const editorScrollRange = editor.getScrollHeight() - layout.height;
                        const editorRatio = editorScrollRange > 0
                          ? editor.getScrollTop() / editorScrollRange
                          : 0;
                        const previewScrollRange = previewEl.scrollHeight - previewEl.clientHeight;
                        isSyncingScroll.current = true;
                        previewEl.scrollTop = previewScrollRange * editorRatio;
                        requestAnimationFrame(() => {
                          isSyncingScroll.current = false;
                        });
                      });
                    }}
                    options={{
                      minimap: { enabled: false },
                      selectionHighlight: false,
                      occurrencesHighlight: 'off',
                      wordHighlight: 'off',
                      wordHighlightDelay: 0,
                      renderLineHighlight: 'none',
                      fontFamily: "'Monaco', 'Menlo', 'Ubuntu Mono', 'Consolas', 'source-code-pro', monospace",
                      fontSize: 14,
                      lineHeight: 25,
                      wordWrap: 'on',
                      scrollBeyondLastLine: false,
                    }}
                    theme={monacoTheme}
                  />
                </div>
              </div>
              <div className="editor-pane">
                <div className="rule-editor-pane-header">
                  <Text strong>Preview</Text>
                  {loadedTemplateTargetFile ? (
                    <span className="rule-template-chip">{loadedTemplateTargetFile}</span>
                  ) : null}
                </div>
                <div
                  className="editor-pane-body"
                  ref={previewRef}
                  onScroll={(event) => {
                    if (isSyncingScroll.current) return;
                    const editor = editorRef.current;
                    if (!editor) return;
                    const target = event.currentTarget;
                    const previewScrollRange = target.scrollHeight - target.clientHeight;
                    const ratio = previewScrollRange > 0 ? target.scrollTop / previewScrollRange : 0;
                    const scrollHeight = editor.getScrollHeight();
                    const layout = editor.getLayoutInfo();
                    const editorScrollRange = scrollHeight - layout.height;
                    isSyncingScroll.current = true;
                    editor.setScrollTop(editorScrollRange * ratio);
                    requestAnimationFrame(() => {
                      isSyncingScroll.current = false;
                    });
                  }}
                >
                  {previewContent.frontmatter ? (
                    <pre className="frontmatter-block">{`---\n${previewContent.frontmatter}\n---`}</pre>
                  ) : null}
                  <MarkdownPreview markdown={previewContent.body} />
                </div>
              </div>
            </div>
          )}
        </Card>

        <Card className="project-rules-side-panel">
          <div className="rule-fields-header">
            <Title level={5} style={{ margin: 0 }}>Materialization policy</Title>
          </div>
          <Text className="muted">Defines which project rules runtime applies during flow execution.</Text>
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
            <Text strong>{selectedMaterializationOption.label}</Text>
            <Text className="muted">{selectedMaterializationOption.explanation}</Text>
          </div>
        </Card>
      </div>
    </div>
  );
}
