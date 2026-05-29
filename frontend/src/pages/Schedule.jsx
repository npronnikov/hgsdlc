import React, { useEffect, useMemo, useState } from 'react';
import {
  Button,
  Dropdown,
  Form,
  Input,
  Modal,
  Select,
  Space,
  Table,
  Tag,
  Typography,
  message,
} from 'antd';
import {
  DeleteOutlined,
  MoreOutlined,
  PlayCircleOutlined,
  PlusOutlined,
  PauseCircleOutlined,
  ReloadOutlined,
} from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import HeaderActionsPortal from '../components/HeaderActionsPortal.jsx';
import { apiRequest } from '../api/request.js';
import {
  createSchedule,
  deleteSchedule,
  listSchedules,
  pauseSchedule,
  resumeSchedule,
  triggerSchedule,
} from '../api/schedules.js';
import { buildEnvObject } from '../utils/envVariables.js';

const { Text } = Typography;

const DEFAULT_TIMEZONE = Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';

function statusColor(status) {
  if (status === 'active') return 'processing';
  if (status === 'paused') return 'default';
  if (status === 'failed_to_create') return 'error';
  if (status === 'completed') return 'success';
  if (status === 'failed') return 'error';
  return 'default';
}

function formatTimestamp(value) {
  if (!value) return '—';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return String(value);
  return date.toLocaleString();
}

