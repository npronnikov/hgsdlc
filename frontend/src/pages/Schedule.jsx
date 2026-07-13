import { useEffect, useMemo, useState } from 'react';
import {
  Button,
  Card,
  Dropdown,
  Form,
  Input,
  Modal,
  Select,
  Space,
  Table,
  Tag,
  Typography,
  } from 'antd';
import { message } from '../ui/notifications.js';
import {
  EditOutlined,
  DeleteOutlined,
  MoreOutlined,
  PlayCircleOutlined,
  PlusOutlined,
  PauseCircleOutlined,
  ReloadOutlined,
  SearchOutlined,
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
  updateSchedule,
} from '../api/schedules.js';
import { parse as parseYaml } from 'yaml';
import { buildEnvObject, collectRequiredEnvVarsFromNodes } from '../utils/envVariables.js';
import { filterScheduleFlowsByRuntimeAgent, normalizeCodingAgent } from '../utils/scheduleFlows.js';
import {
  buildRepositoryLaunchPayload,
  defaultRepositoryAliasesForFlow,
  isMultirepositoryFlow,
  projectRepositories,
} from '../utils/repositoryLaunch.js';
import {
  buildRepositoryAliasMapping,
  buildRepositoryMappingState,
  extractFlowRepositoryAliases,
} from '../utils/flowRepositoryAliases.js';
import {
  getFirstEnabledPublishMode,
  toPublishModeSelectOptions,
  usePublishModes,
} from '../hooks/usePublishModes.js';

const { Text } = Typography;

const DEFAULT_TIMEZONE = Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';
const SCHEDULE_STATUS_OPTIONS = [
  { value: 'active', label: 'Active' },
  { value: 'paused', label: 'Paused' },
];
const EDITING_FLOW_SENTINEL = '__current_schedule_flow__';
const OVERLAP_LABELS = {
  skip: 'Skip if run is active',
  queue_one: 'Queue one pending window',
  start_anyway: 'Start anyway (parallel)',
};
const GATE_MODE_LABELS = {
  skip_all_gates: 'Skip all gates',
  require_all_gates: 'Require all gates',
  require_po_gates_only: 'Require PO gates only',
};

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

function normalizeSearch(value) {
  return String(value || '').trim().toLowerCase();
}

function toRequestRowStatus(scheduleStatus) {
  if (scheduleStatus === 'active') {
    return 'published';
  }
  if (scheduleStatus === 'paused') {
    return 'pending_approval';
  }
  return 'failed';
}

