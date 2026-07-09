import { useEffect, useState } from 'react';
import { Button, Form, Space, Spin, Tag } from 'antd';
import Editor from '@monaco-editor/react';
import { useParams } from 'react-router-dom';
import HeaderActionsPortal from '../components/HeaderActionsPortal.jsx';
import { apiRequest } from '../api/request.js';
import { message } from '../ui/notifications.js';
import { useThemeMode } from '../theme/ThemeContext.jsx';
import { configureMonacoThemes, getMonacoThemeName } from '../utils/monacoTheme.js';
import ProjectRules from './ProjectRules.jsx';

const PROJECT_SETTINGS_SECTIONS = [
  {
    key: 'Commit message templates',
    desc: 'Publication and human approval commit templates for this project.',
  },
  {
    key: 'Project rules',
    desc: 'Runtime rules materialized for this project.',
  },
];

const COMMIT_TEMPLATES_SECTION = 'Commit message templates';
const PROJECT_RULES_SECTION = 'Project rules';

const BASE_EDITOR_OPTIONS = {
  minimap: { enabled: false },
  scrollBeyondLastLine: false,
  automaticLayout: true,
  wordWrap: 'on',
  fontFamily: "'Monaco', 'Menlo', 'Ubuntu Mono', 'Consolas', 'source-code-pro', monospace",
  fontSize: 13,
  lineHeight: 20,
};

function SettingSection({ title, desc, children, last }) {
  return (
    <div style={{ marginBottom: last ? 0 : 28, paddingBottom: last ? 0 : 24, borderBottom: last ? 'none' : '1px solid var(--border)' }}>
      <h3 style={{ margin: '0 0 4px', fontSize: 14, fontWeight: 600 }}>{title}</h3>
      {desc && <p style={{ margin: '0 0 14px', color: 'var(--text-muted)', fontSize: 12.5 }}>{desc}</p>}
      <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
        {children}
      </div>
    </div>
  );
}

function TemplateEditor({ name, label, hint, isDefault, height = 170, monacoTheme }) {
  return (
    <div style={{ padding: '10px 12px', border: '1px solid var(--border)', borderRadius: 6, background: 'var(--surface)' }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', gap: 12, marginBottom: 10 }}>
        <div>
          <div style={{ fontSize: 13, fontWeight: 500 }}>{label}</div>
          <div style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }}>{hint}</div>
        </div>
        {isDefault ? <Tag style={{ margin: 0 }}>Default</Tag> : <Tag color="blue" style={{ margin: 0 }}>Override</Tag>}
      </div>
      <div style={{ border: '1px solid var(--border)', borderRadius: 6, overflow: 'hidden' }}>
        <Form.Item
          name={name}
          noStyle
          trigger="onChange"
          getValueFromEvent={(value) => value ?? ''}
          getValueProps={(value) => ({ value: value ?? '' })}
          rules={[{ required: true, message: `${label} is required` }]}
        >
          <Editor
            height={`${height}px`}
            language="markdown"
            beforeMount={configureMonacoThemes}
            theme={monacoTheme}
            options={BASE_EDITOR_OPTIONS}
            aria-label={label}
          />
        </Form.Item>
      </div>
    </div>
  );
}

