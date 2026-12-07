/**
 * ProjectSettingsPage — страница настроек проекта. 1:1 перенос pages/ProjectSettings.jsx.
 *
 * Использует useProjectSettings для state; UI — презентационный с двумя формами
 * (Templates / Repositories) + третья секция (Project rules) рендерится через
 * ProjectRulesSection (перенос pages/ProjectRules.jsx).
 */

import { Button, Form, Input, Modal, Radio, Select, Space, Spin, Tabs, Tag } from 'antd';
import { useState } from 'react';
import { MonacoEditor as Editor } from '@shared/ui/MonacoEditor';
import { MinusCircleOutlined, PlusOutlined } from '@ant-design/icons';
import { Link, useParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import {
  canEditProjectSettings,
  canEditMcpSettings,
  configureMonacoThemes,
  getMonacoThemeName,
  useAuth,
  useThemeMode,
} from '@shared/index';
import { validateRepositoryMatchesProvider } from '../../lib';
import {
  useProjectSettings,
  PROJECT_SETTINGS_SECTIONS,
  REPOSITORIES_SECTION,
  COMMIT_TEMPLATES_SECTION,
  PROJECT_RULES_SECTION,
  LAUNCH_PROFILES_SECTION,
  EXTERNAL_GATES_SECTION,
  MCP_SERVERS_SECTION,
  WEBHOOKS_SECTION,
} from '../hooks';
import type { ScmProviderConfig, TemplateDefaultFlags } from '../hooks';
import { ProjectRulesSection } from './ProjectRulesSection';
import { LaunchProfilesSection } from './LaunchProfilesSection';
import { ExternalGatesSection } from './ExternalGatesSection';
import { ProjectWebhooksSection } from './ProjectWebhooksSection';
import { McpServersSection } from '@domains/platform/settings';

const BASE_EDITOR_OPTIONS = {
  minimap: { enabled: false },
  scrollBeyondLastLine: false,
  automaticLayout: true,
  wordWrap: 'on' as const,
  fontFamily: "'Monaco', 'Menaco', 'Ubuntu Mono', 'Consolas', 'source-code-pro', monospace",
  fontSize: 13,
  lineHeight: 20,
};

function deriveRepositoryAlias(repoUrl: string): string {
  const normalized = String(repoUrl || '').trim().replace(/\\/g, '/');
  const tail = normalized.split(/[/:]/).filter(Boolean).pop() || '';
  return tail
    .replace(/\.git$/i, '')
    .replace(/[^A-Za-z0-9._-]/g, '-')
    .replace(/^-+|-+$/g, '');
}

function SettingSection({
  title,
  desc,
  children,
  last,
  extra,
}: {
  title: string;
  desc?: string;
  children: React.ReactNode;
  last?: boolean;
  extra?: React.ReactNode;
}): JSX.Element {
  return (
    <div
      style={{
        marginBottom: last ? 0 : 28,
        paddingBottom: last ? 0 : 24,
        borderBottom: last ? 'none' : '1px solid var(--border)',
      }}
    >
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap', marginBottom: 4 }}>
        <h3 style={{ margin: 0, fontSize: 14, fontWeight: 600 }}>{title}</h3>
        {extra}
      </div>
      {desc && (
        <p style={{ margin: '0 0 14px', color: 'var(--text-muted)', fontSize: 12.5 }}>{desc}</p>
      )}
      <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>{children}</div>
    </div>
  );
}

function RepositoryFormList({
  form,
  scmProviders,
}: {
  form: ReturnType<typeof Form.useForm>[0];
  scmProviders: ScmProviderConfig[];
}): JSX.Element {
  const { t } = useTranslation();
  const validateRepositoryUrlForProvider = (_: unknown, value: string): Promise<void> => {
    const provider = scmProviders.find((item) => item.id === form.getFieldValue('scm_provider_id'));
    const providerLike = provider
      ? { api_base_url: provider.api_base_url || undefined, name: provider.name }
      : null;
    const validation = validateRepositoryMatchesProvider(value, providerLike, t);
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
                  gridTemplateColumns:
                    'minmax(92px, 120px) minmax(0, 1fr) minmax(92px, 120px) 32px',
                  gap: 8,
                  alignItems: 'start',
                }}
              >
                <Form.Item
                  {...fieldProps}
                  name={[field.name, 'alias']}
                  rules={[{ required: true, message: t('projectSettings.aliasRequired') }]}
                  style={{ marginBottom: 0 }}
                >
                  <Input placeholder={t('projectSettings.aliasPlaceholder')} />
                </Form.Item>
                <Form.Item
                  {...fieldProps}
                  name={[field.name, 'repo_url']}
                  rules={[
                    { required: true, message: t('projectSettings.enterRepoUrl') },
                    { validator: validateRepositoryUrlForProvider },
                  ]}
                  style={{ marginBottom: 0 }}
                >
                  <Input
                    aria-label={index === 0 ? t('projectSettings.repoUrlAria') : t('projectSettings.repoUrlAriaN', { index: index + 1 })}
                    placeholder="git@example.com:org/repo.git"
                    onBlur={(event) => {
                      const currentAlias = form.getFieldValue([
                        'repositories',
                        field.name,
                        'alias',
                      ]) as string | undefined;
                      if (!currentAlias) {
                        form.setFieldValue(
                          ['repositories', field.name, 'alias'],
                          deriveRepositoryAlias(event.target.value),
                        );
                      }
                    }}
                  />
                </Form.Item>
                <Form.Item
                  {...fieldProps}
                  name={[field.name, 'default_branch']}
                  style={{ marginBottom: 0 }}
                >
                  <Input
                    aria-label={index === 0 ? t('projectSettings.defaultBranchAria') : t('projectSettings.defaultBranchAriaN', { index: index + 1 })}
                    placeholder="main"
                  />
                </Form.Item>
                <Button
                  type="text"
                  icon={<MinusCircleOutlined />}
                  disabled={index === 0}
                  aria-label={t('projectSettings.removeRepoAria', { index: index + 1 })}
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
            {t('projectSettings.repository')}
          </Button>
        </Space>
      )}
    </Form.List>
  );
}