export default function Schedule() {
  const navigate = useNavigate();
  const [form] = Form.useForm();
  const [projects, setProjects] = useState([]);
  const [flows, setFlows] = useState([]);
  const [schedules, setSchedules] = useState([]);
  const [loading, setLoading] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [createOpen, setCreateOpen] = useState(false);
  const [selectedProjectId, setSelectedProjectId] = useState(null);
  const [selectedFlowId, setSelectedFlowId] = useState(null);

  const flowById = useMemo(
    () => new Map((flows || []).map((flow) => [flow.flow_id, flow])),
    [flows]
  );
  const projectById = useMemo(
    () => new Map((projects || []).map((project) => [project.id, project])),
    [projects]
  );

  const loadData = async () => {
    setLoading(true);
    try {
      const [projectData, flowData, scheduleData] = await Promise.all([
        apiRequest('/projects'),
        apiRequest('/flows'),
        listSchedules(),
      ]);
      const activeProjects = (projectData || []).filter(
        (project) => (project?.status || '').toLowerCase() === 'active'
      );
      const publishedFlows = (flowData || []).filter(
        (flow) => flow.status === 'published' && (!flow.lifecycle_status || flow.lifecycle_status === 'active')
      );
      setProjects(activeProjects);
      setFlows(publishedFlows);
      setSchedules(scheduleData || []);
      if (!selectedProjectId && activeProjects.length > 0) {
        setSelectedProjectId(activeProjects[0].id);
        form.setFieldValue('project_id', activeProjects[0].id);
        form.setFieldValue('target_branch', activeProjects[0].default_branch || 'main');
      }
    } catch (err) {
      message.error(err.message || 'Failed to load schedules');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    loadData();
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    if (!selectedProjectId) return;
    const project = projectById.get(selectedProjectId);
    if (project) {
      form.setFieldValue('target_branch', project.default_branch || 'main');
    }
  }, [selectedProjectId, projectById, form]);

  const onCreate = async () => {
    try {
      const values = await form.validateFields();
      if (!selectedFlowId) {
        message.error('Select flow');
        return;
      }
      const flow = flowById.get(selectedFlowId);
      if (!flow?.canonical_name) {
        message.error('Selected flow does not have canonical name');
        return;
      }
      setSubmitting(true);
      await createSchedule({
        project_id: values.project_id,
        target_branch: values.target_branch,
        flow_canonical_name: flow.canonical_name,
        feature_request: values.feature_request,
        ai_session_mode: values.ai_session_mode,
        publish_mode: values.publish_mode,
        gate_mode: values.gate_mode,
        work_branch: values.work_branch?.trim() || undefined,
        pr_commit_strategy: values.publish_mode === 'pr' ? (values.pr_commit_strategy || 'squash') : undefined,
        env: buildEnvObject(values.env || {}),
        debug_mode: Boolean(values.debug_mode),
        cron_expr: values.cron_expr,
        timezone: values.timezone,
        overlap_strategy: values.overlap_strategy,
      });
      message.success('Schedule created');
      setCreateOpen(false);
      form.resetFields();
      setSelectedFlowId(null);
      await loadData();
    } catch (err) {
      if (err?.errorFields) return;
      message.error(err.message || 'Failed to create schedule');
    } finally {
      setSubmitting(false);
    }
  };

  const runAction = async (action, row) => {
    try {
      if (action === 'pause') {
        await pauseSchedule(row.id);
        message.success('Schedule paused');
      } else if (action === 'resume') {
        await resumeSchedule(row.id);
        message.success('Schedule resumed');
      } else if (action === 'trigger') {
        await triggerSchedule(row.id);
        message.success('Run triggered');
      } else if (action === 'delete') {
        Modal.confirm({
          title: 'Delete schedule permanently?',
          content: 'This action removes schedule configuration and cannot be undone.',
          okText: 'Delete',
          okButtonProps: { danger: true },
          onOk: async () => {
            await deleteSchedule(row.id);
            message.success('Schedule deleted');
            await loadData();
          },
        });
        return;
      }
      await loadData();
    } catch (err) {
      message.error(err.message || 'Action failed');
    }
  };

  const columns = [
    {
      title: 'Project',
      dataIndex: 'project_id',
      render: (value) => projectById.get(value)?.name || value,
    },
    {
      title: 'Flow',
      dataIndex: 'flow_canonical_name',
      ellipsis: true,
    },
    {
      title: 'Cron',
      dataIndex: 'cron_expr',
      render: (value, row) => (
        <Space direction="vertical" size={0}>
          <Text code>{value}</Text>
          <Text type="secondary">{row.timezone}</Text>
        </Space>
      ),
    },
    {
      title: 'Overlap',
      dataIndex: 'overlap_strategy',
      render: (value) => String(value || '').toUpperCase(),
    },
    {
      title: 'Status',
      dataIndex: 'status',
      render: (value) => <Tag color={statusColor(value)}>{value || 'unknown'}</Tag>,
    },
    {
      title: 'Last run',
      key: 'last_run',
      render: (_, row) => {
        if (!row.last_run_id) return '—';
        return (
          <Button
            type="link"
            size="small"
            onClick={() => navigate(`/run-console?runId=${row.last_run_id}`)}
          >
            {row.last_run_status || 'unknown'}
          </Button>
        );
      },
    },
    {
      title: 'Next fire',
      dataIndex: 'next_fire_at',
      render: formatTimestamp,
    },
    {
      title: '',
      key: 'actions',
      width: 56,
      render: (_, row) => (
        <Dropdown
          trigger={['click']}
          menu={{
            onClick: ({ key }) => runAction(key, row),
            items: [
              { key: 'trigger', icon: <PlayCircleOutlined />, label: 'Trigger now' },
              { key: 'pause', icon: <PauseCircleOutlined />, label: 'Cancel (pause)' },
              { key: 'resume', icon: <ReloadOutlined />, label: 'Resume' },
              { type: 'divider' },
              { key: 'delete', icon: <DeleteOutlined />, label: 'Delete permanently', danger: true },
            ],
          }}
        >
          <Button icon={<MoreOutlined />} />
        </Dropdown>
      ),
    },
  ];

  return (
    <div className="schedule-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Button icon={<ReloadOutlined />} onClick={loadData} loading={loading}>
            Refresh
          </Button>
          <Button
            type="primary"
            icon={<PlusOutlined />}
            onClick={() => {
              setCreateOpen(true);
              form.setFieldsValue({
                project_id: selectedProjectId || undefined,
                ai_session_mode: 'isolated_attempt_sessions',
                publish_mode: 'local',
                gate_mode: 'require_all_gates',
                overlap_strategy: 'skip',
                timezone: DEFAULT_TIMEZONE,
              });
            }}
          >
            New schedule
          </Button>
        </div>
      </HeaderActionsPortal>

      <Table
        rowKey="id"
        loading={loading}
        dataSource={schedules}
        columns={columns}
        className="schedule-table"
        pagination={{ pageSize: 20, showSizeChanger: false }}
      />

      <Modal
        title="Create schedule"
        open={createOpen}
        onCancel={() => setCreateOpen(false)}
        onOk={onCreate}
        confirmLoading={submitting}
        width={760}
        okText="Create"
      >
        <Form form={form} layout="vertical">
          <div className="schedule-form-grid">
            <Form.Item
              name="project_id"
              label="Project"
              rules={[{ required: true, message: 'Select project' }]}
            >
              <Select
                options={projects.map((project) => ({ value: project.id, label: project.name }))}
                onChange={(value) => setSelectedProjectId(value)}
              />
            </Form.Item>

            <Form.Item
              name="target_branch"
              label="Target branch"
              rules={[{ required: true, message: 'Specify target branch' }]}
            >
              <Input />
            </Form.Item>

            <Form.Item
              name="flow_id"
              label="Flow"
              rules={[{ required: true, message: 'Select flow' }]}
            >
              <Select
                options={flows.map((flow) => ({
                  value: flow.flow_id,
                  label: flow.canonical_name || flow.flow_id,
                }))}
                onChange={(value) => setSelectedFlowId(value)}
              />
            </Form.Item>

            <Form.Item
              name="publish_mode"
              label="Publish mode"
              initialValue="local"
              rules={[{ required: true, message: 'Select publish mode' }]}
            >
              <Select
                options={[
                  { value: 'local', label: 'Local' },
                  { value: 'branch', label: 'Branch' },
                  { value: 'direct_push', label: 'Direct push' },
                  { value: 'pr', label: 'PR' },
                ]}
              />
            </Form.Item>

            <Form.Item
              name="gate_mode"
              label="Gate mode"
              initialValue="require_all_gates"
              rules={[{ required: true, message: 'Select gate mode' }]}
            >
              <Select
                options={[
                  { value: 'skip_all_gates', label: 'Skip all gates' },
                  { value: 'require_all_gates', label: 'Require all gates' },
                  { value: 'require_po_gates_only', label: 'Require PO gates only' },
                ]}
              />
            </Form.Item>

            <Form.Item
              name="ai_session_mode"
              label="AI session mode"
              initialValue="isolated_attempt_sessions"
              rules={[{ required: true, message: 'Select AI mode' }]}
            >
              <Select
                options={[
                  { value: 'isolated_attempt_sessions', label: 'Isolated attempts' },
                  { value: 'shared_run_session', label: 'Shared run session' },
                ]}
              />
            </Form.Item>

            <Form.Item name="work_branch" label="Work branch">
              <Input placeholder="run/<runId> default" />
            </Form.Item>

            <Form.Item name="pr_commit_strategy" label="PR commit strategy" initialValue="squash">
              <Select options={[{ value: 'squash', label: 'squash' }]} />
            </Form.Item>

            <Form.Item
              name="cron_expr"
              label="Cron expression"
              rules={[{ required: true, message: 'Specify cron expression' }]}
            >
              <Input placeholder="0 */30 * * * *" />
            </Form.Item>

            <Form.Item
              name="timezone"
              label="Timezone"
              rules={[{ required: true, message: 'Specify timezone' }]}
              initialValue={DEFAULT_TIMEZONE}
            >
              <Input />
            </Form.Item>

            <Form.Item
              name="overlap_strategy"
              label="Overlap strategy"
              initialValue="skip"
              rules={[{ required: true, message: 'Select overlap strategy' }]}
            >
              <Select
                options={[
                  { value: 'skip', label: 'SKIP' },
                  { value: 'queue_one', label: 'QUEUE_ONE' },
                  { value: 'start_anyway', label: 'START_ANYWAY' },
                ]}
              />
            </Form.Item>
          </div>

          <Form.Item
            name="feature_request"
            label="Feature request"
            rules={[{ required: true, message: 'Describe feature request' }]}
          >
            <Input.TextArea rows={5} />
          </Form.Item>

          <Form.Item name={['env', 'ticket']} label="env.ticket">
            <Input placeholder="Optional env variable" />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
