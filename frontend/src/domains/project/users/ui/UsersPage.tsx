/**
 * UsersPage — тонкий композитор (~250 строк), монтирует 4 секции:
 *   - TeamsListSection  (state-less, левый rail команд)
 *   - UsersListSection  (state-less, таблица пользователей — team или global)
 *   - UserFormSection   (state-less, модалки создания/редактирования user + password)
 *   - TeamFormSection   (state-less, модалка создания/редактирования team)
 *
 * State инкапсулирован в useUsersPage; здесь — только оркестрация и хедер-действия.
 *
 * TESTIDS (через @shared/index → TESTIDS):
 *   - TESTIDS.admin.newTeam     → "New team" button
 *   - TESTIDS.admin.newUser     → "New user" button
 *   - TESTIDS.admin.userRow     → onRow testid каждой строки таблицы
 */

import { useCallback, useMemo, useState } from 'react';
import { Alert, Button, Card, Empty, Select, Space, Table, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useAuth } from '@shared/auth/AuthContext';
import { HeaderActionsPortal } from '@app/shell';
import { TESTIDS, isFormValidationError } from '@shared/index';
import { useUsersPage, roleOptions } from '../hooks';
import type { AdminTeam, AdminUser } from '../hooks';
import { TeamsListSection } from './TeamsListSection';
import { buildUserColumns, type UserAction } from './UsersListSection';
import { UserFormSection, PasswordFormSection } from './UserFormSection';
import { TeamFormSection } from './TeamFormSection';

