import { useEffect, useMemo, useState } from 'react';
import { Button, Form, Input, Select, Space, Spin, Tag } from 'antd';
import Editor from '@monaco-editor/react';
import { MinusCircleOutlined, PlusOutlined } from '@ant-design/icons';
import { useParams } from 'react-router-dom';
import HeaderActionsPortal from '../components/HeaderActionsPortal.jsx';
import { apiRequest } from '../api/request.js';
import { message } from '../ui/notifications.js';
import { useThemeMode } from '../theme/ThemeContext.jsx';
import { configureMonacoThemes, getMonacoThemeName } from '../utils/monacoTheme.js';
import ProjectRules from './ProjectRules.jsx';
import {
  hasRepositoryProviderMismatch,
  validateRepositoryMatchesProvider,
} from '../utils/scmProviderRepositoryMatch.js';

const PROJECT_SETTINGS_SECTIONS = [
  {
    key: 'Repositories',
    desc: 'Source repositories available to flows and runtime workspaces.',
  },
  {
    key: 'Commit message templates',
    desc: 'Publication and human approval commit templates for this project.',
  },
  {
    key: 'Project rules',
    desc: 'Runtime rules materialized for this project.',
  },
];

const REPOSITORIES_SECTION = 'Repositories';
const COMMIT_TEMPLATES_SECTION = 'Commit message templates';
const PROJECT_RULES_SECTION = 'Project rules';
const MAIN_REPOSITORY_ALIAS = 'main';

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

function deriveRepositoryAlias(repoUrl) {
  const normalized = String(repoUrl || '').trim().replace(/\\/g, '/');
  const tail = normalized.split(/[/:]/).filter(Boolean).pop() || '';
  return tail
    .replace(/\.git$/i, '')
    .replace(/[^A-Za-z0-9._-]/g, '-')
    .replace(/^-+|-+$/g, '');
}

function repositoriesForForm(project) {
  const repositories = Array.isArray(project?.repositories) && project.repositories.length > 0
    ? project.repositories
    : [{
        alias: MAIN_REPOSITORY_ALIAS,
        repo_url: '',
        default_branch: 'main',
      }];
  return repositories.map((repository, index) => ({
    alias: repository.alias || (index === 0 ? MAIN_REPOSITORY_ALIAS : ''),
    repo_url: repository.repo_url || '',
    default_branch: repository.default_branch || 'main',
  }));
}

function normalizeRepositories(values) {
  const rows = Array.isArray(values.repositories) ? values.repositories : [];
  return rows
    .map((repository, index) => {
      const repoUrl = repository?.repo_url?.trim() || '';
      const derivedAlias = deriveRepositoryAlias(repoUrl) || MAIN_REPOSITORY_ALIAS;
      return {
        alias: repository?.alias?.trim() || derivedAlias,
        repo_url: repoUrl,
        default_branch: repository?.default_branch?.trim() || 'main',
      };
    })
    .filter((repository) => repository.repo_url);
}

