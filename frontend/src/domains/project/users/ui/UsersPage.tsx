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
import { Button, Card, Empty, Select, Space, Table, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { HeaderActionsPortal } from '@app/shell';
import { TESTIDS, isFormValidationError } from '@shared/index';
import { useUsersPage, roleOptions, TEAM_ROLES, GLOBAL_ROLES } from '../hooks';
import type { AdminTeam, AdminUser } from '../hooks';
import { TeamsListSection } from './TeamsListSection';
import { buildUserColumns, type UserAction } from './UsersListSection';
import { UserFormSection, PasswordFormSection } from './UserFormSection';
import { TeamFormSection } from './TeamFormSection';

export function UsersPage(): JSX.Element {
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
        setEditingUser(record);
        setModalOpen(true);
      } else if (action === 'password') {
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
    setEditingUser(null);
    setModalOpen(true);
  }, []);

  const openCreateTeam = useCallback(() => {
    setEditingTeam(null);
    setTeamModalOpen(true);
  }, []);

  const userColumns = useMemo(
    () => buildUserColumns(handleUserAction, isSelf),
    [handleUserAction, isSelf],
  );

  return (
    <div className="cards-page users-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Space size={12}>
            <Select
              value={workspaceMode}
              onChange={(v) => setWorkspaceMode(v as 'team' | 'global')}
              options={[
                { value: 'team', label: 'Team workspace' },
                { value: 'global', label: 'Global accounts' },
              ]}
              style={{ width: 160 }}
            />
            <Select
              value={teamStatusFilter}
              onChange={(v) =>
                setTeamStatusFilter(v as 'active' | 'archived' | 'all')
              }
              options={[
                { value: 'active', label: 'Active teams' },
                { value: 'archived', label: 'Archived teams' },
                { value: 'all', label: 'All teams' },
              ]}
              style={{ width: 150 }}
            />
            <Button
              icon={<PlusOutlined />}
              onClick={openCreateTeam}
              data-testid={TESTIDS.admin.newTeam}
            >
              New team
            </Button>
            <Button
              type="primary"
              icon={<PlusOutlined />}
              onClick={openCreateUser}
              data-testid={TESTIDS.admin.newUser}
            >
              New user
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
                          {selectedTeam.default_team ? <span>Default team</span> : null}
                          <span>status: {selectedTeam.status}</span>
                        </div>
                      </div>
                      <div className="users-summary-stats">
                        <div className="users-summary-stat">
                          <span className="users-summary-stat-label">Users</span>
                          <span className="users-summary-stat-value">
                            {selectedTeamStats.users}
                          </span>
                        </div>
                        <div className="users-summary-stat">
                          <span className="users-summary-stat-label">Owners</span>
                          <span className="users-summary-stat-value">
                            {selectedTeamStats.owners}
                          </span>
                        </div>
                        <div className="users-summary-stat">
                          <span className="users-summary-stat-label">Projects</span>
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
                      title="Team users"
                      extra={
                        <Space size={8}>
                          <Select
                            value={teamRoleFilter}
                            onChange={setTeamRoleFilter}
                            options={[
                              { value: 'all', label: 'All roles' },
                              ...roleOptions(TEAM_ROLES),
                            ]}
                            style={{ width: 140 }}
                          />
                          <Select
                            value={userStatusFilter}
                            onChange={(v) =>
                              setUserStatusFilter(v as 'all' | 'active' | 'disabled')
                            }
                            options={[
                              { value: 'all', label: 'All statuses' },
                              { value: 'active', label: 'Active' },
                              { value: 'disabled', label: 'Disabled' },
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
                        locale={{ emptyText: 'No users in this team' }}
                        onRow={(() => ({ 'data-testid': TESTIDS.admin.userRow })) as never}
                      />
                    </Card>

                    <Card
                      className="users-context-card"
                      title="Projects"
                      extra={<Tag>{selectedTeamProjects.length}</Tag>}
                    >
                      {selectedTeamProjects.length === 0 ? (
                        <Empty
                          image={Empty.PRESENTED_IMAGE_SIMPLE}
                          description="No linked projects"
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
                                  <span>branch: {primaryRepository?.default_branch || '—'}</span>
                                  <span>status: {project.status}</span>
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
                  <Empty description="Select a team to manage users" />
                </Card>
              )
            ) : (
              <>
                <Card className="users-summary-card users-summary-card--compact" loading={loading}>
                  <div className="users-summary-header">
                    <div>
                      <div className="users-summary-title">Global accounts</div>
                      <div className="users-summary-subtitle">
                        <span>Admins and platform operators outside team scope</span>
                      </div>
                    </div>
                    <div className="users-summary-stats">
                      <div className="users-summary-stat">
                        <span className="users-summary-stat-label">Accounts</span>
                        <span className="users-summary-stat-value">{globalUsers.length}</span>
                      </div>
                      <div className="users-summary-stat">
                        <span className="users-summary-stat-label">Admins</span>
                        <span className="users-summary-stat-value">
                          {globalUsers.filter((u) => u.global_role === 'ADMIN').length}
                        </span>
                      </div>
                      <div className="users-summary-stat">
                        <span className="users-summary-stat-label">Configurators</span>
                        <span className="users-summary-stat-value">
                          {
                            globalUsers.filter((u) => u.global_role === 'FLOW_CONFIGURATOR')
                              .length
                          }
                        </span>
                      </div>
                    </div>
                  </div>
                </Card>

                <div className="users-main-grid">
                  <Card
                    className="users-table-card"
                    title="Global users"
                    extra={
                      <Space size={8}>
                        <Select
                          value={globalRoleFilter}
                          onChange={setGlobalRoleFilter}
                          options={[
                            { value: 'all', label: 'All roles' },
                            ...roleOptions(GLOBAL_ROLES),
                          ]}
                          style={{ width: 160 }}
                        />
                        <Select
                          value={userStatusFilter}
                          onChange={(v) =>
                            setUserStatusFilter(v as 'all' | 'active' | 'disabled')
                          }
                          options={[
                            { value: 'all', label: 'All statuses' },
                            { value: 'active', label: 'Active' },
                            { value: 'disabled', label: 'Disabled' },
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
                      locale={{ emptyText: 'No global users' }}
                      onRow={(() => ({ 'data-testid': TESTIDS.admin.userRow })) as never}
                    />
                  </Card>

                  <Card
                    className="users-context-card"
                    title="Visible teams"
                    extra={<Tag>{visibleTeams.length}</Tag>}
                  >
                    {visibleTeams.length === 0 ? (
                      <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="No teams" />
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
                                <div className="users-project-meta">Default team</div>
                              ) : null}
                              <div className="users-project-meta">
                                <span>{stats.users} users</span>
                                <span>{stats.projects} projects</span>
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
        onSubmit={handleUserSubmit}
        onClose={() => {
          setModalOpen(false);
          setEditingUser(null);
        }}
      />
      <PasswordFormSection
        target={pwdTarget}
        open={pwdModalOpen}
        submitting={submitting}
        onSubmit={handlePasswordSubmit}
        onClose={() => {
          setPwdModalOpen(false);
          setPwdTarget(null);
        }}
      />
      <TeamFormSection
        editingTeam={editingTeam}
        open={teamModalOpen}
        submitting={submitting}
        onSubmit={handleTeamSubmit}
        onClose={() => {
          setTeamModalOpen(false);
          setEditingTeam(null);
        }}
      />
    </div>
  );
}