export function UsersPage(): JSX.Element {
  const { t } = useTranslation();
  const { roleCatalog, roleCatalogLoading, roleCatalogError, reloadRoleCatalog } = useAuth();
  const page = useUsersPage();
  const {
    loading,
    submitting,
    setSubmitting,
    usersApi,
    teamsApi,
    workspaceMode,
    setWorkspaceMode,
    teamStatusFilter,
    setTeamStatusFilter,
    userStatusFilter,
    setUserStatusFilter,
    teamRoleFilter,
    setTeamRoleFilter,
    globalRoleFilter,
    setGlobalRoleFilter,
    visibleTeams,
    selectedTeamId,
    setSelectedTeamIdFromUrl,
    teamStatsById,
    selectedTeam,
    selectedTeamStats,
    selectedTeamProjects,
    filteredTeamUsers,
    filteredGlobalUsers,
    globalUsers,
    isSelf,
    teamOptions,
  } = page;

  // User modals
  const [modalOpen, setModalOpen] = useState(false);
  const [editingUser, setEditingUser] = useState<AdminUser | null>(null);
  // Password modal
  const [pwdModalOpen, setPwdModalOpen] = useState(false);
  const [pwdTarget, setPwdTarget] = useState<AdminUser | null>(null);
  // Team modal
  const [teamModalOpen, setTeamModalOpen] = useState(false);
  const [editingTeam, setEditingTeam] = useState<AdminTeam | null>(null);

  const handleUserAction = useCallback(
    (record: AdminUser, action: UserAction) => {
      if (action === 'edit') {
        usersApi.saveFeedback.clear();
        setEditingUser(record);
        setModalOpen(true);
      } else if (action === 'password') {
        usersApi.saveFeedback.clear();
        setPwdTarget(record);
        setPwdModalOpen(true);
      } else if (action === 'delete') {
        void usersApi.confirmDelete(record);
      }
    },
    [usersApi],
  );

  const handleUserSubmit = useCallback(
    async (values: Parameters<typeof usersApi.submit>[1]) => {
      try {
        setSubmitting(true);
        await usersApi.submit(editingUser?.id || null, values);
        setModalOpen(false);
        setEditingUser(null);
      } catch (err) {
        if (isFormValidationError(err)) return;
        // Ошибка уже показана в хуке
      } finally {
        setSubmitting(false);
      }
    },
    [editingUser?.id, setSubmitting, usersApi],
  );

  const handlePasswordSubmit = useCallback(
    async (values: Parameters<typeof usersApi.changePassword>[1]) => {
      if (!pwdTarget) return;
      try {
        setSubmitting(true);
        await usersApi.changePassword(pwdTarget.id, values);
        setPwdModalOpen(false);
        setPwdTarget(null);
      } catch (err) {
        if (isFormValidationError(err)) return;
      } finally {
        setSubmitting(false);
      }
    },
    [pwdTarget, setSubmitting, usersApi],
  );

  const handleTeamSubmit = useCallback(
    async (values: Parameters<typeof teamsApi.submit>[1]) => {
      try {
        setSubmitting(true);
        await teamsApi.submit(editingTeam, values);
        setTeamModalOpen(false);
        setEditingTeam(null);
      } catch (err) {
        if (isFormValidationError(err)) return;
      } finally {
        setSubmitting(false);
      }
    },
    [editingTeam, setSubmitting, teamsApi],
  );

  const openCreateUser = useCallback(() => {
    usersApi.saveFeedback.clear();
    setEditingUser(null);
    setModalOpen(true);
  }, [usersApi]);

  const openCreateTeam = useCallback(() => {
    teamsApi.saveFeedback.clear();
    setEditingTeam(null);
    setTeamModalOpen(true);
  }, [teamsApi]);

  const userColumns = useMemo(
    () => buildUserColumns(handleUserAction, isSelf, t, roleCatalog),
    [handleUserAction, isSelf, t, roleCatalog],
  );

  return (
    <div className="cards-page users-page">
      {!roleCatalog && <Alert type={roleCatalogError ? 'error' : 'info'} showIcon message={roleCatalogError || t('auth.roleCatalogLoading')} action={<Button loading={roleCatalogLoading} onClick={() => void reloadRoleCatalog()}>{t('common.retry')}</Button>} />}
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Space size={12}>
            <Select
              value={workspaceMode}
              onChange={(v) => setWorkspaceMode(v as 'team' | 'global')}
              options={[
                { value: 'team', label: t('users.workspaceTeam') },
                { value: 'global', label: t('users.workspaceGlobal') },
              ]}
              style={{ width: 160 }}
            />
            <Select
              value={teamStatusFilter}
              onChange={(v) =>
                setTeamStatusFilter(v as 'active' | 'archived' | 'all')
              }
              options={[
                { value: 'active', label: t('users.filterActiveTeams') },
                { value: 'archived', label: t('users.filterArchivedTeams') },
                { value: 'all', label: t('users.filterAllTeams') },
              ]}
              style={{ width: 150 }}
            />
            <Button
              icon={<PlusOutlined />}
              onClick={openCreateTeam}
              data-testid={TESTIDS.admin.newTeam}
            >
              {t('users.newTeam')}
            </Button>
            <Button
              type="primary"
              icon={<PlusOutlined />}
              onClick={openCreateUser}
              disabled={!roleCatalog}
              data-testid={TESTIDS.admin.newUser}
            >
              {t('users.newUser')}
            </Button>
          </Space>
        </div>
      </HeaderActionsPortal>

      <div className="cards-fullscreen users-workspace">
        <div className="users-workspace-grid">
          <TeamsListSection
            teams={visibleTeams}
            loading={loading}
            selectedTeamId={selectedTeamId}
            teamStatsById={teamStatsById}
            onSelectTeam={(teamId) => setSelectedTeamIdFromUrl(teamId)}
            onEdit={(team) => {
              teamsApi.saveFeedback.clear();
              setEditingTeam(team);
              setTeamModalOpen(true);
            }}
            onStatusChange={(team, status) => {
              void teamsApi.confirmStatusChange(team, status);
            }}
          />

          <div className="users-main-stack">
            {workspaceMode === 'team' ? (
              selectedTeam ? (
                <>
                  <Card className="users-summary-card users-summary-card--compact" loading={loading}>
                    <div className="users-summary-header">
                      <div>
                        <div className="users-summary-title">{selectedTeam.name}</div>
                        <div className="users-summary-subtitle">
                          {selectedTeam.default_team ? <span>{t('users.defaultTeam')}</span> : null}
                          <span>{t('users.status')}: {selectedTeam.status}</span>
                        </div>
                      </div>
                      <div className="users-summary-stats">
                        <div className="users-summary-stat">
                          <span className="users-summary-stat-label">{t('users.statUsers')}</span>
                          <span className="users-summary-stat-value">
                            {selectedTeamStats.users}
                          </span>
                        </div>
                        <div className="users-summary-stat">
                          <span className="users-summary-stat-label">{t('users.statOwners')}</span>
                          <span className="users-summary-stat-value">
                            {selectedTeamStats.owners}
                          </span>
                        </div>
                        <div className="users-summary-stat">
                          <span className="users-summary-stat-label">{t('users.statProjects')}</span>
                          <span className="users-summary-stat-value">
                            {selectedTeamStats.projects}
                          </span>
                        </div>
                      </div>
                    </div>
                  </Card>

                  <div className="users-main-grid">
                    <Card
                      className="users-table-card"
                      title={t('users.teamUsers')}
                      extra={
                        <Space size={8}>
                          <Select
                            value={teamRoleFilter}
                            onChange={setTeamRoleFilter}
                            options={[
                              { value: 'all', label: t('users.allRoles') },
                              ...roleOptions(roleCatalog?.assignments.team_roles || [], roleCatalog),
                            ]}
                            style={{ width: 140 }}
                          />
                          <Select
                            value={userStatusFilter}
                            onChange={(v) =>
                              setUserStatusFilter(v as 'all' | 'active' | 'disabled')
                            }
                            options={[
                              { value: 'all', label: t('users.allStatuses') },
                              { value: 'active', label: t('users.statusActive') },
                              { value: 'disabled', label: t('users.statusDisabled') },
                            ]}
                            style={{ width: 140 }}
                          />
                        </Space>
                      }
                    >
                      <Table
                        rowKey="id"
                        dataSource={filteredTeamUsers}
                        columns={userColumns}
                        loading={loading}
                        pagination={false}
                        size="middle"
                        locale={{ emptyText: t('users.noUsersInTeam') }}
                        onRow={(() => ({ 'data-testid': TESTIDS.admin.userRow })) as never}
                      />
                    </Card>

                    <Card
                      className="users-context-card"
                      title={t('users.statProjects')}
                      extra={<Tag>{selectedTeamProjects.length}</Tag>}
                    >
                      {selectedTeamProjects.length === 0 ? (
                        <Empty
                          image={Empty.PRESENTED_IMAGE_SIMPLE}
                          description={t('users.noLinkedProjects')}
                        />
                      ) : (
                        <div className="users-project-list">
                          {selectedTeamProjects.map((project) => {
                            const primaryRepository = Array.isArray(project?.repositories)
                              ? project.repositories?.[0]
                              : null;
                            return (
                              <div key={project.id} className="users-project-item">
                                <div className="users-project-name">{project.name}</div>
                                <div className="users-project-meta mono">
                                  {primaryRepository?.repo_url || '—'}
                                </div>
                                <div className="users-project-meta">
                                  <span>{t('users.branch')}: {primaryRepository?.default_branch || '—'}</span>
                                  <span>{t('users.status')}: {project.status}</span>
                                </div>
                              </div>
                            );
                          })}
                        </div>
                      )}
                    </Card>
                  </div>
                </>
              ) : (
                <Card className="users-empty-card">
                  <Empty description={t('users.selectTeamToManage')} />
                </Card>
              )
            ) : (
              <>
                <Card className="users-summary-card users-summary-card--compact" loading={loading}>
                  <div className="users-summary-header">
                    <div>
                      <div className="users-summary-title">{t('users.globalAccounts')}</div>
                      <div className="users-summary-subtitle">
                        <span>{t('users.globalAccountsSubtitle')}</span>
                      </div>
                    </div>
                    <div className="users-summary-stats">
                      <div className="users-summary-stat">
                        <span className="users-summary-stat-label">{t('users.statAccounts')}</span>
                        <span className="users-summary-stat-value">{globalUsers.length}</span>
                      </div>
                      {Array.from(new Set(roleCatalog?.roles.filter((role) => role.scope === 'global').map((role) => role.category) || [])).map((category) => (
                        <div className="users-summary-stat" key={category}>
                          <span className="users-summary-stat-label">{roleCatalog?.roles.filter((role) => role.scope === 'global' && role.category === category).map((role) => role.label).join(', ')}</span>
                          <span className="users-summary-stat-value">{globalUsers.filter((account) => roleCatalog?.roles.find((role) => role.id === account.global_role)?.category === category).length}</span>
                        </div>
                      ))}
                    </div>
                  </div>
                </Card>

                <div className="users-main-grid">
                  <Card
                    className="users-table-card"
                    title={t('users.globalUsers')}
                    extra={
                      <Space size={8}>
                        <Select
                          value={globalRoleFilter}
                          onChange={setGlobalRoleFilter}
                          options={[
                            { value: 'all', label: t('users.allRoles') },
                            ...roleOptions(roleCatalog?.assignments.global_roles || [], roleCatalog),
                          ]}
                          style={{ width: 160 }}
                        />
                        <Select
                          value={userStatusFilter}
                          onChange={(v) =>
                            setUserStatusFilter(v as 'all' | 'active' | 'disabled')
                          }
                          options={[
                            { value: 'all', label: t('users.allStatuses') },
                            { value: 'active', label: t('users.statusActive') },
                            { value: 'disabled', label: t('users.statusDisabled') },
                          ]}
                          style={{ width: 140 }}
                        />
                      </Space>
                    }
                  >
                    <Table
                      rowKey="id"
                      dataSource={filteredGlobalUsers}
                      columns={userColumns}
                      loading={loading}
                      pagination={false}
                      size="middle"
                      locale={{ emptyText: t('users.noGlobalUsers') }}
                      onRow={(() => ({ 'data-testid': TESTIDS.admin.userRow })) as never}
                    />
                  </Card>

                  <Card
                    className="users-context-card"
                    title={t('users.visibleTeams')}
                    extra={<Tag>{visibleTeams.length}</Tag>}
                  >
                    {visibleTeams.length === 0 ? (
                      <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('users.noTeams')} />
                    ) : (
                      <div className="users-project-list">
                        {visibleTeams.map((team) => {
                          const stats =
                            teamStatsById.get(team.id) || {
                              users: 0,
                              owners: 0,
                              members: 0,
                              projects: 0,
                            };
                          return (
                            <div key={team.id} className="users-project-item">
                              <div className="users-project-name">{team.name}</div>
                              {team.default_team ? (
                                <div className="users-project-meta">{t('users.defaultTeam')}</div>
                              ) : null}
                              <div className="users-project-meta">
                                <span>{t('users.countUsers', { count: stats.users })}</span>
                                <span>{t('users.countProjects', { count: stats.projects })}</span>
                              </div>
                            </div>
                          );
                        })}
                      </div>
                    )}
                  </Card>
                </div>
              </>
            )}
          </div>
        </div>
      </div>

      <UserFormSection
        editingUser={editingUser}
        open={modalOpen}
        submitting={submitting}
        teamOptions={teamOptions}
        isSelf={isSelf}
        saveFeedback={usersApi.saveFeedback}
        onSubmit={handleUserSubmit}
        onClose={() => {
          setModalOpen(false);
          setEditingUser(null);
          usersApi.saveFeedback.clear();
        }}
      />
      <PasswordFormSection
        target={pwdTarget}
        open={pwdModalOpen}
        submitting={submitting}
        saveFeedback={usersApi.saveFeedback}
        onSubmit={handlePasswordSubmit}
        onClose={() => {
          setPwdModalOpen(false);
          setPwdTarget(null);
          usersApi.saveFeedback.clear();
        }}
      />
      <TeamFormSection
        editingTeam={editingTeam}
        open={teamModalOpen}
        submitting={submitting}
        saveFeedback={teamsApi.saveFeedback}
        onSubmit={handleTeamSubmit}
        onClose={() => {
          setTeamModalOpen(false);
          setEditingTeam(null);
          teamsApi.saveFeedback.clear();
        }}
      />
    </div>
  );
}