interface TemplateEditorProps {
  name: keyof TemplateDefaultFlags;
  label: string;
  hint: string;
  variableScope: 'publication' | 'approval' | 'takeover' | 'failure';
  isDefault: boolean;
  height?: number;
  monacoTheme: string;
}

type TemplateField = keyof TemplateDefaultFlags;

const TEMPLATE_TABS: {
  name: TemplateField;
  tabLabelKey: string;
  labelKey: string;
  hintKey: string;
  variableScope: TemplateEditorProps['variableScope'];
  height: number;
}[] = [
  { name: 'publish_commit_message_template', tabLabelKey: 'projectSettings.templateTabPublication', labelKey: 'projectSettings.commitMessageTemplate', hintKey: 'projectSettings.commitMessageTemplateHint', variableScope: 'publication', height: 190 },
  { name: 'human_approval_commit_message_template', tabLabelKey: 'projectSettings.templateTabApproval', labelKey: 'projectSettings.humanApprovalCommitTemplate', hintKey: 'projectSettings.humanApprovalCommitTemplateHint', variableScope: 'approval', height: 190 },
  { name: 'takeover_snapshot_commit_message_template', tabLabelKey: 'projectSettings.templateTabTakeover', labelKey: 'projectSettings.takeoverSnapshotCommitTemplate', hintKey: 'projectSettings.takeoverSnapshotCommitTemplateHint', variableScope: 'takeover', height: 190 },
  { name: 'failure_snapshot_commit_message_template', tabLabelKey: 'projectSettings.templateTabFailure', labelKey: 'projectSettings.failureSnapshotCommitTemplate', hintKey: 'projectSettings.failureSnapshotCommitTemplateHint', variableScope: 'failure', height: 190 },
  { name: 'publish_pr_title_template', tabLabelKey: 'projectSettings.prTitleTemplate', labelKey: 'projectSettings.prTitleTemplate', hintKey: 'projectSettings.prTitleTemplateHint', variableScope: 'publication', height: 90 },
  { name: 'publish_pr_body_template', tabLabelKey: 'projectSettings.prBodyTemplate', labelKey: 'projectSettings.prBodyTemplate', hintKey: 'projectSettings.prBodyTemplateHint', variableScope: 'publication', height: 240 },
];

