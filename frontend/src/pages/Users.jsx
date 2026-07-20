import { useEffect, useMemo, useState } from 'react';
import { Button, Card, Checkbox, Dropdown, Empty, Form, Input, Modal, Select, Space, Switch, Table, Tag, Tooltip } from 'antd';
import { message } from '../ui/notifications.js';
import {
  DeleteOutlined,
  EditOutlined,
  KeyOutlined,
  MoreOutlined,
  PlusOutlined,
  UserOutlined,
} from '@ant-design/icons';
import { useSearchParams } from 'react-router-dom';
import HeaderActionsPortal from '../components/HeaderActionsPortal.jsx';
import { useAuth } from '../auth/AuthContext.jsx';
import { GLOBAL_ROLES, TEAM_ROLES } from '../auth/roleModel.js';
import { createTeam, listAdminTeams, updateTeam } from '../api/teams.js';
import { listUsers, createUser, updateUser, changePassword, deleteUser } from '../api/users.js';
import { apiRequest } from '../api/request.js';

const ROLE_COLORS = {
  ADMIN: 'red',
  FLOW_CONFIGURATOR: 'blue',
  PRODUCT_OWNER: 'green',
  TEAM_MEMBER: 'orange',
};

function roleOptions(values) {
  return values.map((value) => ({ value, label: value }));
}

function normalizeOptional(value) {
  const normalized = String(value || '').trim();
  return normalized || null;
}

function sameId(left, right) {
  return left != null && right != null && String(left) === String(right);
}

function normalizePayload(values) {
  const isGlobal = values.account_type === 'global';
  return {
    display_name: values.display_name?.trim(),
    global_role: isGlobal ? values.global_role || undefined : undefined,
    team_role: !isGlobal ? values.team_role || undefined : undefined,
    team_id: !isGlobal ? values.team_id || undefined : undefined,
    roles: undefined,
  };
}

function buildUserColumns(onAction, isSelf) {
  return [
    {
      title: 'Username',
      dataIndex: 'username',
      key: 'username',
      render: (val) => <span className="mono">{val}</span>,
    },
    {
      title: 'Display name',
      dataIndex: 'display_name',
      key: 'display_name',
    },
    {
      title: 'Role',
      key: 'role',
      render: (_, record) => {
        const role = record.global_role || record.team_role;
        return role ? (
          <Tag color={ROLE_COLORS[role] || 'default'}>
            {role}
          </Tag>
        ) : '—';
      },
    },
    {
      title: 'Status',
      dataIndex: 'enabled',
      key: 'enabled',
      render: (enabled) => (
        enabled ? <Tag color="success">Active</Tag> : <Tag color="default">Disabled</Tag>
      ),
    },
    {
      title: 'Created',
      dataIndex: 'created_at',
      key: 'created_at',
      render: (val) => (val ? new Date(val).toLocaleDateString() : '—'),
    },
    {
      title: '',
      key: 'actions',
      width: 48,
      render: (_, record) => (
        <Dropdown
          trigger={['click']}
          menu={{
            items: [
              { key: 'edit', label: 'Edit', icon: <EditOutlined /> },
              { key: 'password', label: 'Change password', icon: <KeyOutlined /> },
              {
                key: 'delete',
                label: (
                  <Tooltip title={isSelf(record) ? 'Cannot delete your own account' : ''}>
                    Delete
                  </Tooltip>
                ),
                icon: <DeleteOutlined />,
                danger: true,
                disabled: isSelf(record),
              },
            ],
            onClick: ({ key }) => onAction(record, key),
          }}
        >
          <Button type="text" size="small" icon={<MoreOutlined />} />
        </Dropdown>
      ),
    },
  ];
}