export default function ProjectSettings() {
  const { projectId } = useParams();
  const [form] = Form.useForm();
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const [activeSection, setActiveSection] = useState(PROJECT_SETTINGS_SECTIONS[0].key);
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [defaultFlags, setDefaultFlags] = useState({
    publish_commit_message_template: true,
    publish_pr_title_template: true,
    publish_pr_body_template: true,
    human_approval_commit_message_template: true,
  });
  const sectionMeta = PROJECT_SETTINGS_SECTIONS.find((section) => section.key === activeSection);
  const isCommitTemplatesSection = activeSection === COMMIT_TEMPLATES_SECTION;

  useEffect(() => {
    let active = true;
    const loadTemplates = async () => {
      setLoading(true);
      try {
        const data = await apiRequest(`/projects/${projectId}/publication-templates`);
        if (!active) {
          return;
        }
        form.setFieldsValue({
          publish_commit_message_template: data?.publish_commit_message_template || '',
          publish_pr_title_template: data?.publish_pr_title_template || '',
          publish_pr_body_template: data?.publish_pr_body_template || '',
          human_approval_commit_message_template: data?.human_approval_commit_message_template || '',
        });
        setDefaultFlags({
          publish_commit_message_template: Boolean(data?.publish_commit_message_is_default),
          publish_pr_title_template: Boolean(data?.publish_pr_title_is_default),
          publish_pr_body_template: Boolean(data?.publish_pr_body_is_default),
          human_approval_commit_message_template: Boolean(data?.human_approval_commit_message_is_default),
        });
      } catch (err) {
        if (active) {
          message.errorFrom(err, 'Failed to load project settings');
        }
      } finally {
        if (active) {
          setLoading(false);
        }
      }
    };
    loadTemplates();
    return () => {
      active = false;
    };
  }, [form, projectId]);

  const saveTemplates = async () => {
    try {
      const values = await form.validateFields();
      setSaving(true);
      const saved = await apiRequest(`/projects/${projectId}/publication-templates`, {
        method: 'PUT',
        body: JSON.stringify({
          publish_commit_message_template: values.publish_commit_message_template,
          publish_pr_title_template: values.publish_pr_title_template,
          publish_pr_body_template: values.publish_pr_body_template,
          human_approval_commit_message_template: values.human_approval_commit_message_template,
        }),
      });
      setDefaultFlags({
        publish_commit_message_template: Boolean(saved?.publish_commit_message_is_default),
        publish_pr_title_template: Boolean(saved?.publish_pr_title_is_default),
        publish_pr_body_template: Boolean(saved?.publish_pr_body_is_default),
        human_approval_commit_message_template: Boolean(saved?.human_approval_commit_message_is_default),
      });
      message.success('Project settings saved');
    } catch (err) {
      if (!err?.errorFields) {
        message.errorFrom(err, 'Failed to save project settings');
      }
    } finally {
      setSaving(false);
    }
  };

  return (
    <div className="settings-page">
      <HeaderActionsPortal>
        {isCommitTemplatesSection ? (
          <div className="page-header page-header-controls">
            <Space>
              <Button type="primary" onClick={saveTemplates} loading={saving}>Save</Button>
            </Space>
          </div>
        ) : null}
      </HeaderActionsPortal>

      <div className="settings-body">
        <nav className="settings-subnav">
          {PROJECT_SETTINGS_SECTIONS.map(({ key }) => (
            <div
              key={key}
              className={`settings-subnav-item${activeSection === key ? ' active' : ''}`}
              onClick={() => setActiveSection(key)}
            >
              {key}
            </div>
          ))}
        </nav>

        <div className={`settings-content${activeSection === PROJECT_RULES_SECTION ? ' project-rules-settings-content' : ''}`}>
          <div className="settings-section-header">
            <h1>{activeSection}</h1>
            <p>{sectionMeta?.desc}</p>
          </div>

          {isCommitTemplatesSection ? (
            loading ? (
              <div style={{ minHeight: 260, display: 'grid', placeItems: 'center' }}>
                <Spin />
              </div>
            ) : (
              <Form form={form} component={false}>
                <SettingSection title="Runtime commits" desc="FreeMarker roots: run, env, step.<node_id>.<field>, gate, approver, comment." last>
                  <TemplateEditor
                    name="publish_commit_message_template"
                    label="Commit message template"
                    hint="Used for the final publication commit."
                    isDefault={defaultFlags.publish_commit_message_template}
                    height={190}
                    monacoTheme={monacoTheme}
                  />
                  <TemplateEditor
                    name="human_approval_commit_message_template"
                    label="Human approval commit template"
                    hint="Used for the intermediate commit created when a human approval gate is approved."
                    isDefault={defaultFlags.human_approval_commit_message_template}
                    height={190}
                    monacoTheme={monacoTheme}
                  />
                  <TemplateEditor
                    name="publish_pr_title_template"
                    label="PR title template"
                    hint="Used when opening or finding a publication pull request."
                    isDefault={defaultFlags.publish_pr_title_template}
                    height={90}
                    monacoTheme={monacoTheme}
                  />
                  <TemplateEditor
                    name="publish_pr_body_template"
                    label="PR body template"
                    hint="Markdown body for publication pull requests."
                    isDefault={defaultFlags.publish_pr_body_template}
                    height={240}
                    monacoTheme={monacoTheme}
                  />
                </SettingSection>
              </Form>
            )
          ) : null}

          {activeSection === PROJECT_RULES_SECTION ? <ProjectRules embedded /> : null}
        </div>
      </div>
    </div>
  );
}