function TemplateTabLabel({
  name,
  label,
  form,
  isDirty,
}: {
  name: TemplateField;
  label: string;
  form: ReturnType<typeof Form.useForm>[0];
  isDirty: (field: TemplateField) => boolean;
}): JSX.Element {
  const { t } = useTranslation();
  const value = Form.useWatch(name, form);
  const dirty = value !== undefined && isDirty(name);

  return (
    <span className="project-template-tab-label">
      {label}
      {dirty && (
        <span
          className="project-template-tab-dirty"
          role="img"
          aria-label={t('projectSettings.templateUnsavedChanges')}
          title={t('projectSettings.templateUnsavedChanges')}
        />
      )}
    </span>
  );
}

const COMMON_TEMPLATE_VARIABLES = [
  { labelKey: 'projectSettings.templateVariablesRun', paths: ['run.id', 'run.flow', 'run.target_branch', 'run.work_branch', 'run.feature_request', 'run.created_by'] },
  { labelKey: 'projectSettings.templateVariablesEnv', paths: ['env["KEY"]'] },
  { labelKey: 'projectSettings.templateVariablesStep', paths: ['step["node-id"]["field"]'] },
];

const GATE_TEMPLATE_VARIABLES = [
  { labelKey: 'projectSettings.templateVariablesGate', paths: ['gate.id', 'gate.node_id', 'gate.kind', 'gate.status'] },
  { labelKey: 'projectSettings.templateVariablesComment', paths: ['gate.comment', 'comment'] },
];

const TEMPLATE_VARIABLES_BY_SCOPE = {
  publication: COMMON_TEMPLATE_VARIABLES,
  approval: [
    ...COMMON_TEMPLATE_VARIABLES,
    ...GATE_TEMPLATE_VARIABLES,
    { labelKey: 'projectSettings.templateVariablesApprover', paths: ['approver.username'] },
  ],
  takeover: [
    ...COMMON_TEMPLATE_VARIABLES,
    ...GATE_TEMPLATE_VARIABLES,
    { labelKey: 'projectSettings.templateVariablesTakeover', paths: ['takeover.username', 'takeover.comment'] },
  ],
  failure: [
    { labelKey: 'projectSettings.templateVariablesRun', paths: ['run.id', 'run.flow', 'run.target_branch', 'run.work_branch', 'run.feature_request', 'run.created_by'] },
    { labelKey: 'projectSettings.templateVariablesEnv', paths: ['env["KEY"]'] },
    { labelKey: 'projectSettings.templateVariablesSnapshot', paths: ['snapshot.operation_id', 'snapshot.source_head', 'snapshot.node_id'] },
    { labelKey: 'projectSettings.templateVariablesRepository', paths: ['repository.alias'] },
  ],
} as const;

function TemplateEditor({
  name,
  label,
  hint,
  variableScope,
  isDefault,
  height = 170,
  monacoTheme,
}: TemplateEditorProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <div
      style={{
        padding: '10px 12px',
        border: '1px solid var(--border)',
        borderRadius: 6,
        background: 'var(--surface)',
      }}
    >
      <div
        style={{
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'flex-start',
          gap: 12,
          marginBottom: 10,
        }}
      >
        <div>
          <div style={{ fontSize: 13, fontWeight: 500 }}>{label}</div>
          <div style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }}>{hint}</div>
        </div>
        {isDefault ? (
          <Tag style={{ margin: 0 }}>{t('projectSettings.templateDefault')}</Tag>
        ) : (
          <Tag color="blue" style={{ margin: 0 }}>
            {t('projectSettings.templateOverride')}
          </Tag>
        )}
      </div>
      <div style={{ border: '1px solid var(--border)', borderRadius: 6, overflow: 'hidden' }}>
        <Form.Item
          name={name}
          noStyle
          trigger="onChange"
          getValueFromEvent={(value: string) => value ?? ''}
          getValueProps={(value: string) => ({ value: value ?? '' })}
          rules={[{ required: true, message: t('projectSettings.templateRequired', { label }) }]}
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
      <details data-testid={`template-variables-${name}`} style={{ marginTop: 10, fontSize: 12.5 }}>
        <summary style={{ cursor: 'pointer' }}>{t('projectSettings.templateVariables')}</summary>
        <div style={{ display: 'grid', gap: 8, marginTop: 8, color: 'var(--text-muted)' }}>
          {TEMPLATE_VARIABLES_BY_SCOPE[variableScope].map(({ labelKey, paths }) => (
            <div key={labelKey}>
              <strong>{t(labelKey)}:</strong>{' '}
              {paths.map((path, index) => (
                <span key={path}>
                  {index > 0 ? ', ' : null}
                  <code>{'${' + path + '}'}</code>
                </span>
              ))}
            </div>
          ))}
          <div>{t(variableScope === 'failure'
            ? 'projectSettings.templateVariablesFailureHelp'
            : 'projectSettings.templateVariablesDynamicHelp')}</div>
        </div>
      </details>
    </div>
  );
}

