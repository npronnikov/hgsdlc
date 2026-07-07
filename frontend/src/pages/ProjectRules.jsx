import { useEffect, useRef, useState } from 'react';
import {
  Button, Card, Select, Space, Spin, Typography,
} from 'antd';
import Editor from '@monaco-editor/react';
import { useParams } from 'react-router-dom';
import HeaderActionsPortal from '../components/HeaderActionsPortal.jsx';
import MarkdownPreview from '../components/MarkdownPreview.jsx';
import { apiRequest } from '../api/request.js';
import { message } from '../ui/notifications.js';
import { useThemeMode } from '../theme/ThemeContext.jsx';
import { configureMonacoThemes, getMonacoThemeName } from '../utils/monacoTheme.js';

const { Text, Title } = Typography;

const MATERIALIZATION_OPTIONS = [
  { value: 'REPO_DEFINED', label: 'Repo defined' },
  { value: 'PROJECT_DEFINED', label: 'Project defined' },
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
  const [resourceVersion, setResourceVersion] = useState(0);
  const [rulesMarkdown, setRulesMarkdown] = useState('');
  const [rulesMaterializationPolicy, setRulesMaterializationPolicy] = useState('REPO_DEFINED');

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

  return (
    <div className="rule-editor-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Space>
            <Button type="primary" onClick={saveProjectRules} loading={saving} disabled={loading}>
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
          ) : (
            <div className="editor-split">
              <div className="editor-pane">
                <Text strong>Editor</Text>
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
                <Text strong>Preview</Text>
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
                  <MarkdownPreview markdown={rulesMarkdown} />
                </div>
              </div>
            </div>
          )}
        </Card>

        <Card>
          <div className="rule-fields-header">
            <Title level={5} style={{ margin: 0 }}>Project rules</Title>
            <span className="rule-version-pill">project</span>
          </div>
          <div style={{ marginTop: 8 }}>
            <Text className="muted">Materialization policy</Text>
            <Select
              value={rulesMaterializationPolicy}
              onChange={setRulesMaterializationPolicy}
              options={MATERIALIZATION_OPTIONS}
              style={{ width: '100%', marginTop: 4 }}
              disabled={loading || saving}
            />
          </div>
          <div style={{ marginTop: 12 }}>
            <Text className="muted">How runtime should handle project rules during bootstrap.</Text>
          </div>
          <div style={{ marginTop: 12 }}>
            <Text className="muted">`Repo defined` keeps repository-owned rules primary. `Project defined` forces rules from this page.</Text>
          </div>
        </Card>
      </div>
    </div>
  );
}