export default function Users() {
  const [searchParams, setSearchParams] = useSearchParams();
  const { user: currentUser } = useAuth();
  const selectedTeamIdFromUrl = normalizeOptional(searchParams.get('teamId'));
  const [users, setUsers] = useState([]);
  const [teams, setTeams] = useState([]);
  const [projects, setProjects] = useState([]);
  const [loading, setLoading] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [modalOpen, setModalOpen] = useState(false);
  const [editingUser, setEditingUser] = useState(null);
  const [teamModalOpen, setTeamModalOpen] = useState(false);
  const [editingTeam, setEditingTeam] = useState(null);
  const [pwdModalOpen, setPwdModalOpen] = useState(false);
  const [pwdTarget, setPwdTarget] = useState(null);
  const [workspaceMode, setWorkspaceMode] = useState('team');
  const [teamStatusFilter, setTeamStatusFilter] = useState('active');
  const [userStatusFilter, setUserStatusFilter] = useState('all');
  const [teamRoleFilter, setTeamRoleFilter] = useState('all');
  const [globalRoleFilter, setGlobalRoleFilter] = useState('all');
  const [form] = Form.useForm();
  const [pwdForm] = Form.useForm();
  const [teamForm] = Form.useForm();

  const teamOptions = useMemo(
    () => teams.map((team) => ({
      value: team.id,
      label: team.status === 'archived' ? `${team.name} (archived)` : team.name,
    })),
    [teams]
  );

  const load = async () => {
    setLoading(true);
    try {
      const [usersData, teamsData, projectsData] = await Promise.all([
        listUsers(),
        listAdminTeams(),
        apiRequest('/projects').catch(() => []),
      ]);
      setUsers(Array.isArray(usersData) ? usersData : []);
      setTeams(Array.isArray(teamsData) ? teamsData : []);
      setProjects(Array.isArray(projectsData) ? projectsData : []);
    } catch (err) {
      message.errorFrom(err, 'Failed to load users');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    load();
  }, []);

  const visibleTeams = useMemo(
    () => teams.filter((team) => (
      teamStatusFilter === 'all'
        ? true
        : team.status === teamStatusFilter
    )),
    [teamStatusFilter, teams]
  );

  const selectedTeamId = useMemo(() => {
    if (visibleTeams.length === 0) {
      return null;
    }
    const requestedTeam = visibleTeams.find((team) => sameId(team.id, selectedTeamIdFromUrl));
    return requestedTeam ? requestedTeam.id : visibleTeams[0].id;
  }, [selectedTeamIdFromUrl, visibleTeams]);

  useEffect(() => {
    if (teams.length === 0) {
      return;
    }
    const nextParams = new URLSearchParams(searchParams);
    if (selectedTeamId == null) {
      nextParams.delete('teamId');
    } else {
      nextParams.set('teamId', String(selectedTeamId));
    }
    if (nextParams.toString() !== searchParams.toString()) {
      setSearchParams(nextParams, { replace: true });
    }
  }, [selectedTeamId, searchParams, setSearchParams, teams.length]);

  const teamStatsById = useMemo(() => {
    const stats = new Map();
    teams.forEach((team) => {
      stats.set(team.id, { users: 0, owners: 0, members: 0, projects: 0 });
    });
    users.forEach((user) => {
      if (!user.team_id) {
        return;
      }
      const current = stats.get(user.team_id) || { users: 0, owners: 0, members: 0, projects: 0 };
      current.users += 1;
      if (user.team_role === 'PRODUCT_OWNER') {
        current.owners += 1;
      }
      if (user.team_role === 'TEAM_MEMBER') {
        current.members += 1;
      }
      stats.set(user.team_id, current);
    });
    projects.forEach((project) => {
      if (!project.team_id) {
        return;
      }
      const current = stats.get(project.team_id) || { users: 0, owners: 0, members: 0, projects: 0 };
      current.projects += 1;
      stats.set(project.team_id, current);
    });
    return stats;
  }, [projects, teams, users]);

  const selectedTeam = useMemo(
    () => teams.find((team) => sameId(team.id, selectedTeamId)) || null,
    [selectedTeamId, teams]
  );

  const selectedTeamStats = selectedTeamId
    ? (teamStatsById.get(selectedTeamId) || { users: 0, owners: 0, members: 0, projects: 0 })
    : { users: 0, owners: 0, members: 0, projects: 0 };

  const selectedTeamUsers = useMemo(
    () => users.filter((user) => sameId(user.team_id, selectedTeamId) && user.team_role),
    [selectedTeamId, users]
  );

  const globalUsers = useMemo(
    () => users.filter((user) => user.global_role),
    [users]
  );

  const filteredTeamUsers = useMemo(
    () => selectedTeamUsers.filter((user) => {
      const matchesRole = teamRoleFilter === 'all' || user.team_role === teamRoleFilter;
      const matchesStatus = userStatusFilter === 'all'
        || (userStatusFilter === 'active' ? user.enabled : !user.enabled);
      return matchesRole && matchesStatus;
    }),
    [selectedTeamUsers, teamRoleFilter, userStatusFilter]
  );

  const filteredGlobalUsers = useMemo(
    () => globalUsers.filter((user) => {
      const matchesRole = globalRoleFilter === 'all' || user.global_role === globalRoleFilter;
      const matchesStatus = userStatusFilter === 'all'
        || (userStatusFilter === 'active' ? user.enabled : !user.enabled);
      return matchesRole && matchesStatus;
    }),
    [globalRoleFilter, globalUsers, userStatusFilter]
  );

  const selectedTeamProjects = useMemo(
    () => projects.filter((project) => sameId(project.team_id, selectedTeamId)),
    [projects, selectedTeamId]
  );

  const isSelf = (target) => target.id === currentUser?.id;

  const userColumns = useMemo(
    () => buildUserColumns((record, action) => {
      if (action === 'edit') {
        setEditingUser(record);
        form.setFieldsValue({
          display_name: record.display_name,
          account_type: record.global_role ? 'global' : 'team',
          global_role: record.global_role || undefined,
          team_role: record.team_role || undefined,
          team_id: record.team_id || undefined,
          enabled: record.enabled,
        });
        setModalOpen(true);
      } else if (action === 'password') {
        setPwdTarget(record);
        pwdForm.resetFields();
        setPwdModalOpen(true);
      } else if (action === 'delete') {
        Modal.confirm({
          title: `Delete user "${record.username}"?`,
          content: 'This action cannot be undone.',
          okText: 'Delete',
          okButtonProps: { danger: true },
          cancelText: 'Cancel',
          onOk: async () => {
            try {
              await deleteUser(record.id);
              message.success('User deleted');
              load();
            } catch (err) {
              message.errorFrom(err, 'Failed to delete user');
            }
          },
        });
      }
    }, isSelf),
    [form, pwdForm, currentUser]
  );

  const resetModalState = () => {
    setModalOpen(false);
    setEditingUser(null);
    form.resetFields();
  };

  const resetTeamModalState = () => {
    setTeamModalOpen(false);
    setEditingTeam(null);
    teamForm.resetFields();
  };

  const openCreate = () => {
    const useTeamAccount = workspaceMode === 'team' && selectedTeamId;
    setEditingUser(null);
    form.setFieldsValue({
      account_type: useTeamAccount ? 'team' : 'global',
      global_role: undefined,
      team_role: undefined,
      team_id: useTeamAccount ? selectedTeamId : undefined,
      enabled: true,
    });
    setModalOpen(true);
  };

  const openCreateTeam = () => {
    setEditingTeam(null);
    teamForm.setFieldsValue({
      name: '',
      default_team: false,
      status: 'active',
    });
    setTeamModalOpen(true);
  };

  const openEditTeam = (team) => {
    setEditingTeam(team);
    teamForm.setFieldsValue({
      name: team.name,
      default_team: team.default_team,
      status: team.status,
    });
    setTeamModalOpen(true);
  };

  const handleSubmit = async () => {
    try {
      const values = await form.validateFields();
      setSubmitting(true);
      const payload = normalizePayload(values);

      if (editingUser) {
        await updateUser(editingUser.id, {
          ...payload,
          enabled: values.enabled,
        });
        message.success('User updated');
      } else {
        await createUser({
          username: values.username?.trim().toLowerCase(),
          password: values.password,
          ...payload,
        });
        message.success('User created');
      }

      resetModalState();
      load();
    } catch (err) {
      if (err?.errorFields) {
        return;
      }
      message.errorFrom(err, 'Failed to save user');
    } finally {
      setSubmitting(false);
    }
  };

  const handleTeamSubmit = async () => {
    try {
      const values = await teamForm.validateFields();
      setSubmitting(true);
      if (editingTeam) {
        await updateTeam(editingTeam.id, {
          name: values.name?.trim(),
          status: values.status,
          resource_version: editingTeam.resource_version,
        });
        message.success('Team updated');
      } else {
        await createTeam({
          name: values.name?.trim(),
        });
        message.success('Team created');
      }
      resetTeamModalState();
      load();
    } catch (err) {
      if (err?.errorFields) {
        return;
      }
      message.errorFrom(err, 'Failed to save team');
    } finally {
      setSubmitting(false);
    }
  };

  const handleChangePassword = async () => {
    try {
      const values = await pwdForm.validateFields();
      setSubmitting(true);
      await changePassword(pwdTarget.id, values.password);
      message.success('Password changed');
      setPwdModalOpen(false);
      setPwdTarget(null);
      pwdForm.resetFields();
    } catch (err) {
      if (err?.errorFields) {
        return;
      }
      message.errorFrom(err, 'Failed to change password');
    } finally {
      setSubmitting(false);
    }
  };

  const handleTeamStatusChange = (team, status) => {
    const isArchive = status === 'archived';
    Modal.confirm({
      title: `${isArchive ? 'Archive' : 'Restore'} team "${team.name}"?`,
      content: isArchive
        ? 'Users and projects stay linked to the team. You can restore it later.'
        : 'Team will become active again.',
      okText: isArchive ? 'Archive' : 'Restore',
      okButtonProps: isArchive ? { danger: true } : undefined,
      cancelText: 'Cancel',
      onOk: async () => {
        try {
          await updateTeam(team.id, {
            status,
            resource_version: team.resource_version,
          });
          message.success(isArchive ? 'Team archived' : 'Team restored');
          load();
        } catch (err) {
          message.errorFrom(err, 'Failed to update team');
        }
      },
    });
  };

  const teamMenuItems = (team) => [
    { key: 'edit', label: 'Edit', icon: <EditOutlined /> },
    {
      key: team.status === 'archived' ? 'restore' : 'archive',
      label: team.status === 'archived' ? 'Restore' : 'Archive',
      icon: <DeleteOutlined />,
      danger: team.status !== 'archived',
      disabled: team.default_team && team.status !== 'archived',
    },
  ];

  return (
    <div className="cards-page users-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Space size={12}>
            <Select
              value={workspaceMode}
              onChange={setWorkspaceMode}
              options={[
                { value: 'team', label: 'Team workspace' },
                { value: 'global', label: 'Global accounts' },
              ]}
              style={{ width: 160 }}
            />
            <Select
              value={teamStatusFilter}
              onChange={setTeamStatusFilter}
              options={[
                { value: 'active', label: 'Active teams' },
                { value: 'archived', label: 'Archived teams' },
                { value: 'all', label: 'All teams' },
              ]}
              style={{ width: 150 }}
            />
            <Button icon={<PlusOutlined />} onClick={openCreateTeam} data-testid="admin-new-team">
              New team
            </Button>
            <Button type="primary" icon={<PlusOutlined />} onClick={openCreate} data-testid="admin-new-user">
              New user
            </Button>
          </Space>
        </div>
      </HeaderActionsPortal>

      <div className="cards-fullscreen users-workspace">
        <div className="users-workspace-grid">
          <Card
            className="users-team-rail"
            title="Teams"
            extra={<Tag>{visibleTeams.length}</Tag>}
            loading={loading}
          >
            {visibleTeams.length === 0 ? (
              <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="No teams found" />
            ) : (
              <div className="users-team-list">
                {visibleTeams.map((team) => {
                  const stats = teamStatsById.get(team.id) || { users: 0, owners: 0, members: 0, projects: 0 };
                  const selected = team.id === selectedTeamId;
                  return (
                    <div
                      key={team.id}
                      className={`users-team-card${selected ? ' is-selected' : ''}`}
                      data-testid="admin-team-card"
                      onClick={() => {
                        setSearchParams((prev) => {
                          const next = new URLSearchParams(prev);
                          next.set('teamId', String(team.id));
                          return next;
                        }, { replace: true });
                      }}
                    >
                      <div className="users-team-card-header">
                        <div className="users-team-card-title-wrap">
                          <div className="users-team-card-title">{team.name}</div>
                          {team.default_team ? (
                            <div className="users-team-card-subtitle">Default team</div>
                          ) : null}
                        </div>
                        <div className="users-team-card-actions" onClick={(event) => event.stopPropagation()}>
                          <Tag color={team.status === 'archived' ? 'default' : 'success'}>
                            {team.status}
                          </Tag>
                          <Dropdown
                            trigger={['click']}
                            menu={{
                              items: teamMenuItems(team),
                              onClick: ({ key }) => {
                                if (key === 'edit') {
                                  openEditTeam(team);
                                }
                                if (key === 'archive') {
                                  handleTeamStatusChange(team, 'archived');
                                }
                                if (key === 'restore') {
                                  handleTeamStatusChange(team, 'active');
                                }
                              },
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
                      <div className="users-team-card-meta">
                        <span>{stats.users} users</span>
                        <span>{stats.projects} projects</span>
                      </div>
                      <div className="users-team-card-meta">
                        <span>{stats.owners} owners</span>
                        <span>{stats.members} members</span>
                      </div>
                    </div>
                  );
                })}
              </div>
            )}
          </Card>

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
                          <span className="users-summary-stat-value">{selectedTeamStats.users}</span>
                        </div>
                        <div className="users-summary-stat">
                          <span className="users-summary-stat-label">Owners</span>
                          <span className="users-summary-stat-value">{selectedTeamStats.owners}</span>
                        </div>
                        <div className="users-summary-stat">
                          <span className="users-summary-stat-label">Projects</span>
                          <span className="users-summary-stat-value">{selectedTeamStats.projects}</span>
                        </div>
                      </div>
                    </div>
                  </Card>

                  <div className="users-main-grid">
                    <Card
                      className="users-table-card"
                      title="Team users"
                      extra={(
                        <Space size={8}>
                          <Select
                            value={teamRoleFilter}
                            onChange={setTeamRoleFilter}
                            options={[{ value: 'all', label: 'All roles' }, ...roleOptions(TEAM_ROLES)]}
                            style={{ width: 140 }}
                          />
                          <Select
                            value={userStatusFilter}
                            onChange={setUserStatusFilter}
                            options={[
                              { value: 'all', label: 'All statuses' },
                              { value: 'active', label: 'Active' },
                              { value: 'disabled', label: 'Disabled' },
                            ]}
                            style={{ width: 140 }}
                          />
                        </Space>
                      )}
                    >
                      <Table
                        rowKey="id"
                        dataSource={filteredTeamUsers}
                        columns={userColumns}
                        loading={loading}
                        pagination={false}
                        size="middle"
                        locale={{ emptyText: 'No users in this team' }}
                        onRow={() => ({ 'data-testid': 'admin-user-row' })}
                      />
                    </Card>

                    <Card className="users-context-card" title="Projects" extra={<Tag>{selectedTeamProjects.length}</Tag>}>
                      {selectedTeamProjects.length === 0 ? (
                        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="No linked projects" />
                      ) : (
                        <div className="users-project-list">
                          {selectedTeamProjects.map((project) => {
                            const primaryRepository = Array.isArray(project?.repositories) ? project.repositories[0] : null;
                            return (
                              <div key={project.id} className="users-project-item">
                                <div className="users-project-name">{project.name}</div>
                                <div className="users-project-meta mono">{primaryRepository?.repo_url || '—'}</div>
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
                        <span className="users-summary-stat-value">{globalUsers.filter((user) => user.global_role === 'ADMIN').length}</span>
                      </div>
                      <div className="users-summary-stat">
                        <span className="users-summary-stat-label">Configurators</span>
                        <span className="users-summary-stat-value">{globalUsers.filter((user) => user.global_role === 'FLOW_CONFIGURATOR').length}</span>
                      </div>
                    </div>
                  </div>
                </Card>

                <div className="users-main-grid">
                  <Card
                    className="users-table-card"
                    title="Global users"
                    extra={(
                      <Space size={8}>
                        <Select
                          value={globalRoleFilter}
                          onChange={setGlobalRoleFilter}
                          options={[{ value: 'all', label: 'All roles' }, ...roleOptions(GLOBAL_ROLES)]}
                          style={{ width: 160 }}
                        />
                        <Select
                          value={userStatusFilter}
                          onChange={setUserStatusFilter}
                          options={[
                            { value: 'all', label: 'All statuses' },
                            { value: 'active', label: 'Active' },
                            { value: 'disabled', label: 'Disabled' },
                          ]}
                          style={{ width: 140 }}
                        />
                      </Space>
                    )}
                  >
                    <Table
                      rowKey="id"
                      dataSource={filteredGlobalUsers}
                      columns={userColumns}
                      loading={loading}
                      pagination={false}
                      size="middle"
                      locale={{ emptyText: 'No global users' }}
                      onRow={() => ({ 'data-testid': 'admin-user-row' })}
                    />
                  </Card>

                  <Card className="users-context-card" title="Visible teams" extra={<Tag>{visibleTeams.length}</Tag>}>
                    {visibleTeams.length === 0 ? (
                      <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="No teams" />
                    ) : (
                      <div className="users-project-list">
                        {visibleTeams.map((team) => {
                          const stats = teamStatsById.get(team.id) || { users: 0, owners: 0, members: 0, projects: 0 };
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

      <Modal
        title={editingUser ? 'Edit user' : 'New user'}
        open={modalOpen}
        onOk={handleSubmit}
        confirmLoading={submitting}
        onCancel={resetModalState}
        okText={editingUser ? 'Save' : 'Create'}
        cancelText="Cancel"
        destroyOnHidden
      >
        <Form form={form} layout="vertical">
          {!editingUser && (
            <Form.Item
              label="Username"
              name="username"
              rules={[{ required: true, message: 'Enter username' }]}
            >
              <Input prefix={<UserOutlined />} autoComplete="off" />
            </Form.Item>
          )}
          <Form.Item
            label="Display name"
            name="display_name"
            rules={[{ required: true, message: 'Enter display name' }]}
          >
            <Input autoComplete="off" />
          </Form.Item>
          {!editingUser && (
            <Form.Item
              label="Password"
              name="password"
              rules={[
                { required: true, message: 'Enter password' },
                { min: 6, message: 'Password must be at least 6 characters' },
              ]}
            >
              <Input.Password autoComplete="new-password" />
            </Form.Item>
          )}
          <Form.Item
            label="Account type"
            name="account_type"
            rules={[{ required: true, message: 'Select account type' }]}
          >
            <Select
              options={[
                { value: 'global', label: 'Global' },
                { value: 'team', label: 'Team' },
              ]}
              data-testid="user-account-type"
            />
          </Form.Item>
          <Form.Item noStyle dependencies={['account_type']}>
            {({ getFieldValue }) => {
              const accountType = getFieldValue('account_type');
              return accountType === 'team' ? (
                <>
                  <Form.Item
                    label="Team role"
                    name="team_role"
                    rules={[{ required: true, message: 'Select a team role' }]}
                  >
                    <Select
                      options={roleOptions(TEAM_ROLES)}
                      placeholder="Select team role"
                      data-testid="user-team-role"
                    />
                  </Form.Item>
                  <Form.Item
                    label="Team"
                    name="team_id"
                    rules={[{ required: true, message: 'Select a team' }]}
                  >
                    <Select
                      options={teamOptions}
                      placeholder="Select team"
                      data-testid="user-team"
                    />
                  </Form.Item>
                </>
              ) : (
                <Form.Item
                  label="Global role"
                  name="global_role"
                  rules={[{ required: true, message: 'Select a global role' }]}
                >
                  <Select
                    options={roleOptions(GLOBAL_ROLES)}
                    placeholder="Select global role"
                  />
                </Form.Item>
              );
            }}
          </Form.Item>
          {editingUser && (
            <Form.Item
              label="Enabled"
              name="enabled"
              valuePropName="checked"
              tooltip={isSelf(editingUser) ? 'Cannot disable your own account' : undefined}
            >
              <Switch disabled={isSelf(editingUser)} />
            </Form.Item>
          )}
        </Form>
      </Modal>

      <Modal
        title={editingTeam ? 'Edit team' : 'New team'}
        open={teamModalOpen}
        onOk={handleTeamSubmit}
        confirmLoading={submitting}
        onCancel={resetTeamModalState}
        okText={editingTeam ? 'Save' : 'Create'}
        cancelText="Cancel"
        destroyOnHidden
      >
        <Form form={teamForm} layout="vertical">
          <Form.Item
            label="Name"
            name="name"
            rules={[{ required: true, message: 'Enter team name' }]}
          >
            <Input autoComplete="off" />
          </Form.Item>
          {editingTeam && (
            <Form.Item
              label="Default team"
              name="default_team"
              valuePropName="checked"
            >
              <Checkbox disabled>Default team</Checkbox>
            </Form.Item>
          )}
          {editingTeam && (
            <Form.Item label="Status" name="status">
              <Select
                options={[
                  { value: 'active', label: 'Active' },
                  { value: 'archived', label: 'Archived' },
                ]}
                disabled={editingTeam.default_team}
              />
            </Form.Item>
          )}
        </Form>
      </Modal>

      <Modal
        title={`Change password — ${pwdTarget?.username}`}
        open={pwdModalOpen}
        onOk={handleChangePassword}
        confirmLoading={submitting}
        onCancel={() => {
          setPwdModalOpen(false);
          setPwdTarget(null);
          pwdForm.resetFields();
        }}
        okText="Change"
        cancelText="Cancel"
        destroyOnHidden
      >
        <Form form={pwdForm} layout="vertical">
          <Form.Item
            label="New password"
            name="password"
            rules={[
              { required: true, message: 'Enter new password' },
              { min: 6, message: 'Password must be at least 6 characters' },
            ]}
          >
            <Input.Password autoComplete="new-password" />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