export function ProjectSettingsPage(): JSX.Element {
  const { user } = useAuth();
  return canEditProjectSettings(user)
    ? <EditableProjectSettingsPage />
    : <ReadOnlyProjectSettingsPage />;
}

function ReadOnlyProjectSettingsPage(): JSX.Element {
  const { t } = useTranslation();
  const { projectId } = useParams<{ projectId: string }>();
  const [section, setSection] = useState<typeof WEBHOOKS_SECTION | typeof MCP_SERVERS_SECTION>(WEBHOOKS_SECTION);

  return (
    <div className="settings-page">
      <div className="settings-body">
        <nav className="settings-subnav">
          <button type="button" className={`settings-subnav-item ${section === WEBHOOKS_SECTION ? 'active' : ''}`}
            onClick={() => setSection(WEBHOOKS_SECTION)}>{t('projectSettings.sectionWebhooks')}</button>
          <button type="button" className={`settings-subnav-item ${section === MCP_SERVERS_SECTION ? 'active' : ''}`}
            onClick={() => setSection(MCP_SERVERS_SECTION)}>{t('projectSettings.sectionMcp')}</button>
        </nav>
        <div className="settings-content project-settings-content">
          <div className="settings-section-header">
            <h1>{t(section === WEBHOOKS_SECTION ? 'projectSettings.sectionWebhooks' : 'projectSettings.sectionMcp')}</h1>
            <p>{t(section === WEBHOOKS_SECTION ? 'projectSettings.descWebhooks' : 'projectSettings.descMcp')}</p>
          </div>
          {projectId && section === WEBHOOKS_SECTION ? <ProjectWebhooksSection key={projectId} projectId={projectId} readOnly /> : null}
          {projectId && section === MCP_SERVERS_SECTION ? <McpServersSection key={projectId} projectId={projectId} readOnly /> : null}
        </div>
      </div>
    </div>
  );
}

