import { useEffect, useMemo, useState } from 'react';
import { Button, Card, Dropdown, Form, Input, Modal, Popover, Select, Space } from 'antd';
import { message } from '../ui/notifications.js';
import { DeleteOutlined, EditOutlined, MinusCircleOutlined, MoreOutlined, PlusOutlined, SettingOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import HeaderActionsPortal from '../components/HeaderActionsPortal.jsx';
import StatusTag from '../components/StatusTag.jsx';
import { useAuth } from '../auth/AuthContext.jsx';
import {
  canCreateProject,
  canEditProjectSettings,
  isAdmin,
  isFlowConfigurator,
} from '../auth/roleModel.js';
import { apiRequest } from '../api/request.js';
import { buildProjectAutonomyPath } from '../utils/projectAutonomy.js';
import {
  hasRepositoryProviderMismatch,
  validateRepositoryMatchesProvider,
} from '../utils/scmProviderRepositoryMatch.js';

const { TextArea } = Input;

const MAIN_REPOSITORY_ALIAS = 'main';
const PROJECT_CARD_VISIBLE_REPOSITORIES = 3;
const PROJECT_CARD_REPO_URL_LIMIT = 48;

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
        alias: (repository?.alias?.trim() || derivedAlias),
        repo_url: repoUrl,
        default_branch: repository?.default_branch?.trim() || 'main',
      };
    })
    .filter((repository) => repository.repo_url);
}

function repositoriesForCard(project) {
  const repositories = Array.isArray(project?.repositories) && project.repositories.length > 0
    ? project.repositories
    : [];
  return repositories
    .map((repository, index) => ({
      alias: repository?.alias || (index === 0 ? MAIN_REPOSITORY_ALIAS : `repo-${index + 1}`),
      repo_url: repository?.repo_url || '',
      default_branch: repository?.default_branch || 'main',
    }))
    .filter((repository) => repository.repo_url);
}

function shortenMiddle(value, maxLength = PROJECT_CARD_REPO_URL_LIMIT) {
  const text = String(value || '—');
  if (text.length <= maxLength) {
    return text;
  }
  const available = maxLength - 3;
  const headLength = Math.ceil(available * 0.58);
  const tailLength = available - headLength;
  return `${text.slice(0, headLength)}...${text.slice(-tailLength)}`;
}

function repositoryOverflowLabel(count) {
  return `+${count} more`;
}

function ProjectRepositoryRow({ repository }) {
  const repoUrl = repository.repo_url || '—';
  return (
    <div className="project-repository-row">
      <span className="project-repository-alias mono">{repository.alias}</span>
      <span className="project-repository-url mono" title={repoUrl}>
        {shortenMiddle(repoUrl)}
      </span>
      <span className="project-repository-branch mono" title={repository.default_branch}>
        {repository.default_branch}
      </span>
    </div>
  );
}

