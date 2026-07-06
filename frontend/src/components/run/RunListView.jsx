import { useEffect, useMemo, useState } from "react";
import {
  Button, Card, Empty, Input, Select, Space, Table,
} from 'antd';
import { message } from '../../ui/notifications.js';
import { ReloadOutlined, SearchOutlined } from "@ant-design/icons";
import HeaderActionsPortal from "../HeaderActionsPortal.jsx";
import StatusTag, { formatStatusLabel } from "../StatusTag.jsx";
import { useAuth } from "../../auth/AuthContext.jsx";
import { getRunDetailPath, isProductOwner } from "../../auth/roleModel.js";
import { apiRequest } from "../../api/request.js";
import {
  ACTIVE_RUN_STATUSES, formatDate, formatRunIdLabel, resolveRunProjectName, normalizeSearch,
} from "../../utils/runConsoleFormat.js";

const FAILED_GROUP_STATUSES = ["failed", "publish_failed", "cancelled", "crashed"];
const RUN_LIST_PAGE_SIZE = 10;
const RUN_LIST_SCROLL_Y_FULL_HEIGHT = "calc(100dvh - 330px)";

export default function RunListView({ navigate, initialStatusFilter, initialProjectFilter, initialSearchText }) {
  const { user } = useAuth();
  const [runs, setRuns] = useState([]);
  const [projects, setProjects] = useState([]);
  const [loading, setLoading] = useState(false);
  const [searchText, setSearchText] = useState(initialSearchText || '');
  const [statusFilter, setStatusFilter] = useState(initialStatusFilter || null);
  const [projectFilter, setProjectFilter] = useState(initialProjectFilter || null);

  const load = async () => {
    setLoading(true);
    try {
      const [runsData, projectsData] = await Promise.all([
        apiRequest('/runs?limit=200'),
        apiRequest('/projects'),
      ]);
      setRuns(runsData || []);
      setProjects(projectsData || []);
    } catch (err) {
      message.error(err.message || 'Failed to load latest runs');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    load();
  }, []);

  const projectNames = useMemo(() => {
    const next = new Map();
    for (const project of projects) {
      next.set(project.id, project.name);
    }
    return next;
  }, [projects]);

  const rows = useMemo(() => {
    const query = normalizeSearch(searchText);
    return runs
      .map((run) => ({
        ...run,
        project_name: projectNames.get(run.project_id) || run.project_id || '—',
      }))
      .filter((run) => {
        if (statusFilter === 'active' && !ACTIVE_RUN_STATUSES.includes(run.status)) {
          return false;
        }
        if (statusFilter === 'failed_group' && !FAILED_GROUP_STATUSES.includes(run.status)) {
          return false;
        }
        if (statusFilter && !['active', 'failed_group'].includes(statusFilter) && run.status !== statusFilter) {
          return false;
        }
        if (projectFilter && run.project_id !== projectFilter) {
          return false;
        }
        if (!query) {
          return true;
        }
        const searchable = [
          run.run_id,
          run.project_name,
          run.target_branch,
          run.flow_canonical_name,
          run.status,
          run.publish_status,
          run.current_node_id,
        ]
          .filter(Boolean)
          .join(' ')
          .toLowerCase();
        return searchable.includes(query);
      });
  }, [projectFilter, projectNames, runs, searchText, statusFilter]);

  const statusOptions = useMemo(() => {
    const set = new Set(runs.map((run) => run.status).filter(Boolean));
    return [
      { value: 'active', label: 'Active (created/running/waiting)' },
      { value: 'failed_group', label: 'Failed Group (failed/publish_failed/cancelled)' },
      ...Array.from(set).map((value) => ({ value, label: formatStatusLabel(value) })),
    ];
  }, [runs]);

  const projectOptions = useMemo(() => projects.map((project) => ({
    value: project.id,
    label: project.name,
  })), [projects]);

  const stats = useMemo(() => {
    const total = rows.length;
    const active = rows.filter((run) => ACTIVE_RUN_STATUSES.includes(run.status)).length;
    const waitingGate = rows.filter((run) => run.status === 'waiting_gate').length;
    const publishFailed = rows.filter((run) => run.status === 'publish_failed').length;
    const completed = rows.filter((run) => run.status === 'completed').length;
    return {
      total,
      active,
      waitingGate,
      publishFailed,
      completed,
    };
  }, [rows]);

  const columns = [
    {
      title: 'Run',
      key: 'run',
      render: (_, run) => {
        const projectName = resolveRunProjectName(run);
        return (
          <div className="run-console-run-cell">
            <div className="run-console-run-main mono">{formatRunIdLabel(run)}</div>
            <div className="run-console-run-meta">
              <span className="mono">{run.flow_canonical_name || '—'}</span>
              <span>{projectName}</span>
            </div>
          </div>
        );
      },
    },
    {
      title: 'Started',
      dataIndex: 'created_at',
      key: 'created_at',
      width: 180,
      responsive: ['md'],
      render: (value) => <span className="mono">{formatDate(value)}</span>,
    },
    {
      title: 'Project',
      dataIndex: 'project_name',
      key: 'project_name',
      width: 220,
      responsive: ['xl'],
    },
    {
      title: 'Branch',
      dataIndex: 'target_branch',
      key: 'target_branch',
      width: 140,
      responsive: ['lg'],
      render: (value) => <span className="mono">{value || '—'}</span>,
    },
    {
      title: 'Node',
      dataIndex: 'current_node_id',
      key: 'current_node_id',
      width: 170,
      responsive: ['xl'],
      render: (value) => <span className="mono">{value || '—'}</span>,
    },
    {
      title: 'Status',
      dataIndex: 'status',
      key: 'status',
      width: 140,
      render: (value) => <StatusTag value={value} />,
    },
    {
      title: 'Publish',
      dataIndex: 'publish_status',
      key: 'publish_status',
      width: 140,
      responsive: ['lg'],
      render: (value) => value ? <StatusTag value={value} /> : '—',
    },
  ];

  return (
    <div className="cards-page run-console-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls run-console-header">
          <Space wrap className="run-console-list-controls">
            <Input
              allowClear
              value={searchText}
              onChange={(event) => setSearchText(event.target.value)}
              placeholder="Search run id, flow, branch, node"
              prefix={<SearchOutlined />}
              style={{ width: 320 }}
            />
            <Select
              allowClear
              value={statusFilter}
              onChange={(value) => setStatusFilter(value || null)}
              options={statusOptions}
              placeholder="Status"
              optionFilterProp="label"
              style={{ width: 180 }}
            />
            <Select
              allowClear
              value={projectFilter}
              onChange={(value) => setProjectFilter(value || null)}
              options={projectOptions}
              placeholder="Project"
              optionFilterProp="label"
              style={{ width: 220 }}
            />
            <Button onClick={load} loading={loading} icon={<ReloadOutlined />}>Refresh</Button>
          </Space>
        </div>
      </HeaderActionsPortal>

      <div className="run-console-summary-grid">
        <Card className="run-console-summary-card" hoverable size="small">
          <div className="card-label">Total Runs</div>
          <div className="run-console-summary-value">{stats.total}</div>
        </Card>
        <Card className="run-console-summary-card run-console-summary-card-active" hoverable size="small">
          <div className="card-label">Active</div>
          <div className="run-console-summary-value">{stats.active}</div>
        </Card>
        <Card className="run-console-summary-card run-console-summary-card-waiting" hoverable size="small">
          <div className="card-label">Waiting Gate</div>
          <div className="run-console-summary-value">{stats.waitingGate}</div>
        </Card>
        <Card className="run-console-summary-card run-console-summary-card-failed" hoverable size="small">
          <div className="card-label">Publish Failed</div>
          <div className="run-console-summary-value">{stats.publishFailed}</div>
        </Card>
        <Card className="run-console-summary-card run-console-summary-card-success" hoverable size="small">
          <div className="card-label">Completed</div>
          <div className="run-console-summary-value">{stats.completed}</div>
        </Card>
      </div>

      <Card className="run-console-list-table-card run-console-list-table-card--full-height">
        {rows.length === 0 ? (
          <Empty description="No runs match current filters" />
        ) : (
          <Table
            rowKey="run_id"
            loading={loading}
            columns={columns}
            dataSource={rows}
            tableLayout="fixed"
            sticky
            scroll={{ x: 1100, y: RUN_LIST_SCROLL_Y_FULL_HEIGHT }}
            pagination={{ pageSize: RUN_LIST_PAGE_SIZE, showSizeChanger: false, hideOnSinglePage: true }}
            rowClassName={(record) => `run-console-row run-console-row-${record.status || 'unknown'}`}
            onRow={(record) => ({
              onClick: () => {
                if (record.debug_mode && record.flow_canonical_name && !isProductOwner(user)) {
                  navigate(`/flow-debug?flowId=${encodeURIComponent(record.flow_canonical_name)}&runId=${record.run_id}`);
                  return;
                }
                navigate(getRunDetailPath(user, record.run_id));
              },
              style: { cursor: 'pointer' },
            })}
          />
        )}
      </Card>
    </div>
  );
}