function EditableProjectSettingsPage(): JSX.Element {
  const { t } = useTranslation();
  const { projectId } = useParams<{ projectId: string }>();
  const { user } = useAuth();
  const canManageExternalGates = canEditProjectSettings(user);
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const [commitView, setCommitView] = useState<'templates' | 'authorship'>('templates');
  const [activeTemplate, setActiveTemplate] = useState<TemplateField>('publish_commit_message_template');
  const {
    project,
    scmProviders,
    loading,
    saving,
    templateOperationPending,
    templateResetPending,
    commitIdentityMode,
    hasUnsavedCommitSettings,
    setCommitIdentityMode,
    authorshipSaving,
    saveCommitSettings,
    activeSection,
    setActiveSection,
    defaultFlags,
    form,
    repositoryForm,
    hasRepositoryMismatch,
    saveTemplates,
    resetTemplates,
    hasUnsavedTemplateChanges,
    isTemplateFieldDirty,
    saveRepositories,
    onRulesSaved,
  } = useProjectSettingsSettings(projectId);

  const isCommitTemplatesSection = activeSection === COMMIT_TEMPLATES_SECTION;
  const isRepositoriesSection = activeSection === REPOSITORIES_SECTION;
  const visibleSections = PROJECT_SETTINGS_SECTIONS.filter(
    (section) => section.key !== EXTERNAL_GATES_SECTION || canManageExternalGates,
  );
  const sectionMeta = visibleSections.find((section) => section.key === activeSection);

  return (
    <div className="settings-page">
      <HeaderActionsPortal>
        {isRepositoriesSection || isCommitTemplatesSection ? (
          <div className="page-header page-header-controls">
            <Space>
              <Button
                type="primary"
                onClick={
                  isRepositoriesSection
                    ? () => repositoryForm.submit()
                    : commitView === 'authorship'
                      ? () => { void saveCommitSettings(); }
                      : () => form.submit()
                }
                loading={isCommitTemplatesSection && commitView === 'authorship' ? authorshipSaving : saving}
                disabled={(isRepositoriesSection && hasRepositoryMismatch)
                  || (isCommitTemplatesSection && (commitView === 'authorship'
                    ? loading || authorshipSaving || !hasUnsavedCommitSettings
                    : templateOperationPending))}
              >
                {t('common.save')}
              </Button>
            </Space>
          </div>
        ) : null}
      </HeaderActionsPortal>

      <div className="settings-body">
        <nav className="settings-subnav">
          {visibleSections.map((section) => (
            <div
              key={section.key}
              className={`settings-subnav-item${activeSection === section.key ? ' active' : ''}`}
              onClick={() => setActiveSection(section.key)}
            >
              {t(section.titleKey)}
            </div>
          ))}
        </nav>

        <div
          className={`settings-content project-settings-content${activeSection === PROJECT_RULES_SECTION ? ' project-rules-settings-content' : ''}`}
        >
          <div className="settings-section-header">
            <h1>{sectionMeta ? t(sectionMeta.titleKey) : activeSection}</h1>
            <p>{sectionMeta ? t(sectionMeta.descKey) : ''}</p>
          </div>

          {isRepositoriesSection ? (
            loading ? (
              <div style={{ minHeight: 260, display: 'grid', placeItems: 'center' }}>
                <Spin />
              </div>
            ) : (
              <Form
                form={repositoryForm}
                layout="vertical"
                onFinish={(values) => {
                  void saveRepositories(
                    values as {
                      scm_provider_id?: string;
                      repositories: { repo_url?: string }[];
                    },
                  );
                }}
              >
                <SettingSection
                  title={t('projectSettings.runtimeRepositories')}
                  desc={t('projectSettings.descRepositories')}
                  last
                >
                  <Form.Item
                    label={t('projectSettings.scmProvider')}
                    name="scm_provider_id"
                    rules={[{ required: true, message: t('projectSettings.selectScmProvider') }]}
                  >
                    <Select
                      options={scmProviders.filter((provider) => provider.enabled === true).map((provider) => ({
                        value: provider.id,
                        label: provider.name,
                      }))}
                      placeholder={t('projectSettings.selectProvider')}
                    />
                  </Form.Item>
                  <Form.Item
                    label={t('projectSettings.repositories')}
                    required
                    extra={t('projectSettings.repositoriesExtra')}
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
              <Tabs
                activeKey={commitView}
                onChange={(key) => setCommitView(key as 'templates' | 'authorship')}
                items={[
                  {
                    key: 'templates',
                    label: t('projectSettings.commitTemplatesTab'),
                    children: (
                      <Form
                        form={form}
                        component={false}
                        onFinish={(values) => {
                          void saveTemplates(values as Record<string, string>);
                        }}
                        onFinishFailed={({ errorFields }) => {
                          const firstInvalidTemplate = errorFields[0]?.name[0];
                          if (typeof firstInvalidTemplate === 'string'
                            && TEMPLATE_TABS.some((template) => template.name === firstInvalidTemplate)) {
                            setActiveTemplate(firstInvalidTemplate as TemplateField);
                          }
                        }}
                      >
                        <SettingSection
                          title={t('projectSettings.runtimeCommits')}
                          desc={t('projectSettings.runtimeCommitsDesc')}
                          extra={
                            <Button
                              loading={templateResetPending}
                              disabled={loading || templateOperationPending || Object.values(defaultFlags).every(Boolean)}
                              onClick={() => {
                                const hasDraft = hasUnsavedTemplateChanges();
                                Modal.confirm({
                                  title: t('projectSettings.restoreAllTemplates'),
                                  content: <>
                                    {t('projectSettings.restoreAllTemplatesConfirm')}
                                    {hasDraft && <p>{t('projectSettings.restoreAllTemplatesDraftWarning')}</p>}
                                  </>,
                                  onOk: () => resetTemplates(),
                                });
                              }}
                            >
                              {t('projectSettings.restoreAllTemplates')}
                            </Button>
                          }
                          last
                        >
                          <Tabs
                            className="project-template-tabs"
                            size="small"
                            activeKey={activeTemplate}
                            onChange={(key) => setActiveTemplate(key as TemplateField)}
                            items={TEMPLATE_TABS.map((template) => ({
                              key: template.name,
                              forceRender: true,
                              label: (
                                <TemplateTabLabel
                                  name={template.name}
                                  label={t(template.tabLabelKey)}
                                  form={form}
                                  isDirty={isTemplateFieldDirty}
                                />
                              ),
                              children: (
                                <TemplateEditor
                                  name={template.name}
                                  label={t(template.labelKey)}
                                  hint={t(template.hintKey)}
                                  variableScope={template.variableScope}
                                  isDefault={defaultFlags[template.name]}
                                  height={template.height}
                                  monacoTheme={monacoTheme}
                                />
                              ),
                            }))}
                          />
                        </SettingSection>
                      </Form>
                    ),
                  },
                  {
                    key: 'authorship',
                    label: t('projectSettings.commitAuthorshipTab'),
                    children: (
                      <SettingSection
                        title={t('projectSettings.commitAuthorshipTab')}
                        desc={t('projectSettings.commitIdentityIntro')}
                        last
                      >
                        <Radio.Group
                          value={commitIdentityMode}
                          onChange={(event) => setCommitIdentityMode(event.target.value as 'technical' | 'platform_user')}
                          style={{ display: 'flex', flexDirection: 'column', gap: 16 }}
                        >
                          <div>
                            <Radio value="technical">{t('projectSettings.commitIdentityTechnical')}</Radio>
                            <p style={{ margin: '4px 0 0 24px', color: 'var(--text-muted)', fontSize: 12.5 }}>
                              {t('projectSettings.commitIdentityTechnicalHelp')}
                            </p>
                          </div>
                          <div>
                            <Radio value="platform_user">{t('projectSettings.commitIdentityPlatformUser')}</Radio>
                            <p style={{ margin: '4px 0 0 24px', color: 'var(--text-muted)', fontSize: 12.5 }}>
                              {t('projectSettings.commitIdentityPlatformUserHelp')}
                            </p>
                          </div>
                        </Radio.Group>
                        <p style={{ margin: 0, color: 'var(--text-muted)', fontSize: 12.5 }}>
                          {t('projectSettings.commitIdentityAutomaticHelp')}
                        </p>
                        <p style={{ margin: 0, color: 'var(--text-muted)', fontSize: 12.5 }}>
                          {t('projectSettings.commitIdentitySettingsHelp')}{' '}
                          <Link to="/settings?section=git">{t('projectSettings.commitIdentitySettingsLink')}</Link>.
                        </p>
                        <p style={{ margin: 0, color: 'var(--text-muted)', fontSize: 12.5 }}>
                          {t('projectSettings.commitIdentityDefaultsHelp')}
                        </p>
                      </SettingSection>
                    ),
                  },
                ]}
              />
            )
          ) : null}

          {activeSection === PROJECT_RULES_SECTION ? (
            <ProjectRulesSection projectId={projectId} embedded onRulesSaved={onRulesSaved} />
          ) : null}

          {activeSection === LAUNCH_PROFILES_SECTION && projectId ? (
            <LaunchProfilesSection projectId={projectId}
              repositoryAliases={(project?.repositories ?? []).map((repo) => repo.alias).filter((alias): alias is string => Boolean(alias))} />
          ) : null}
          {activeSection === EXTERNAL_GATES_SECTION && canManageExternalGates && projectId ? (
            <ExternalGatesSection projectId={projectId} />
          ) : null}
          {activeSection === MCP_SERVERS_SECTION && projectId ? (
            <McpServersSection key={projectId} projectId={projectId} readOnly={!canEditProjectSettings(user)} canDiagnoseStdio={canEditMcpSettings(user)} />
          ) : null}
          {activeSection === WEBHOOKS_SECTION && projectId ? (
            <ProjectWebhooksSection key={projectId} projectId={projectId}
              readOnly={!canEditProjectSettings(user)} />
          ) : null}
        </div>
      </div>
    </div>
  );
}

/** Thin alias to keep the wiring legible in JSX. */
function useProjectSettingsSettings(projectId: string | undefined) {
  return useProjectSettings(projectId);
}