function RepositoryFormList({ form, scmProviders }) {
  const validateRepositoryUrlForProvider = (_, value) => {
    const provider = scmProviders.find((item) => item.id === form.getFieldValue('scm_provider_id'));
    const validation = validateRepositoryMatchesProvider(value, provider);
    return validation.valid ? Promise.resolve() : Promise.reject(new Error(validation.message));
  };

  return (
    <Form.List name="repositories">
      {(fields, { add, remove }) => (
        <Space direction="vertical" size={12} style={{ display: 'flex' }}>
          {fields.map((field, index) => {
            const { key, ...fieldProps } = field;
            return (
              <div
                key={key}
                style={{
                  display: 'grid',
                  gridTemplateColumns: 'minmax(92px, 120px) minmax(0, 1fr) minmax(92px, 120px) 32px',
                  gap: 8,
                  alignItems: 'start',
                }}
              >
                <Form.Item
                  {...fieldProps}
                  name={[field.name, 'alias']}
                  rules={[{ required: true, message: 'Alias is required' }]}
                  style={{ marginBottom: 0 }}
                >
                  <Input placeholder="alias" />
                </Form.Item>
                <Form.Item
                  {...fieldProps}
                  name={[field.name, 'repo_url']}
                  rules={[
                    { required: true, message: 'Enter repository URL' },
                    { validator: validateRepositoryUrlForProvider },
                  ]}
                  style={{ marginBottom: 0 }}
                >
                  <Input
                    aria-label={index === 0 ? 'Repository URL' : `Repository URL ${index + 1}`}
                    placeholder="git@example.com:org/repo.git"
                    onBlur={(event) => {
                      const currentAlias = form.getFieldValue(['repositories', field.name, 'alias']);
                      if (!currentAlias) {
                        form.setFieldValue(['repositories', field.name, 'alias'], deriveRepositoryAlias(event.target.value));
                      }
                    }}
                  />
                </Form.Item>
                <Form.Item
                  {...fieldProps}
                  name={[field.name, 'default_branch']}
                  style={{ marginBottom: 0 }}
                >
                  <Input aria-label={index === 0 ? 'Default branch' : `Default branch ${index + 1}`} placeholder="main" />
                </Form.Item>
                <Button
                  type="text"
                  icon={<MinusCircleOutlined />}
                  disabled={index === 0}
                  aria-label={`Remove repository ${index + 1}`}
                  onClick={() => remove(field.name)}
                />
              </div>
            );
          })}
          <Button
            type="dashed"
            icon={<PlusOutlined />}
            onClick={() => add({ alias: '', repo_url: '', default_branch: 'main' })}
          >
            Repository
          </Button>
        </Space>
      )}
    </Form.List>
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
  const [repositoryForm] = Form.useForm();
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const [activeSection, setActiveSection] = useState(COMMIT_TEMPLATES_SECTION);
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [project, setProject] = useState(null);
  const [scmProviders, setScmProviders] = useState([]);
  const [defaultFlags, setDefaultFlags] = useState({
    publish_commit_message_template: true,
    publish_pr_title_template: true,
    publish_pr_body_template: true,
    human_approval_commit_message_template: true,
  });
  const sectionMeta = PROJECT_SETTINGS_SECTIONS.find((section) => section.key === activeSection);
  const isCommitTemplatesSection = activeSection === COMMIT_TEMPLATES_SECTION;
  const isRepositoriesSection = activeSection === REPOSITORIES_SECTION;
  const selectedRepositoryProviderId = Form.useWatch('scm_provider_id', repositoryForm);
  const watchedRepositories = Form.useWatch('repositories', repositoryForm);
  const selectedRepositoryProvider = useMemo(
    () => scmProviders.find((provider) => provider.id === selectedRepositoryProviderId),
    [scmProviders, selectedRepositoryProviderId]
  );
  const hasRepositoryMismatch = useMemo(
    () => hasRepositoryProviderMismatch(watchedRepositories, selectedRepositoryProvider),
    [selectedRepositoryProvider, watchedRepositories]
  );

  const repositoryUrlFieldPathsWithValues = () => {
    const rows = repositoryForm.getFieldValue('repositories') || [];
    return rows
      .map((repository, index) => (String(repository?.repo_url || '').trim() ? ['repositories', index, 'repo_url'] : null))
      .filter(Boolean);
  };

  const revalidateRepositoryUrls = () => {
    const paths = repositoryUrlFieldPathsWithValues();
    if (paths.length === 0) {
      return;
    }
    setTimeout(() => {
      repositoryForm.validateFields(paths).catch(() => {});
    }, 0);
  };

  useEffect(() => {
    if (!isRepositoriesSection) {
      return;
    }
    revalidateRepositoryUrls();
  }, [isRepositoriesSection, selectedRepositoryProviderId]);

  useEffect(() => {
    let active = true;
    const loadSettings = async () => {
      setLoading(true);
      try {
        const [projectData, data, providersData] = await Promise.all([
          apiRequest(`/projects/${projectId}`),
          apiRequest(`/projects/${projectId}/publication-templates`),
          apiRequest('/settings/scm-providers').catch(() => []),
        ]);
        if (!active) {
          return;
        }
        setProject(projectData);
        setScmProviders(Array.isArray(providersData) ? providersData : []);
        repositoryForm.setFieldsValue({
          scm_provider_id: projectData?.scm_provider_id || undefined,
          repositories: repositoriesForForm(projectData),
        });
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
    loadSettings();
    return () => {
      active = false;
    };
  }, [form, projectId, repositoryForm]);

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

  const saveRepositories = async () => {
    try {
      const values = await repositoryForm.validateFields();
      const repositories = normalizeRepositories(values);
      const primaryRepository = repositories[0] || {};
      setSaving(true);
      const saved = await apiRequest(`/projects/${projectId}`, {
        method: 'PATCH',
        body: JSON.stringify({
          name: project?.name,
          description: project?.description || '',
          repo_url: primaryRepository.repo_url || '',
          default_branch: primaryRepository.default_branch || 'main',
          team_id: project?.team_id || undefined,
          scm_provider_id: values.scm_provider_id || undefined,
          resource_version: project?.resource_version,
          repositories,
        }),
      });
      setProject(saved);
      repositoryForm.setFieldsValue({
        scm_provider_id: saved?.scm_provider_id || undefined,
        repositories: repositoriesForForm(saved),
      });
      message.success('Project repositories saved');
    } catch (err) {
      if (!err?.errorFields) {
        message.errorFrom(err, 'Failed to save project repositories');
      }
    } finally {
      setSaving(false);
    }
  };

  return (
    <div className="settings-page">
      <HeaderActionsPortal>
        {isRepositoriesSection || isCommitTemplatesSection ? (
          <div className="page-header page-header-controls">
            <Space>
              <Button
                type="primary"
                onClick={isRepositoriesSection ? saveRepositories : saveTemplates}
                loading={saving}
                disabled={isRepositoriesSection && hasRepositoryMismatch}
              >
                Save
              </Button>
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

          {isRepositoriesSection ? (
            loading ? (
              <div style={{ minHeight: 260, display: 'grid', placeItems: 'center' }}>
                <Spin />
              </div>
            ) : (
              <Form form={repositoryForm} layout="vertical">
                <SettingSection title="Runtime repositories" desc="Source repositories available to flows and runtime workspaces." last>
                  <Form.Item
                    label="SCM provider"
                    name="scm_provider_id"
                    rules={[{ required: true, message: 'Select SCM provider' }]}
                  >
                    <Select
                      options={scmProviders.map((provider) => ({ value: provider.id, label: provider.name }))}
                      placeholder="Select provider"
                      onChange={revalidateRepositoryUrls}
                    />
                  </Form.Item>
                  <Form.Item
                    label="Repositories"
                    required
                    extra="The first row is used for legacy project defaults. Aliases are derived from URL when left blank."
                  >
                    <RepositoryFormList form={repositoryForm} scmProviders={scmProviders} />
                  </Form.Item>
                </SettingSection>
              </Form>
            )
          ) : null}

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