function buildRepositoryBranchOverrides(values) {
  const selectedAliases = new Set(Array.isArray(values.repository_aliases) ? values.repository_aliases : []);
  const overrides = Object.fromEntries(
    Object.entries(values.repository_branch_overrides || {})
      .map(([alias, branch]) => [String(alias || '').trim(), String(branch || '').trim()])
      .filter(([alias, branch]) => alias && branch && selectedAliases.has(alias))
  );
  return Object.keys(overrides).length > 0
    ? { repository_branch_overrides: overrides }
    : {};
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
  const [editingSchedule, setEditingSchedule] = useState(null);
  const [selectedProjectId, setSelectedProjectId] = useState(null);
  const [selectedFlowId, setSelectedFlowId] = useState(null);
  const [flowDetails, setFlowDetails] = useState(null);
  const [branchOverridesOpen, setBranchOverridesOpen] = useState(false);
  const [repositoryMappingOpen, setRepositoryMappingOpen] = useState(false);
  const [repositoryAliasMapping, setRepositoryAliasMapping] = useState({});
  const [requiredEnvVars, setRequiredEnvVars] = useState([]);
  const [flowDetailsLoading, setFlowDetailsLoading] = useState(false);
  const [statusFilter, setStatusFilter] = useState(null);
  const [projectFilter, setProjectFilter] = useState(null);
  const [searchText, setSearchText] = useState('');
  const [, setRuntimeCodingAgent] = useState(null);
  const publishModeOptions = usePublishModes('schedule');
  const publishModeValue = Form.useWatch('publish_mode', form);
  const repositoryAliasesValue = Form.useWatch('repository_aliases', form);
  const selectedRepositoryAliasList = useMemo(
    () => (Array.isArray(repositoryAliasesValue) ? repositoryAliasesValue : [])
      .map((alias) => String(alias || '').trim())
      .filter(Boolean),
    [repositoryAliasesValue]
  );

  const flowById = useMemo(
    () => new Map((flows || []).map((flow) => [flow.flow_id, flow])),
    [flows]
  );
  const flowIdByCanonicalName = useMemo(
    () => new Map((flows || []).map((flow) => [flow.canonical_name, flow.flow_id])),
    [flows]
  );
  const projectById = useMemo(
    () => new Map((projects || []).map((project) => [project.id, project])),
    [projects]
  );
  const projectOptions = useMemo(
    () => projects.map((project) => ({ value: project.id, label: project.name })),
    [projects]
  );
  const selectedProject = useMemo(
    () => projectById.get(selectedProjectId) || null,
    [projectById, selectedProjectId]
  );
  const selectedProjectRepositories = useMemo(
    () => projectRepositories(selectedProject),
    [selectedProject]
  );
  const selectedProjectIsMultirepository = selectedProjectRepositories.length > 1;
  const selectedProjectRepositoryOptions = useMemo(
    () => selectedProjectRepositories.map((repository) => {
      const defaultBranch = repository?.default_branch || 'main';
      return {
        value: repository.alias,
        tagLabel: `repo:${repository.alias}->branch(${defaultBranch})`,
        label: (
          <div className="run-launch-repository-option">
            <span>
              <span className="run-launch-repository-label">alias</span>
              <span className="mono">{repository.alias}</span>
            </span>
            <span>
              <span className="run-launch-repository-label">branch</span>
              <span className="mono">{defaultBranch}</span>
            </span>
          </div>
        ),
      };
    }),
    [selectedProjectRepositories]
  );
  const selectedScheduleRepositories = useMemo(
    () => selectedProjectRepositories
      .filter((repository) => selectedRepositoryAliasList.includes(repository.alias)),
    [selectedProjectRepositories, selectedRepositoryAliasList]
  );
  const selectedFlowIsMultirepository = isMultirepositoryFlow(flowDetails);
  const selectedFlowIsSingleRepository = Boolean(
    selectedFlowId
    && selectedFlowId !== EDITING_FLOW_SENTINEL
    && flowDetails
    && !selectedFlowIsMultirepository
  );
  const selectedProjectAliasOptionsForArtifacts = useMemo(
    () => selectedScheduleRepositories
      .map((repository) => ({ value: repository.alias, label: repository.alias })),
    [selectedScheduleRepositories]
  );
  const repositoryMappingState = useMemo(() => {
    if (!selectedFlowIsMultirepository) {
      return null;
    }
    return buildRepositoryMappingState({
      flowAliases: extractFlowRepositoryAliases(flowDetails),
      selectedAliases: selectedRepositoryAliasList,
      mapping: repositoryAliasMapping,
    });
  }, [flowDetails, repositoryAliasMapping, selectedFlowIsMultirepository, selectedRepositoryAliasList]);
  const flowAliasByProjectAlias = useMemo(() => {
    const entries = Object.entries(repositoryMappingState?.effectiveMapping || {});
    return Object.fromEntries(entries.map(([flowAlias, projectAlias]) => [projectAlias, flowAlias]));
  }, [repositoryMappingState?.effectiveMapping]);
  const selectedProjectAliasOptionsForMapping = useMemo(
    () => selectedScheduleRepositories
      .map((repository) => ({ value: repository.alias, label: repository.alias })),
    [selectedScheduleRepositories]
  );
  const flowAliasOptionsForMapping = useMemo(
    () => (repositoryMappingState?.flowAliases || [])
      .map((alias) => ({ value: alias, label: alias })),
    [repositoryMappingState?.flowAliases]
  );
  const showProjectArtifactsRepositorySelect = selectedFlowIsSingleRepository
    && selectedRepositoryAliasList.length > 1;
  const publishModeSelectOptions = useMemo(
    () => toPublishModeSelectOptions(publishModeOptions),
    [publishModeOptions]
  );
  const flowOptions = useMemo(() => {
    const options = flows.map((flow) => ({
      value: flow.flow_id,
      label: flow.canonical_name || flow.flow_id,
      canonicalName: flow.canonical_name || '',
    }));
    if (editingSchedule?.flow_canonical_name && !flowIdByCanonicalName.has(editingSchedule.flow_canonical_name)) {
      options.unshift({
        value: EDITING_FLOW_SENTINEL,
        label: `${editingSchedule.flow_canonical_name} (current)`,
        canonicalName: editingSchedule.flow_canonical_name,
      });
    }
    return options;
  }, [editingSchedule, flowIdByCanonicalName, flows]);

  const loadData = async () => {
    setLoading(true);
    try {
      const [projectData, flowData, scheduleData, settingsData] = await Promise.all([
        apiRequest('/projects'),
        apiRequest('/flows'),
        listSchedules(),
        apiRequest('/settings/runtime').catch(() => null),
      ]);
      const activeProjects = (projectData || []).filter(
        (project) => (project?.status || '').toLowerCase() === 'active'
      );
      const normalizedRuntimeAgent = normalizeCodingAgent(settingsData?.coding_agent);
      const publishedFlows = filterScheduleFlowsByRuntimeAgent(flowData, normalizedRuntimeAgent);
      setProjects(activeProjects);
      setRuntimeCodingAgent(normalizedRuntimeAgent);
      setFlows(publishedFlows);
      setSchedules(scheduleData || []);
      if (!selectedProjectId && activeProjects.length > 0) {
        setSelectedProjectId(activeProjects[0].id);
        form.setFieldValue('project_id', activeProjects[0].id);
        form.setFieldValue('target_branch', activeProjects[0].default_branch || 'main');
        const defaultAliases = defaultRepositoryAliasesForFlow(activeProjects[0], null);
        form.setFieldValue('repository_aliases', defaultAliases);
        form.setFieldValue('flow_repository_alias', defaultAliases[0]);
      }
    } catch (err) {
      message.errorFrom(err, 'Failed to load schedules');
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
    if (editingSchedule) return;
    const project = projectById.get(selectedProjectId);
    if (project) {
      form.setFieldValue('target_branch', project.default_branch || 'main');
      const defaultAliases = defaultRepositoryAliasesForFlow(project, flowDetails);
      form.setFieldValue('repository_aliases', defaultAliases);
      form.setFieldValue('flow_repository_alias', defaultAliases[0]);
      form.setFieldValue('repository_branch_overrides', {});
      setRepositoryAliasMapping(buildRepositoryAliasMapping({
        flowAliases: extractFlowRepositoryAliases(flowDetails),
        selectedAliases: defaultAliases,
      }) || {});
    }
  }, [selectedProjectId, projectById, flowDetails, form, editingSchedule]);

  useEffect(() => {
    if (editingSchedule) {
      return;
    }
    const selectedMode = (publishModeOptions || []).find((item) => item.value === publishModeValue);
    const nextPublishMode = getFirstEnabledPublishMode(publishModeOptions);
    if ((!publishModeValue || !selectedMode || selectedMode.enabled === false) && nextPublishMode) {
      form.setFieldValue('publish_mode', nextPublishMode);
    }
  }, [editingSchedule, form, publishModeOptions, publishModeValue]);

  useEffect(() => {
    if (!selectedFlowId) {
      setFlowDetails(null);
      setRepositoryMappingOpen(false);
      setRepositoryAliasMapping({});
      setRequiredEnvVars([]);
      form.setFieldValue('env', {});
      form.setFieldValue('repository_aliases', []);
      form.setFieldValue('flow_repository_alias', undefined);
      return;
    }
    if (selectedFlowId === EDITING_FLOW_SENTINEL) {
      setFlowDetails(null);
      setRequiredEnvVars([]);
      return;
    }
    let active = true;
    const loadFlowDetails = async () => {
      setFlowDetailsLoading(true);
      try {
        const flowDetails = await apiRequest(`/flows/${selectedFlowId}`);
        if (!active) {
          return;
        }
        setFlowDetails(flowDetails);
        const parsed = parseYaml(flowDetails?.flow_yaml || '');
        const rawNodes = Array.isArray(parsed?.nodes) ? parsed.nodes : [];
        const keys = collectRequiredEnvVarsFromNodes(rawNodes);
        setRequiredEnvVars(keys);
        const project = projectById.get(form.getFieldValue('project_id'));
        const defaultAliases = defaultRepositoryAliasesForFlow(project, flowDetails);
        form.setFieldValue('repository_aliases', defaultAliases);
        form.setFieldValue('flow_repository_alias', defaultAliases[0]);
        setRepositoryAliasMapping(buildRepositoryAliasMapping({
          flowAliases: extractFlowRepositoryAliases(flowDetails),
          selectedAliases: defaultAliases,
        }) || {});
        const currentEnv = form.getFieldValue('env') || {};
        const nextEnv = {};
        keys.forEach((key) => {
          if (Object.prototype.hasOwnProperty.call(currentEnv, key)) {
            nextEnv[key] = currentEnv[key];
          }
        });
        form.setFieldValue('env', nextEnv);
      } catch (err) {
        if (!active) {
          return;
        }
        setRequiredEnvVars([]);
        form.setFieldValue('env', {});
        message.errorFrom(err, 'Failed to load flow details');
      } finally {
        if (active) {
          setFlowDetailsLoading(false);
        }
      }
    };
    loadFlowDetails();
    return () => {
      active = false;
    };
  }, [selectedFlowId, form, projectById]);

  const submitSchedule = async () => {
    try {
      const values = await form.validateFields();
      const flowCanonicalName = selectedFlowId === EDITING_FLOW_SENTINEL
        ? editingSchedule?.flow_canonical_name
        : selectedFlowId
          ? flowById.get(selectedFlowId)?.canonical_name
          : editingSchedule?.flow_canonical_name;
      if (!flowCanonicalName) {
        message.error('Selected flow does not have canonical name');
        return;
      }
      if (selectedFlowIsMultirepository) {
        const mappingState = buildRepositoryMappingState({
          flowAliases: extractFlowRepositoryAliases(flowDetails),
          selectedAliases: values.repository_aliases,
          mapping: repositoryAliasMapping,
        });
        if (!mappingState.launchable) {
          message.error('Map flow aliases before creating schedule');
          return;
        }
      }
      setSubmitting(true);
      const project = projectById.get(values.project_id);
      const repositoryPayload = buildRepositoryLaunchPayload({
        flow: flowDetails,
        project,
        aliases: values.repository_aliases,
        repositoryAliasMapping,
        flowRepositoryAlias: values.flow_repository_alias,
      });
      const payload = {
        project_id: values.project_id,
        target_branch: values.target_branch,
        flow_canonical_name: flowCanonicalName,
        feature_request: values.feature_request,
        ai_session_mode: 'isolated_attempt_sessions',
        publish_mode: values.publish_mode,
        gate_mode: values.gate_mode,
        work_branch: values.work_branch?.trim() || undefined,
        pr_commit_strategy: values.publish_mode === 'pr' ? (values.pr_commit_strategy || 'squash') : undefined,
        env: buildEnvObject(values.env || {}),
        debug_mode: Boolean(values.debug_mode),
        cron_expr: values.cron_expr,
        timezone: values.timezone,
        overlap_strategy: values.overlap_strategy,
        ...repositoryPayload,
        ...buildRepositoryBranchOverrides(values),
      };
      if (editingSchedule?.id) {
        await updateSchedule(editingSchedule.id, payload);
        message.success('Schedule updated');
      } else {
        await createSchedule(payload);
        message.success('Schedule created');
      }
      setCreateOpen(false);
      setEditingSchedule(null);
      form.resetFields();
      setSelectedFlowId(null);
      setBranchOverridesOpen(false);
      setRepositoryMappingOpen(false);
      await loadData();
    } catch (err) {
      if (err?.errorFields) return;
      message.errorFrom(err, 'Failed to create schedule');
    } finally {
      setSubmitting(false);
    }
  };

  const openCreateDialog = () => {
    setEditingSchedule(null);
    setSelectedFlowId(null);
    setRequiredEnvVars([]);
    setFlowDetails(null);
    setBranchOverridesOpen(false);
    setRepositoryMappingOpen(false);
    setRepositoryAliasMapping({});
    setCreateOpen(true);
    const project = projectById.get(selectedProjectId) || projects[0] || null;
    const defaultAliases = defaultRepositoryAliasesForFlow(project, null);
    form.setFieldsValue({
      project_id: selectedProjectId || undefined,
      repository_aliases: defaultAliases,
      flow_repository_alias: defaultAliases[0],
      repository_branch_overrides: {},
      ai_session_mode: 'isolated_attempt_sessions',
      gate_mode: 'require_all_gates',
      overlap_strategy: 'skip',
      timezone: DEFAULT_TIMEZONE,
      env: {},
    });
  };

  const parseEnvJson = (rawEnvJson) => {
    if (!rawEnvJson) {
      return {};
    }
    try {
      const parsed = JSON.parse(rawEnvJson);
      return parsed && typeof parsed === 'object' ? parsed : {};
    } catch (_) {
      return {};
    }
  };

  const openEditDialog = (row) => {
    const flowId = flowIdByCanonicalName.get(row.flow_canonical_name) || EDITING_FLOW_SENTINEL;
    setEditingSchedule(row);
    setSelectedProjectId(row.project_id || null);
    setSelectedFlowId(flowId);
    setBranchOverridesOpen(false);
    setRepositoryMappingOpen(false);
    setCreateOpen(true);
    form.setFieldsValue({
      project_id: row.project_id,
      target_branch: row.target_branch,
      flow_id: flowId || undefined,
      feature_request: row.feature_request,
      ai_session_mode: 'isolated_attempt_sessions',
      publish_mode: row.publish_mode,
      gate_mode: row.gate_mode || 'require_all_gates',
      work_branch: row.work_branch || undefined,
      pr_commit_strategy: row.pr_commit_strategy || 'squash',
      repository_aliases: row.repository_aliases || [],
      repository_alias_mapping: row.repository_alias_mapping || {},
      flow_repository_alias: row.flow_repository_alias || undefined,
      repository_branch_overrides: row.repository_branch_overrides || {},
      env: parseEnvJson(row.env_json),
      debug_mode: Boolean(row.debug_mode),
      cron_expr: row.cron_expr,
      timezone: row.timezone || DEFAULT_TIMEZONE,
      overlap_strategy: row.overlap_strategy || 'skip',
    });
    setRepositoryAliasMapping(row.repository_alias_mapping || {});
  };

  const runAction = async (action, row) => {
    try {
      if (action === 'edit') {
        openEditDialog(row);
        return;
      }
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
      message.errorFrom(err, 'Failed to complete schedule action');
    }
  };

  const columns = [
    {
      title: 'Project',
      dataIndex: 'project_id',
      render: (value, row) => {
        const repositoryAliases = Array.isArray(row.repository_aliases)
          ? row.repository_aliases.filter(Boolean)
          : [];
        return (
          <Space direction="vertical" size={4}>
            <span>{projectById.get(value)?.name || value}</span>
            {repositoryAliases.length > 0 && (
              <Space size={[4, 4]} wrap>
                {repositoryAliases.map((alias) => (
                  <Tag key={alias} className="schedule-project-repository-tag">
                    {alias}
                  </Tag>
                ))}
              </Space>
            )}
          </Space>
        );
      },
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
      render: (value) => OVERLAP_LABELS[value] || value || '—',
    },
    {
      title: 'Gate mode',
      dataIndex: 'gate_mode',
      render: (value) => GATE_MODE_LABELS[value] || value || '—',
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
              { key: 'edit', icon: <EditOutlined />, label: 'Edit' },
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

  const rows = useMemo(() => {
    const query = normalizeSearch(searchText);
    return (schedules || []).filter((row) => {
      if (statusFilter && row.status !== statusFilter) {
        return false;
      }
      if (projectFilter && row.project_id !== projectFilter) {
        return false;
      }
      if (!query) {
        return true;
      }
      const haystack = [
        projectById.get(row.project_id)?.name || '',
        row.flow_canonical_name,
        row.status,
        row.overlap_strategy,
        row.gate_mode,
        ...(Array.isArray(row.repository_aliases) ? row.repository_aliases : []),
        row.cron_expr,
        row.last_run_status,
      ].join(' ').toLowerCase();
      return haystack.includes(query);
    });
  }, [projectById, projectFilter, schedules, searchText, statusFilter]);

  const stats = useMemo(() => {
    const byStatus = rows.reduce((acc, row) => {
      const key = row.status || 'unknown';
      acc[key] = (acc[key] || 0) + 1;
      return acc;
    }, {});
    return {
      total: rows.length,
      active: byStatus.active || 0,
      paused: byStatus.paused || 0,
      failedLastRun: rows.filter((row) => String(row.last_run_status || '').includes('fail')).length,
      queuePending: rows.filter((row) => Boolean(row.queue_one_pending)).length,
    };
  }, [rows]);

  const handleRepositoryAliasesChange = (aliases) => {
    const nextAliases = Array.isArray(aliases) ? aliases : (aliases ? [aliases] : []);
    form.setFieldValue('repository_aliases', nextAliases);
    if (!nextAliases.includes(form.getFieldValue('flow_repository_alias'))) {
      form.setFieldValue('flow_repository_alias', nextAliases[0]);
    }
    setRepositoryAliasMapping(buildRepositoryAliasMapping({
      flowAliases: extractFlowRepositoryAliases(flowDetails),
      selectedAliases: nextAliases,
    }) || {});
  };

  const handleFlowAliasMappingChange = (projectAlias, flowAlias) => {
    setRepositoryAliasMapping((current) => {
      const currentEntries = Object.entries(current || {});
      const existingFlowAliasForProject = currentEntries
        .find(([, existingProjectAlias]) => existingProjectAlias === projectAlias)?.[0];
      const next = Object.fromEntries(Object.entries(current || {})
        .filter(([existingFlowAlias, existingProjectAlias]) => (
          existingFlowAlias !== flowAlias && existingProjectAlias !== projectAlias
        )));
      if (flowAlias) {
        next[flowAlias] = projectAlias;
      } else if (existingFlowAliasForProject) {
        next[existingFlowAliasForProject] = '';
      }
      return next;
    });
  };

  return (
    <div className="cards-page schedule-page requests-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls requests-header">
          <Space wrap>
            <Input
              allowClear
              value={searchText}
              onChange={(event) => setSearchText(event.target.value)}
              placeholder="Search project, flow, cron, status"
              prefix={<SearchOutlined />}
              style={{ width: 280 }}
            />
            <Select
              allowClear
              style={{ width: 220 }}
              value={projectFilter}
              onChange={(value) => setProjectFilter(value || null)}
              options={projectOptions}
              placeholder="Filter by project"
              optionLabelProp="label"
              optionFilterProp="label"
              showSearch
            />
            <Select
              allowClear
              style={{ width: 180 }}
              value={statusFilter}
              onChange={(value) => setStatusFilter(value || null)}
              options={SCHEDULE_STATUS_OPTIONS}
              placeholder="Filter by status"
              optionLabelProp="label"
              optionFilterProp="label"
            />
            <Button icon={<ReloadOutlined />} onClick={loadData} loading={loading}>
              Refresh
            </Button>
            <Button
              type="primary"
              icon={<PlusOutlined />}
              onClick={openCreateDialog}
            >
              New schedule
            </Button>
          </Space>
        </div>
      </HeaderActionsPortal>

      <div className="requests-summary-grid">
        <Card className="requests-summary-card" hoverable size="small">
          <div className="card-label">Total</div>
          <div className="requests-summary-value">{stats.total}</div>
        </Card>
        <Card className="requests-summary-card requests-summary-card-success" hoverable size="small">
          <div className="card-label">Active</div>
          <div className="requests-summary-value">{stats.active}</div>
        </Card>
        <Card className="requests-summary-card requests-summary-card-pending" hoverable size="small">
          <div className="card-label">Paused</div>
          <div className="requests-summary-value">{stats.paused}</div>
        </Card>
        <Card className="requests-summary-card requests-summary-card-failed" hoverable size="small">
          <div className="card-label">Failed Last Run</div>
          <div className="requests-summary-value">{stats.failedLastRun}</div>
        </Card>
        <Card className="requests-summary-card requests-summary-card-progress" hoverable size="small">
          <div className="card-label">Queue Pending</div>
          <div className="requests-summary-value">{stats.queuePending}</div>
        </Card>
      </div>

      <Card className="requests-table-card">
        <Table
          rowKey="id"
          loading={loading}
          dataSource={rows}
          columns={columns}
          className="schedule-table"
          pagination={{ pageSize: 20, showSizeChanger: false }}
          rowClassName={(row) => `requests-row requests-row-${toRequestRowStatus(row.status)}`}
        />
      </Card>

      <Modal
        title={editingSchedule ? 'Edit schedule' : 'Create schedule'}
        open={createOpen}
        onCancel={() => {
          setCreateOpen(false);
          setEditingSchedule(null);
          setSelectedFlowId(null);
          setRequiredEnvVars([]);
          setBranchOverridesOpen(false);
          setRepositoryMappingOpen(false);
          form.resetFields();
        }}
        onOk={submitSchedule}
        confirmLoading={submitting}
        width={760}
        okText={editingSchedule ? 'Save' : 'Create'}
      >
        <Form form={form} layout="vertical">
          <div className="schedule-form-grid">
            <Form.Item
              name="project_id"
              label="Project"
              className="schedule-project-item"
              rules={[{ required: true, message: 'Select project' }]}
            >
              <Select
                options={projects.map((project) => ({ value: project.id, label: project.name }))}
                onChange={(value) => setSelectedProjectId(value)}
              />
            </Form.Item>

            <div className="schedule-repositories-overrides">
              <div className="schedule-repositories-row">
                {selectedProjectRepositoryOptions.length > 0 && (
                  selectedProjectRepositories.length > 1 ? (
                    <Form.Item
                      name="repository_aliases"
                      label="Repositories to be used for this schedule"
                      rules={[{ required: true, message: 'Select repositories' }]}
                    >
                      <Select
                        mode="multiple"
                        options={selectedProjectRepositoryOptions}
                        optionLabelProp="tagLabel"
                        placeholder="Select repository aliases"
                        onChange={handleRepositoryAliasesChange}
                      />
                    </Form.Item>
                  ) : (
                    <Form.Item
                      name="repository_aliases"
                      label="Repositories to be used for this schedule"
                      rules={[{ required: true, message: 'Select repository' }]}
                      getValueProps={(value) => ({
                        value: Array.isArray(value) ? value[0] : undefined,
                      })}
                      getValueFromEvent={(value) => (value ? [value] : [])}
                    >
                      <Select
                        options={selectedProjectRepositoryOptions}
                        optionLabelProp="tagLabel"
                        placeholder="Select repository alias"
                        onChange={(value) => handleRepositoryAliasesChange(value)}
                      />
                    </Form.Item>
                  )
                )}
                {selectedScheduleRepositories.length > 0 && (
                  <Button
                    type="text"
                    className="run-launch-branch-overrides-trigger"
                    aria-expanded={branchOverridesOpen}
                    onClick={() => setBranchOverridesOpen((value) => !value)}
                  >
                    Branch overrides
                  </Button>
                )}
              </div>

              {selectedScheduleRepositories.length > 0 && branchOverridesOpen && (
                <div className="run-launch-branch-overrides-fields">
                  {selectedScheduleRepositories.map((repository) => (
                    <Form.Item
                      key={repository.alias}
                      label={`Checkout branch override for repo '${repository.alias}'`}
                      name={['repository_branch_overrides', repository.alias]}
                      className="run-launch-repository-branch-override"
                    >
                      <Input placeholder={repository.default_branch || 'main'} />
                    </Form.Item>
                  ))}
                </div>
              )}
            </div>

            {!showProjectArtifactsRepositorySelect && !selectedFlowIsMultirepository && (
              <Form.Item name="flow_repository_alias" hidden>
                <Input />
              </Form.Item>
            )}

            {selectedProjectIsMultirepository ? (
              <Form.Item name="target_branch" hidden>
                <Input />
              </Form.Item>
            ) : (
              <Form.Item
                name="target_branch"
                label="Target branch"
                rules={[{ required: true, message: 'Specify target branch' }]}
              >
                <Input />
              </Form.Item>
            )}

            <div className="schedule-flow-select-row">
              <Form.Item
                name="flow_id"
                label="Flow"
                rules={[{ required: true, message: 'Select flow' }]}
              >
                <Select
                  options={flowOptions}
                  showSearch
                  optionFilterProp="label"
                  filterOption={(input, option) => {
                    const query = input.toLowerCase();
                    const searchableText = `${option?.canonicalName || ''} ${option?.label || ''}`;
                    return searchableText.toLowerCase().includes(query);
                  }}
                  onChange={(value) => setSelectedFlowId(value)}
                />
              </Form.Item>

              {showProjectArtifactsRepositorySelect && (
                <Form.Item
                  name="flow_repository_alias"
                  label="Repository to store project scoped artifacts"
                  rules={[{ required: true, message: 'Select repository for project artifacts' }]}
                >
                  <Select
                    options={selectedProjectAliasOptionsForArtifacts}
                    placeholder="Select repository alias"
                  />
                </Form.Item>
              )}

              {selectedProjectIsMultirepository && selectedFlowId && selectedFlowIsMultirepository && (
                <Button
                  type="text"
                  className="run-launch-branch-overrides-trigger"
                  aria-expanded={repositoryMappingOpen}
                  onClick={() => setRepositoryMappingOpen((value) => !value)}
                >
                  Map aliases
                </Button>
              )}
            </div>

            {repositoryMappingOpen && selectedProjectAliasOptionsForMapping.length > 0 && (
              <div className="run-launch-alias-mapping-fields">
                {selectedProjectAliasOptionsForMapping.map((projectAliasOption) => (
                  <div key={projectAliasOption.value} className="run-launch-alias-mapping-row">
                    <div className="run-launch-alias-mapping-cell">
                      <span className="run-launch-repository-label">project alias</span>
                      <Select
                        value={projectAliasOption.value}
                        options={selectedProjectAliasOptionsForMapping}
                        disabled
                      />
                    </div>
                    <div className="run-launch-alias-mapping-cell">
                      <span className="run-launch-repository-label">flow alias</span>
                      <Select
                        allowClear
                        value={flowAliasByProjectAlias[projectAliasOption.value] || undefined}
                        options={flowAliasOptionsForMapping}
                        placeholder="—"
                        onChange={(value) => handleFlowAliasMappingChange(projectAliasOption.value, value)}
                      />
                    </div>
                  </div>
                ))}
              </div>
            )}

            <Form.Item
              name="publish_mode"
              label="Publish mode"
              rules={[{ required: true, message: 'Select publish mode' }]}
            >
              <Select
                options={publishModeSelectOptions}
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

            <Form.Item name="ai_session_mode" hidden initialValue="isolated_attempt_sessions">
              <Input />
            </Form.Item>

            <Form.Item name="work_branch" label="Work branch">
              <Input placeholder="run/<runId> default" />
            </Form.Item>

            {publishModeValue === 'pr' && (
              <Form.Item name="pr_commit_strategy" label="PR commit strategy" initialValue="squash">
                <Select options={[{ value: 'squash', label: 'squash' }]} />
              </Form.Item>
            )}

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
                  { value: 'skip', label: OVERLAP_LABELS.skip },
                  { value: 'queue_one', label: OVERLAP_LABELS.queue_one },
                  { value: 'start_anyway', label: OVERLAP_LABELS.start_anyway },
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

          {requiredEnvVars.length > 0 && (
            <Card
              size="small"
              title="Environment"
              loading={flowDetailsLoading}
              style={{ marginTop: 8 }}
            >
              {requiredEnvVars.map((key) => (
                <Form.Item
                  key={key}
                  label={`env.${key}`}
                  name={['env', key]}
                  rules={[{ required: true, whitespace: true, message: `Enter value for env.${key}` }]}
                >
                  <Input />
                </Form.Item>
              ))}
            </Card>
          )}
        </Form>
      </Modal>
    </div>
  );
}
