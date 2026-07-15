import { useEffect, useMemo, useState } from 'react';
import { Button, Card, Dropdown, Form, Input, Modal, Select, Space } from 'antd';
import { message } from '../ui/notifications.js';
import { DeleteOutlined, EditOutlined, MoreOutlined, PlusOutlined, SettingOutlined } from '@ant-design/icons';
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

const { TextArea } = Input;

export default function Projects() {
  const { user } = useAuth();
  const navigate = useNavigate();
  const canAssignTeam = isAdmin(user) || isFlowConfigurator(user);
  const [projects, setProjects] = useState([]);
  const [teams, setTeams] = useState([]);
  const [loading, setLoading] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [isModalOpen, setIsModalOpen] = useState(false);
  const [editingProject, setEditingProject] = useState(null);
  const [statusFilter, setStatusFilter] = useState('active');
  const [form] = Form.useForm();
  const lockedTeamId = user?.team_id || (!canAssignTeam && teams.length === 1 ? teams[0]?.id : undefined);

  const loadProjects = async () => {
    setLoading(true);
    try {
      const data = await apiRequest('/projects');
      setProjects(data || []);
      const teamsData = await apiRequest('/teams').catch(() => []);
      setTeams(Array.isArray(teamsData) ? teamsData : []);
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

  const openEdit = (project) => {
    setEditingProject(project);
    form.setFieldsValue({
      name: project.name,
      description: project.description || '',
      repo_url: project.repo_url,
      default_branch: project.default_branch,
      team_id: project.team_id || undefined,
    });
    setIsModalOpen(true);
  };

  const submitForm = async () => {
    try {
      const values = await form.validateFields();
      setSubmitting(true);
      const payload = {
        name: values.name?.trim(),
        description: values.description?.trim() || '',
        repo_url: values.repo_url?.trim(),
        team_id: values.team_id || undefined,
      };
      const trimmedBranch = values.default_branch?.trim();
      if (trimmedBranch) {
        payload.default_branch = trimmedBranch;
      }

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
            {visibleProjects.map((project) => (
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
                <div className="resource-card-description mono project-repo-url">{project.repo_url}</div>
                <div className="resource-card-footer resource-card-footer-stack">
                  <span className="resource-canonical mono">team: {project.team_name || '—'}</span>
                  <span className="resource-canonical mono">branch: {project.default_branch}</span>
                  <span className="resource-canonical mono">last run: {project.last_run_id || '—'}</span>
                </div>
              </Card>
            ))}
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
            label="Repository URL"
            name="repo_url"
            rules={[{ required: true, message: 'Enter repository URL' }]}
            extra="If you use an SSH URL (git@...), SSH keys must be configured on the machine where runtime runs."
          >
            <Input />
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
          <Form.Item label="Default branch" name="default_branch">
            <Input placeholder="main" />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
