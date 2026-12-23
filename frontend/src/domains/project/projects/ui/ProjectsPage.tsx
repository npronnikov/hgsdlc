/**
 * ProjectsPage — список проектов. 1:1 перенос pages/Projects.jsx.
 *
 * UI = form + cards-grid, использует useProjects для state.
 * Карточка открывает настройки по клику только с правом редактирования;
 * меню настроек доступно для чтения всем пользователям проекта.
 *
 * TESTIDS (через @shared/index → TESTIDS):
 *   - TESTIDS.project.new   → "New project" button
 *   - TESTIDS.project.card        → каждая Card проекта
 *   - TESTIDS.project.team        → Select team в форме (корень AntD Select)
 *   - TESTIDS.project.search      → поиск по имени, репозиторию и алиасу
 *   - TESTIDS.project.teamFilter  → фильтр по команде (корень AntD Select)
 *
 * Фильтры верхней панели (поиск, команда, статус) живут в адресе страницы.
 *
 * Список запрашивается целиком один раз и сужается в памяти. Карточки рисуются виртуально
 * (useVirtualGrid): в DOM есть только ряды у видимой области, поэтому память и скорость
 * не зависят от длины списка. Ряд принимает высоту самой высокой своей карточки.
 */

import { useCallback, useEffect, useMemo, useState } from 'react';
import { Button, Card, Dropdown, Form, Input, Modal, Popover, Select, Space } from 'antd';
import type { MenuProps } from 'antd';
import {
  DeleteOutlined,
  EditOutlined,
  MinusCircleOutlined,
  MoreOutlined,
  PlusOutlined,
  SearchOutlined,
  SettingOutlined,
  UndoOutlined,
} from '@ant-design/icons';
import { Link, useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import {
  StatusTag,
  usePageNavigation,
  followMenuLinkOnEnter,
  TESTIDS,
  canCreateProject,
  canEditProjectSettings,
  useAuth,
} from '@shared/index';
import { validateRepositoryMatchesProvider } from '../../lib';
import { useCardHeightEstimator } from '../lib/cardHeight';
import { useVirtualGrid } from '../lib/useVirtualGrid';
import {
  useProjects,
  useFilteredProjects,
  emptyProjectFilters,
  deriveRepositoryAlias,
  repositoriesForForm,
  repositoriesForCard,
  type ProjectRepositoryCard,
} from '../hooks';
import type { Project, ScmProviderConfig } from '../hooks';

const { TextArea } = Input;

const PROJECT_CARD_VISIBLE_REPOSITORIES = 3;
const PROJECT_CARD_REPO_URL_LIMIT = 48;

function shortenMiddle(value: string | null | undefined, maxLength = PROJECT_CARD_REPO_URL_LIMIT): string {
  const text = String(value || '—');
  if (text.length <= maxLength) {
    return text;
  }
  const available = maxLength - 3;
  const headLength = Math.ceil(available * 0.58);
  const tailLength = available - headLength;
  return `${text.slice(0, headLength)}...${text.slice(-tailLength)}`;
}

function repositoryOverflowLabel(count: number, t: (key: string, opts?: Record<string, unknown>) => string): string {
  return t('projects.repoOverflow', { count });
}

function ProjectRepositoryRow({ repository }: { repository: ProjectRepositoryCard }): JSX.Element {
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

export function ProjectsPage(): JSX.Element {
  const { t } = useTranslation();
  const { user } = useAuth();
  const navigation = usePageNavigation();
  const {
    projects,
    teams,
    scmProviders,
    loading,
    submitting,
    isModalOpen,
    editingProject,
    filters,
    canAssignTeam,
    setFilters,
    openCreate,
    openEdit,
    closeModal,
    submit,
    archive,
    restore,
  } = useProjects();

  const [form] = Form.useForm();
  const [params, setParams] = useSearchParams();
  const [preferredProvider, setPreferredProvider] = useState<string>();
  const lockedTeamId =
    (user?.team_id as string | undefined) ||
    (!canAssignTeam && teams.length === 1 ? teams[0]?.id : undefined);
  const selectedScmProviderId = Form.useWatch('scm_provider_id', form) as string | undefined;
  const watchedRepositories = Form.useWatch('repositories', form) as
    | { repo_url?: string }[]
    | undefined;

  const visibleProjects = useFilteredProjects(projects, filters);
  const { estimate: estimateCard, invalidate: invalidateCardEstimates, version: cardHeightVersion } = useCardHeightEstimator();
  const estimateProjectHeight = useCallback(
    (project: Project, columnWidth: number) => estimateCard(
      {
        name: project.name,
        description: project.description,
        repositoryRows: Math.min(PROJECT_CARD_VISIBLE_REPOSITORIES, repositoriesForCard(project).length),
      },
      columnWidth,
    ),
    [estimateCard],
  );
  const virtual = useVirtualGrid(visibleProjects, {
    estimateItemHeight: estimateProjectHeight,
    keyOf: (project) => project.id,
    version: cardHeightVersion,
    resetScrollKey: filters,
  });

  // Шрифт загружается позже первого расчёта: строки текста посчитаны по запасному, пересчитываем
  useEffect(() => {
    let alive = true;
    document.fonts?.ready.then(() => {
      if (alive) invalidateCardEstimates();
    });
    return () => {
      alive = false;
    };
  }, [invalidateCardEstimates]);
  const teamOptions = useMemo(
    () => teams.map((team) => ({ value: team.id, label: team.name })),
    [teams],
  );
  // При одной доступной команде фильтр ничего не сужает
  const showTeamFilter = teams.length > 1;
  const hasActiveFilters = filters.search.trim() !== '' || filters.teamId !== null || filters.status !== 'active';
  const enabledScmProviders = useMemo(
    () => scmProviders.filter((provider) => provider.enabled === true),
    [scmProviders],
  );
  const scmProviderOptions = useMemo(
    () => enabledScmProviders.map((provider) => ({ value: provider.id, label: provider.name })),
    [enabledScmProviders],
  );
  const selectedScmProvider = useMemo(
    () => scmProviders.find((provider) => provider.id === selectedScmProviderId),
    [scmProviders, selectedScmProviderId],
  );
  const hasScmRepositoryMismatch = useMemo(() => {
    if (!Array.isArray(watchedRepositories)) return false;
    return watchedRepositories.some((repo) => {
      const result = validateRepositoryMatchesProvider(
        repo?.repo_url,
        toScmProviderLike(selectedScmProvider),
        t,
      );
      return !result.valid;
    });
  }, [selectedScmProvider, t, watchedRepositories]);

  useEffect(() => {
    if (loading || !canCreateProject(user) || params.get('new') !== '1') return;
    setPreferredProvider(params.get('scmProvider') ?? undefined);
    openCreate();
    const next = new URLSearchParams(params);
    next.delete('new');
    next.delete('scmProvider');
    setParams(next, { replace: true });
  }, [loading, openCreate, params, setParams, user]);

  // Init form values whenever modal is opened.
  useEffect(() => {
    if (!isModalOpen) return;
    if (editingProject) {
      form.setFieldsValue({
        name: editingProject.name,
        description: editingProject.description || '',
        scm_provider_id: editingProject.scm_provider_id || undefined,
        repositories: repositoriesForForm(editingProject),
        team_id: editingProject.team_id || undefined,
      });
      return;
    }
    form.resetFields();
    form.setFieldsValue({
      repositories: [{ alias: '', repo_url: '', default_branch: '' }],
      scm_provider_id: enabledScmProviders.find((provider) => provider.id === preferredProvider)?.id
        ?? (enabledScmProviders.length === 1 ? enabledScmProviders[0]?.id : undefined),
    });
    if (!canAssignTeam && lockedTeamId) {
      form.setFieldsValue({ team_id: lockedTeamId });
    }
  }, [canAssignTeam, editingProject, enabledScmProviders, form, isModalOpen, lockedTeamId, preferredProvider]);

  useEffect(() => {
    if (!isModalOpen || editingProject || form.getFieldValue('scm_provider_id') || enabledScmProviders.length !== 1) {
      return;
    }
    form.setFieldValue('scm_provider_id', enabledScmProviders[0]?.id);
  }, [editingProject, enabledScmProviders, form, isModalOpen]);

  useEffect(() => {
    if (!isModalOpen || canAssignTeam || editingProject || !lockedTeamId) {
      return;
    }
    if (form.getFieldValue('team_id') !== lockedTeamId) {
      form.setFieldsValue({ team_id: lockedTeamId });
    }
  }, [canAssignTeam, editingProject, form, isModalOpen, lockedTeamId]);

  const repositoryUrlFieldPathsWithValues = useCallback((): (string | number)[][] => {
    const rows = (form.getFieldValue('repositories') as { repo_url?: string }[]) || [];
    return rows
      .map((repository, index) =>
        String(repository?.repo_url || '').trim() ? ['repositories', index, 'repo_url'] : null,
      )
      .filter(Boolean) as (string | number)[][];
  }, [form]);

  const revalidateRepositoryUrls = useCallback((): void => {
    const paths = repositoryUrlFieldPathsWithValues();
    if (paths.length === 0) {
      return;
    }
    setTimeout(() => {
      form.validateFields(paths).catch(() => {});
    }, 0);
  }, [form, repositoryUrlFieldPathsWithValues]);

  useEffect(() => {
    if (!isModalOpen) {
      return;
    }
    revalidateRepositoryUrls();
  }, [isModalOpen, selectedScmProviderId, form, revalidateRepositoryUrls]);

  const validateRepositoryUrlForProvider = (
    _: unknown,
    value: string,
  ): Promise<void> => {
    const provider = scmProviders.find(
      (item) => item.id === form.getFieldValue('scm_provider_id'),
    );
    const validation = validateRepositoryMatchesProvider(value, toScmProviderLike(provider), t);
    return validation.valid ? Promise.resolve() : Promise.reject(new Error(validation.message));
  };

  const canOpenProjectSettings = canEditProjectSettings(user);

  const projectMenuItems = (project: Project): MenuProps['items'] => {
    const items: NonNullable<MenuProps['items']> = [];
    items.push({ key: 'settings', onClick: followMenuLinkOnEnter, label: <Link className="hg-menu-link" to={`/projects/${project.id}/settings`}>{t('projects.projectSettings')}</Link>, icon: <SettingOutlined /> });
    items.push({ key: 'edit', label: t('common.edit'), icon: <EditOutlined /> });
    if (project.status === 'archived') {
      items.push({ key: 'restore', label: t('projects.restore'), icon: <UndoOutlined /> });
    } else {
      items.push({ key: 'delete', label: t('common.delete'), icon: <DeleteOutlined />, danger: true });
    }
    return items;
  };

  const handleMenuClick = (project: Project, key: string): void => {
    if (key === 'settings') return;
    if (key === 'edit') {
      openEdit(project);
      return;
    }
    if (key === 'delete') {
      archive(project);
      return;
    }
    if (key === 'restore') {
      restore(project);
    }
  };

  return (
    <div className="cards-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls project-registry-toolbar">
          <Input
            allowClear
            value={filters.search}
            onChange={(event) => setFilters((prev) => ({ ...prev, search: event.target.value }))}
            placeholder={t('projects.searchPlaceholder')}
            prefix={<SearchOutlined />}
            aria-label={t('projects.searchPlaceholder')}
            data-testid={TESTIDS.project.search}
          />
          {showTeamFilter && (
            <Select
              allowClear
              showSearch
              optionFilterProp="label"
              value={filters.teamId ?? undefined}
              onChange={(value: string | undefined) =>
                setFilters((prev) => ({ ...prev, teamId: value ?? null }))}
              options={teamOptions}
              placeholder={t('projects.teamFilterPlaceholder')}
              aria-label={t('projects.team')}
              style={{ width: 180 }}
              data-testid={TESTIDS.project.teamFilter}
            />
          )}
          <Select
            value={filters.status}
            onChange={(v) => setFilters((prev) => ({ ...prev, status: v as 'active' | 'inactive' }))}
            aria-label={t('projects.statusFilter')}
            options={[
              { value: 'active', label: t('projects.statusActive') },
              { value: 'inactive', label: t('projects.statusInactive') },
            ]}
            style={{ width: 130 }}
          />
          {canCreateProject(user) ? (
            <Button
              type="primary"
              icon={<PlusOutlined />}
              onClick={() => {
                setPreferredProvider(undefined);
                openCreate();
              }}
              data-testid={TESTIDS.project.new}
            >
              {t('projects.newProject')}
            </Button>
          ) : null}
        </div>
      </HeaderActionsPortal>
      <div className="cards-fullscreen">
        {loading ? (
          <div className="card-muted">{t('common.loading')}</div>
        ) : visibleProjects.length === 0 ? (
          <div className="catalog-empty-state">
            <div className="card-muted catalog-empty-state-text">
              {hasActiveFilters && projects.length > 0
                ? t('projects.noProjectsMatch')
                : t('projects.noProjects')}
            </div>
            {hasActiveFilters && projects.length > 0 && (
              <Button onClick={() => setFilters(emptyProjectFilters())}>
                {t('projects.resetFilters')}
              </Button>
            )}
          </div>
        ) : (
          <div ref={virtual.outerRef} data-testid={TESTIDS.project.grid} data-count={visibleProjects.length}>
          <div style={{ height: virtual.top }} aria-hidden />
            {virtual.rows.map((row) => (
              <div key={row.key} data-virtual-row={row.index} style={virtual.rowStyle(row)}>
                {row.items.map((project) => {
                  const repositories = repositoriesForCard(project);
                  const visibleRepositories = repositories.slice(0, PROJECT_CARD_VISIBLE_REPOSITORIES);
                  const hiddenRepositoryCount = Math.max(
                    0,
                    repositories.length - visibleRepositories.length,
                  );
                  const repositoryPopover = (
                    <div
                      className="project-repository-popover"
                      onClick={(event) => event.stopPropagation()}
                    >
                      <div className="project-repository-popover-title">{t('projects.checkoutRepositories')}</div>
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
                      {...(canOpenProjectSettings
                        ? { hoverable: true, ...navigation(`/projects/${project.id}/settings`) }
                        : {})}
                      data-testid={TESTIDS.project.card}
                    >
                      <div className="resource-card-header">
                        <div className="resource-card-title">
                          <span className="resource-card-name">{canOpenProjectSettings ? <Link className="hg-object-link" to={`/projects/${project.id}/settings`}>{project.name}</Link> : project.name}</span>
                        </div>
                        <div className="resource-card-actions" onClick={(event) => event.stopPropagation()}>
                          <StatusTag value={project.status || ''} />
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
                          <span>{t('projects.checkout')}</span>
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
                                aria-label={t('projects.showMoreRepositories', { count: hiddenRepositoryCount })}
                                onClick={(event) => event.stopPropagation()}
                              >
                                {repositoryOverflowLabel(hiddenRepositoryCount, t)}
                              </Button>
                            </Popover>
                          ) : null}
                        </div>
                        <div className="project-repository-columns">
                          <span>{t('projects.colRepo')}</span>
                          <span>{t('projects.colUrl')}</span>
                          <span>{t('projects.colBranch')}</span>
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
                        <span className="resource-canonical mono">{t('projects.team')}: {project.team_name || '—'}</span>
                      </div>
                    </Card>
                  );
                })}
              </div>
            ))}
          <div style={{ height: virtual.bottom }} aria-hidden />
          </div>
        )}
      </div>

      <Modal
        title={editingProject ? t('projects.editProject') : t('projects.addProject')}
        open={isModalOpen}
        onOk={() => form.submit()}
        confirmLoading={submitting}
        onCancel={closeModal}
        okText={editingProject ? t('common.save') : t('common.create')}
        cancelText={t('common.cancel')}
        okButtonProps={{ disabled: hasScmRepositoryMismatch }}
      >
        <Form
          form={form}
          layout="vertical"
          onFinish={(values) => {
            submit(values);
          }}
        >
          <Form.Item
            label={t('projects.nameLabel')}
            name="name"
            rules={[{ required: true, message: t('projects.enterProjectName') }]}
          >
            <Input />
          </Form.Item>
          <Form.Item
            label={t('projects.scmProvider')}
            name="scm_provider_id"
            rules={[{ required: true, message: t('projects.selectScmProvider') }]}
          >
            <Select
              options={scmProviderOptions}
              placeholder={t('projects.selectProvider')}
              onChange={revalidateRepositoryUrls}
            />
          </Form.Item>
          <Form.Item
            label={t('projects.repositories')}
            required
            extra={t('projects.repositoriesHint')}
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
                          gridTemplateColumns:
                            'minmax(92px, 120px) minmax(0, 1fr) minmax(92px, 120px) 32px',
                          gap: 8,
                          alignItems: 'start',
                        }}
                      >
                        <Form.Item
                          {...fieldProps}
                          name={[field.name, 'alias']}
                          rules={[{ required: true, message: t('projects.aliasRequired') }]}
                          style={{ marginBottom: 0 }}
                        >
                          <Input placeholder={t('projects.aliasPlaceholder')} />
                        </Form.Item>
                        <Form.Item
                          {...fieldProps}
                          name={[field.name, 'repo_url']}
                          rules={[
                            { required: true, message: t('projects.enterRepoUrl') },
                            { validator: validateRepositoryUrlForProvider },
                          ]}
                          style={{ marginBottom: 0 }}
                        >
                          <Input
                            aria-label={index === 0 ? t('projects.repoUrlAria') : t('projects.repoUrlAriaN', { index: index + 1 })}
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
                            aria-label={index === 0 ? t('projects.defaultBranchAria') : t('projects.defaultBranchAriaN', { index: index + 1 })}
                            placeholder={t('projects.branchPlaceholder')}
                          />
                        </Form.Item>
                        <Button
                          type="text"
                          icon={<MinusCircleOutlined />}
                          disabled={index === 0}
                          aria-label={t('projects.removeRepoAria', { index: index + 1 })}
                          onClick={() => remove(field.name)}
                        />
                      </div>
                    );
                  })}
                  <Button
                    type="dashed"
                    icon={<PlusOutlined />}
                    onClick={() => add({ alias: '', repo_url: '', default_branch: '' })}
                  >
                    {t('projects.repository')}
                  </Button>
                </Space>
              )}
            </Form.List>
          </Form.Item>
          <Form.Item label={t('projects.descriptionOptional')} name="description">
            <TextArea rows={3} />
          </Form.Item>
          <Form.Item
            label={t('projects.team')}
            name="team_id"
            rules={[{ required: true, message: t('projects.selectTeam') }]}
          >
            <Select
              options={teamOptions}
              disabled={!canAssignTeam}
              placeholder={t('projects.selectTeam')}
              data-testid={TESTIDS.project.team}
            />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}

/** Adapter: приводим ScmProviderConfig к ProviderLike валидатора. */
function toScmProviderLike(
  provider: ScmProviderConfig | null | undefined,
): { api_base_url?: string; name?: string } | null | undefined {
  if (!provider) return provider;
  return { api_base_url: provider.api_base_url || undefined, name: provider.name };
}