export default function Projects() {
  const { user } = useAuth();
  const navigate = useNavigate();
  const canAssignTeam = isAdmin(user) || isFlowConfigurator(user);
  const [projects, setProjects] = useState([]);
  const [teams, setTeams] = useState([]);
  const [scmProviders, setScmProviders] = useState([]);
  const [loading, setLoading] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [isModalOpen, setIsModalOpen] = useState(false);
  const [editingProject, setEditingProject] = useState(null);
  const [statusFilter, setStatusFilter] = useState('active');
  const [form] = Form.useForm();
  const lockedTeamId = user?.team_id || (!canAssignTeam && teams.length === 1 ? teams[0]?.id : undefined);
  const selectedScmProviderId = Form.useWatch('scm_provider_id', form);
  const watchedRepositories = Form.useWatch('repositories', form);

  const loadProjects = async () => {
    setLoading(true);
    try {
      const data = await apiRequest('/projects');
      setProjects(data || []);
      const teamsData = await apiRequest('/teams').catch(() => []);
      setTeams(Array.isArray(teamsData) ? teamsData : []);
      const providersData = await apiRequest('/settings/scm-providers').catch(() => []);
      setScmProviders(Array.isArray(providersData) ? providersData : []);
    } catch (err) {
      message.errorFrom(err, 'Failed to load projects');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    loadProjects();
  }, []);

  const openCreate = () => {
    setEditingProject(null);
    form.resetFields();
    form.setFieldsValue({
      repositories: repositoriesForForm({ repo_url: '', default_branch: 'main' }),
      scm_provider_id: scmProviders.length === 1 ? scmProviders[0].id : undefined,
    });
    if (!canAssignTeam && lockedTeamId) {
      form.setFieldsValue({ team_id: lockedTeamId });
    }
    setIsModalOpen(true);
  };

  useEffect(() => {
    if (!isModalOpen || canAssignTeam || editingProject || !lockedTeamId) {
      return;
    }
    if (form.getFieldValue('team_id') !== lockedTeamId) {
      form.setFieldsValue({ team_id: lockedTeamId });
    }
  }, [canAssignTeam, editingProject, form, isModalOpen, lockedTeamId]);

  useEffect(() => {
    if (!isModalOpen || editingProject || form.getFieldValue('scm_provider_id') || scmProviders.length !== 1) {
      return;
    }
    form.setFieldValue('scm_provider_id', scmProviders[0].id);
  }, [editingProject, form, isModalOpen, scmProviders]);

  const openEdit = (project) => {
    setEditingProject(project);
    form.setFieldsValue({
      name: project.name,
      description: project.description || '',
      scm_provider_id: project.scm_provider_id || undefined,
      repositories: repositoriesForForm(project),
      team_id: project.team_id || undefined,
    });
    setIsModalOpen(true);
  };

  const submitForm = async () => {
    try {
      const values = await form.validateFields();
      setSubmitting(true);
      const repositories = normalizeRepositories(values);
      const primaryRepository = repositories[0] || {};
      const payload = {
        name: values.name?.trim(),
        description: values.description?.trim() || '',
        repo_url: primaryRepository.repo_url || '',
        default_branch: primaryRepository.default_branch || 'main',
        team_id: values.team_id || undefined,
        scm_provider_id: values.scm_provider_id || undefined,
        repositories,
      };

      if (editingProject) {
        const response = await apiRequest(`/projects/${editingProject.id}`, {
          method: 'PATCH',
          body: JSON.stringify({
            ...payload,
            resource_version: editingProject.resource_version,
          }),
        });
        setProjects((prev) => prev.map((item) => (item.id === response.id ? response : item)));
        message.success('Project updated');
      } else {
        const response = await apiRequest('/projects', {
          method: 'POST',
          body: JSON.stringify(payload),
        });
        setProjects((prev) => [response, ...prev]);
        message.success('Project created');
      }
      setIsModalOpen(false);
      setEditingProject(null);
      form.resetFields();
    } catch (err) {
      if (err?.errorFields) {
        return;
      }
      message.errorFrom(err, 'Failed to save project');
    } finally {
      setSubmitting(false);
    }
  };

  const deleteProject = async (project) => {
    try {
      await apiRequest(`/projects/${project.id}`, {
        method: 'DELETE',
      });
      setProjects((prev) => prev.map((item) => (
        item.id === project.id
          ? { ...item, status: 'archived' }
          : item
      )));
      message.success('Project marked inactive');
    } catch (err) {
      message.errorFrom(err, 'Failed to mark project inactive');
    }
  };

  const projectMenuItems = (project) => ([
    ...(canEditProjectSettings(user)
      ? [{ key: 'settings', label: 'Project Settings', icon: <SettingOutlined /> }]
      : []),
    { key: 'edit', label: 'Edit', icon: <EditOutlined /> },
    {
      key: 'delete',
      label: 'Delete',
      icon: <DeleteOutlined />,
      danger: true,
      disabled: project.status === 'archived',
    },
  ]);

  const handleMenuClick = (project, key) => {
    if (key === 'settings') {
      navigate(`/projects/${project.id}/settings`);
      return;
    }
    if (key === 'edit') {
      openEdit(project);
      return;
    }
    if (key === 'delete') {
      Modal.confirm({
        title: `Mark project "${project.name}" inactive?`,
        content: 'Project will be hidden from active list but preserved in history.',
        okText: 'Mark inactive',
        okButtonProps: { danger: true },
        cancelText: 'Cancel',
        onOk: () => deleteProject(project),
      });
    }
  };

  const visibleProjects = useMemo(
    () => projects.filter((project) => (
      statusFilter === 'active'
        ? project.status === 'active'
        : project.status !== 'active'
    )),
    [projects, statusFilter]
  );
  const teamOptions = useMemo(
    () => teams.map((team) => ({ value: team.id, label: team.name })),
    [teams]
  );
  const scmProviderOptions = useMemo(
    () => scmProviders.map((provider) => ({ value: provider.id, label: provider.name })),
    [scmProviders]
  );
  const selectedScmProvider = useMemo(
    () => scmProviders.find((provider) => provider.id === selectedScmProviderId),
    [scmProviders, selectedScmProviderId]
  );
  const hasScmRepositoryMismatch = useMemo(
    () => hasRepositoryProviderMismatch(watchedRepositories, selectedScmProvider),
    [selectedScmProvider, watchedRepositories]
  );

  const repositoryUrlFieldPathsWithValues = () => {
    const rows = form.getFieldValue('repositories') || [];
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
      form.validateFields(paths).catch(() => {});
    }, 0);
  };

  useEffect(() => {
    if (!isModalOpen) {
      return;
    }
    revalidateRepositoryUrls();
  }, [isModalOpen, selectedScmProviderId]);

  const validateRepositoryUrlForProvider = (_, value) => {
    const provider = scmProviders.find((item) => item.id === form.getFieldValue('scm_provider_id'));
    const validation = validateRepositoryMatchesProvider(value, provider);
    return validation.valid ? Promise.resolve() : Promise.reject(new Error(validation.message));
  };

  return (
    <div className="cards-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Space size={12}>
            <Select
              value={statusFilter}
              onChange={setStatusFilter}
              options={[
                { value: 'active', label: 'Active' },
                { value: 'inactive', label: 'Inactive' },
              ]}
              style={{ width: 130 }}
            />
            {canCreateProject(user) ? (
              <Button type="primary" icon={<PlusOutlined />} onClick={openCreate} data-testid="projects-new">New project</Button>
            ) : null}
          </Space>
        </div>
      </HeaderActionsPortal>
      <div className="cards-fullscreen">
        {loading ? (
          <div className="card-muted">Loading...</div>
        ) : visibleProjects.length === 0 ? (
          <div className="catalog-empty-state">
            <div className="card-muted catalog-empty-state-text">
              no projects is found press new project to create project
            </div>
          </div>
        ) : (
          <div className="cards-grid">
            {visibleProjects.map((project) => {
              const repositories = repositoriesForCard(project);
              const visibleRepositories = repositories.slice(0, PROJECT_CARD_VISIBLE_REPOSITORIES);
              const hiddenRepositoryCount = Math.max(0, repositories.length - visibleRepositories.length);
              const repositoryPopover = (
                <div
                  className="project-repository-popover"
                  onClick={(event) => event.stopPropagation()}
                >
                  <div className="project-repository-popover-title">Checkout repositories</div>
                  <div className="project-repository-list project-repository-list-full">
                    {repositories.map((repository) => (
                      <ProjectRepositoryRow
                        key={`${repository.alias}:${repository.repo_url}:${repository.default_branch}`}
                        repository={repository}
                      />
                    ))}
                  </div>
                </div>
              );

              return (
                <Card
                  key={project.id}
                  className={`resource-card project-card status-${(project.status || 'unknown').toLowerCase()}`}
                  hoverable
                  onClick={() => navigate(buildProjectAutonomyPath(project.id))}
                  data-testid="project-card"
                >
                  <div className="resource-card-header">
                    <div className="resource-card-title">
                      <span className="resource-card-name">{project.name}</span>
                    </div>
                    <div className="resource-card-actions" onClick={(event) => event.stopPropagation()}>
                      <StatusTag value={project.status} />
                      <Dropdown
                        trigger={['click']}
                        menu={{
                          items: projectMenuItems(project),
                          onClick: ({ key }) => handleMenuClick(project, key),
                        }}
                      >
                        <Button
                          type="text"
                          size="small"
                          icon={<MoreOutlined />}
                          className="resource-card-menu"
                          onClick={(event) => event.stopPropagation()}
                        />
                      </Dropdown>
                    </div>
                  </div>
                  {project.description && (
                    <div className="resource-card-description">{project.description}</div>
                  )}
                  <div className="project-repository-panel">
                    <div className="project-repository-panel-header">
                      <span>Checkout</span>
                      {hiddenRepositoryCount > 0 ? (
                        <Popover
                          trigger="click"
                          placement="topRight"
                          content={repositoryPopover}
                        >
                          <Button
                            type="text"
                            size="small"
                            className="project-repository-more"
                            aria-label={`Show ${hiddenRepositoryCount} more repositories`}
                            onClick={(event) => event.stopPropagation()}
                          >
                            {repositoryOverflowLabel(hiddenRepositoryCount)}
                          </Button>
                        </Popover>
                      ) : null}
                    </div>
                    <div className="project-repository-columns">
                      <span>repo</span>
                      <span>url</span>
                      <span>branch</span>
                    </div>
                    <div className="project-repository-list">
                      {visibleRepositories.map((repository) => (
                        <ProjectRepositoryRow
                          key={`${repository.alias}:${repository.repo_url}:${repository.default_branch}`}
                          repository={repository}
                        />
                      ))}
                    </div>
                  </div>
                  <div className="resource-card-footer resource-card-footer-stack project-card-footer">
                    <span className="resource-canonical mono">Team: {project.team_name || '—'}</span>
                  </div>
                </Card>
              );
            })}
          </div>
        )}
      </div>

      <Modal
        title={editingProject ? 'Edit project' : 'Add project'}
        open={isModalOpen}
        onOk={submitForm}
        confirmLoading={submitting}
        onCancel={() => {
          setIsModalOpen(false);
          setEditingProject(null);
        }}
        okText={editingProject ? 'Save' : 'Create'}
        cancelText="Cancel"
        okButtonProps={{ disabled: hasScmRepositoryMismatch }}
      >
        <Form form={form} layout="vertical">
          <Form.Item
            label="Name"
            name="name"
            rules={[{ required: true, message: 'Enter project name' }]}
          >
            <Input />
          </Form.Item>
          <Form.Item
            label="SCM provider"
            name="scm_provider_id"
            rules={[{ required: true, message: 'Select SCM provider' }]}
          >
            <Select
              options={scmProviderOptions}
              placeholder="Select provider"
              onChange={revalidateRepositoryUrls}
            />
          </Form.Item>
          <Form.Item
            label="Repositories"
            required
            extra="If you use an SSH URL (git@...), SSH keys must be configured on the machine where runtime runs."
          >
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
          </Form.Item>
          <Form.Item label="Description (optional)" name="description">
            <TextArea rows={3} />
          </Form.Item>
          <Form.Item
            label="Team"
            name="team_id"
            rules={[{ required: true, message: 'Select a team' }]}
          >
            <Select
              options={teamOptions}
              disabled={!canAssignTeam}
              placeholder="Select team"
              data-testid="project-team"
            />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
