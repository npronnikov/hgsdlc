import { useEffect, useMemo, useState } from 'react';
import { Alert, Button, Card, Col, Form, Input, Modal, Row, Select, Tag } from 'antd';
import { message } from '../ui/notifications.js';
import { PlayCircleOutlined } from '@ant-design/icons';
import { useNavigate, useSearchParams } from 'react-router-dom';
import HeaderActionsPortal from '../components/HeaderActionsPortal.jsx';
import { apiRequest } from '../api/request.js';
import LiveGraph from '../components/run/LiveGraph.jsx';
import 'reactflow/dist/style.css';
import { parse as parseYaml } from 'yaml';
import { v4 as uuidv4 } from 'uuid';
import { buildEnvObject, collectRequiredEnvVarsFromNodes } from '../utils/envVariables.js';
import { writeLastRunId } from '../utils/lastRunStorage.js';
import {
  getFirstEnabledPublishMode,
  toPublishModeSelectOptions,
  usePublishModes,
} from '../hooks/usePublishModes.js';
import {
  buildRepositoryLaunchPayload,
  isMultirepositoryFlow,
  projectRepositories,
  repositoryAliasOptions,
  repositoryAliases,
} from '../utils/repositoryLaunch.js';
import {
  buildRepositoryAliasMapping,
  buildRepositoryMappingState,
  extractFlowRepositoryAliases,
} from '../utils/flowRepositoryAliases.js';

function normalizeAgent(value) {
  const normalized = String(value || '').trim().toLowerCase();
  return normalized || null;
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

function parseFlowSnapshot(flowYaml) {
  if (!flowYaml) {
    return { snapshot: null, rawNodes: [] };
  }
  try {
    const parsed = parseYaml(flowYaml);
    const rawNodes = Array.isArray(parsed?.nodes) ? parsed.nodes : [];
    if (rawNodes.length === 0) {
      return { snapshot: null, rawNodes: [] };
    }
    return {
      snapshot: {
        start_node_id: parsed?.start_node_id || parsed?.startNodeId || '',
        multirepository: Boolean(parsed?.multirepository),
        nodes: rawNodes,
      },
      rawNodes,
    };
  } catch (_) {
    return { snapshot: null, rawNodes: [] };
  }
}

function buildDefaultRepositoryAliasMapping(flowAliases, selectedAliases) {
  return buildRepositoryAliasMapping({ flowAliases, selectedAliases }) || {};
}

function mergeRepositoryAliasMappingForSelection({ flowAliases, selectedAliases, mapping }) {
  const selectedAliasSet = new Set((Array.isArray(selectedAliases) ? selectedAliases : [])
    .map((alias) => String(alias || '').trim())
    .filter(Boolean));
  const flowAliasSet = new Set((Array.isArray(flowAliases) ? flowAliases : [])
    .map((alias) => String(alias || '').trim())
    .filter(Boolean));
  const next = Object.fromEntries(Object.entries(mapping || {})
    .map(([flowAlias, projectAlias]) => [String(flowAlias || '').trim(), String(projectAlias ?? '').trim()])
    .filter(([flowAlias, projectAlias]) => flowAlias && flowAliasSet.has(flowAlias) && (!projectAlias || selectedAliasSet.has(projectAlias))));
  for (const [flowAlias, projectAlias] of Object.entries(
    buildDefaultRepositoryAliasMapping(flowAliases, selectedAliases)
  )) {
    if (!Object.prototype.hasOwnProperty.call(next, flowAlias)) {
      next[flowAlias] = projectAlias;
    }
  }
  return next;
}

function defaultRepositoryAliasesForFlow(project) {
  const aliases = repositoryAliases(project);
  if (aliases.length === 0) {
    return [];
  }
  return aliases;
}

function formatMcpWarning(warning) {
  const node = warning?.node_id ? `node ${warning.node_id}` : 'flow';
  const ref = warning?.mcp_ref ? `, ref ${warning.mcp_ref}` : '';
  const code = warning?.code || 'MCP_WARNING';
  const text = warning?.message && warning.message !== code ? `${code}: ${warning.message}` : code;
  return `${node}${ref}: ${text}`;
}

function normalizeMcpRef(value) {
  return String(value || '').trim().toLowerCase();
}

function collectMcpRefsFromNodes(rawNodes) {
  const result = [];
  for (const node of Array.isArray(rawNodes) ? rawNodes : []) {
    const kind = String(node?.type || node?.node_kind || node?.nodeKind || '').trim().toLowerCase().replace('-', '_');
    if (kind !== 'ai') continue;
    const refs = Array.isArray(node?.mcp_refs) ? node.mcp_refs : (Array.isArray(node?.mcpRefs) ? node.mcpRefs : []);
    for (const ref of refs) {
      const normalized = normalizeMcpRef(ref);
      if (normalized) {
        result.push({ nodeId: node?.id || 'unknown', ref: normalized });
      }
    }
  }
  return result;
}

function buildMcpPreflightWarnings(rawNodes, mcpServers) {
  const enabled = new Set();
  const disabled = new Set();
  for (const server of Array.isArray(mcpServers) ? mcpServers : []) {
    const name = normalizeMcpRef(server?.canonical_name || server?.canonicalName || server?.canonical);
    if (!name) continue;
    if (server?.enabled === false) {
      disabled.add(name);
    } else {
      enabled.add(name);
    }
  }
  return collectMcpRefsFromNodes(rawNodes)
    .filter(({ ref }) => !enabled.has(ref))
    .map(({ nodeId, ref }) => {
      const code = disabled.has(ref) ? 'MCP_REF_DISABLED' : 'MCP_REF_NOT_FOUND';
      return {
        node_id: nodeId,
        mcp_ref: ref,
        code,
        message: code === 'MCP_REF_DISABLED'
          ? `MCP ref '${ref}' is disabled in system settings`
          : `MCP ref '${ref}' is not configured in system settings`,
      };
    });
}

export default function RunLaunch() {
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const [form] = Form.useForm();
  const [projects, setProjects] = useState([]);
  const [flows, setFlows] = useState([]);
  const [selectedProjectId, setSelectedProjectId] = useState(null);
  const [selectedFlowId, setSelectedFlowId] = useState(null);
  const [selectedFlowCanonical, setSelectedFlowCanonical] = useState(null);
  const [launchConfig, setLaunchConfig] = useState(null);
  const [requiredEnvVars, setRequiredEnvVars] = useState([]);
  const [outboundHooks, setOutboundHooks] = useState([]);
  const [launching, setLaunching] = useState(false);
  const [branchOverridesOpen, setBranchOverridesOpen] = useState(false);
  const [repositoryMappingOpen, setRepositoryMappingOpen] = useState(false);
  const [repositoryAliasMapping, setRepositoryAliasMapping] = useState({});
  const [mcpServers, setMcpServers] = useState([]);
  const projectIdValue = Form.useWatch('project_id', form);
  const featureRequestValue = Form.useWatch('feature_request', form);
  const publishModeValue = Form.useWatch('publish_mode', form);
  const aiSessionModeValue = Form.useWatch('ai_session_mode', form);
  const selectedRepositoryAliasesValue = Form.useWatch('repository_aliases', form);
  const flowRepositoryAliasValue = Form.useWatch('flow_repository_alias', form);
  const repositoryBranchOverridesValue = Form.useWatch('repository_branch_overrides', form);
  const publishModeOptions = usePublishModes('run_launch', projectIdValue);
  const publishModeSelectOptions = useMemo(
    () => toPublishModeSelectOptions(publishModeOptions),
    [publishModeOptions]
  );

  useEffect(() => {
    const loadData = async () => {
      try {
        const [projectData, flowData, runtimeSettingsData, outboundHooksData, mcpServersData] = await Promise.all([
          apiRequest('/projects'),
          apiRequest('/flows'),
          apiRequest('/settings/runtime').catch(() => null),
          apiRequest('/webhooks/outbound').catch(() => []),
          apiRequest('/settings/mcp-servers').catch(() => []),
        ]);
        setMcpServers(Array.isArray(mcpServersData) ? mcpServersData : []);
        setOutboundHooks(Array.isArray(outboundHooksData) ? outboundHooksData : []);
        const activeProjects = (projectData || []).filter(
          (project) => (project?.status || '').toLowerCase() === 'active'
        );
        setProjects(activeProjects);
        const runtimeCodingAgent = normalizeAgent(runtimeSettingsData?.coding_agent);
        const publishedFlows = (flowData || []).filter(
          (flow) => flow.status === 'published' && (!flow.lifecycle_status || flow.lifecycle_status === 'active')
        );
        const compatibleFlows = runtimeCodingAgent
          ? publishedFlows.filter((flow) => normalizeAgent(flow?.coding_agent) === runtimeCodingAgent)
          : publishedFlows;
        setFlows(compatibleFlows);

        const paramProjectId = searchParams.get('projectId');
        const paramProjectIsActive = activeProjects.some((project) => project.id === paramProjectId);
        const initialProjectId = paramProjectIsActive ? paramProjectId : activeProjects?.[0]?.id || null;
        setSelectedProjectId(initialProjectId);

        setSelectedFlowId(null);
        setSelectedFlowCanonical(null);

        const initialProject = activeProjects.find((project) => project.id === initialProjectId);
        const defaultAliases = defaultRepositoryAliasesForFlow(initialProject, null);
        form.setFieldsValue({
          project_id: initialProjectId || undefined,
          repository_aliases: defaultAliases,
          flow_repository_alias: defaultAliases[0],
          repository_branch_overrides: {},
          ai_session_mode: 'isolated_attempt_sessions',
          gate_mode: 'require_all_gates',
          pr_commit_strategy: 'squash',
        });
      } catch (err) {
        message.errorFrom(err, 'Failed to load launch data');
      }
    };
    loadData();
  }, [searchParams, form]);


  useEffect(() => {
    if (!selectedProjectId) {
      return;
    }
    const project = projects.find((item) => item.id === selectedProjectId);
    if (project) {
      form.setFieldValue('repository_aliases', defaultRepositoryAliasesForFlow(project, launchConfig?.flow));
      form.setFieldValue('flow_repository_alias', defaultRepositoryAliasesForFlow(project, launchConfig?.flow)[0]);
      form.setFieldValue('repository_branch_overrides', {});
    }
  }, [selectedProjectId, projects, form, launchConfig?.flow]);

  useEffect(() => {
    const selectedMode = (publishModeOptions || []).find((item) => item.value === publishModeValue);
    const nextPublishMode = getFirstEnabledPublishMode(publishModeOptions);
    if ((!publishModeValue || !selectedMode || selectedMode.enabled === false) && nextPublishMode) {
      form.setFieldValue('publish_mode', nextPublishMode);
      form.setFieldValue('pr_commit_strategy', undefined);
    }
  }, [form, publishModeOptions, publishModeValue]);

  const projectOptions = useMemo(
    () => projects.map((project) => ({ value: project.id, label: project.name })),
    [projects]
  );

  const flowOptions = useMemo(
    () => flows
      .map((flow) => ({
        value: flow.flow_id,
        label: flow.canonical_name || flow.flow_id,
        canonicalName: flow.canonical_name || '',
      })),
    [flows]
  );

  useEffect(() => {
    if (!selectedFlowId) {
      setLaunchConfig({ loading: false, flow: null, skills: [], subagents: [], flowSnapshot: null });
      setRequiredEnvVars([]);
      form.setFieldValue('env', {});
      return;
    }
    const flow = flows.find((item) => item.flow_id === selectedFlowId);
    if (flow?.canonical_name) {
      setSelectedFlowCanonical(flow.canonical_name);
    }
    const loadLaunchConfig = async () => {
      try {
        setLaunchConfig((prev) => ({ ...(prev || {}), loading: true }));
        const flowDetails = await apiRequest(`/flows/${selectedFlowId}`);
        const { snapshot, rawNodes } = parseFlowSnapshot(flowDetails.flow_yaml);
        const keys = collectRequiredEnvVarsFromNodes(rawNodes);
        const skills = Array.from(new Set(
          rawNodes.flatMap((node) => node.skill_refs || [])
        ));
        const subagents = Array.from(new Set(
          rawNodes.flatMap((node) => node.subagent_refs || [])
        ));
        const multirepository = isMultirepositoryFlow(flowDetails);
        const flowAliases = extractFlowRepositoryAliases(flowDetails);
        const project = projects.find((item) => item.id === projectIdValue);
        const selectedRepositoryAliases = defaultRepositoryAliasesForFlow(project, flowDetails);
        form.setFieldValue('repository_aliases', selectedRepositoryAliases);
        form.setFieldValue('flow_repository_alias', selectedRepositoryAliases[0]);
        setRepositoryAliasMapping(buildDefaultRepositoryAliasMapping(flowAliases, selectedRepositoryAliases));
        setRepositoryMappingOpen(false);
        setRequiredEnvVars(keys);
        form.setFieldValue('env', {});
        setLaunchConfig({
          loading: false,
          flow: flowDetails,
          multirepository,
          skills,
          subagents,
          flowSnapshot: snapshot,
          rawNodes,
        });
      } catch (err) {
        message.errorFrom(err, 'Failed to load launch configuration');
        setRequiredEnvVars([]);
        form.setFieldValue('env', {});
        setLaunchConfig({ loading: false, flow: null, skills: [], subagents: [], flowSnapshot: null });
      }
    };
    loadLaunchConfig();
  }, [form, selectedFlowId, flows, projects]);

  const mcpPreflightWarnings = useMemo(
    () => buildMcpPreflightWarnings(launchConfig?.rawNodes || [], mcpServers),
    [launchConfig?.rawNodes, mcpServers]
  );

  const createRun = async (values, aliasMapping) => {
    const idempotencyKey = uuidv4();
    const response = await apiRequest('/runs', {
      method: 'POST',
      headers: { 'Idempotency-Key': idempotencyKey },
      body: JSON.stringify({
        project_id: values.project_id,
        flow_canonical_name: selectedFlowCanonical,
        feature_request: values.feature_request,
        launch_source: 'run_console',
        ai_session_mode: values.ai_session_mode,
        gate_mode: values.gate_mode,
        publish_mode: values.publish_mode,
        work_branch: values.work_branch?.trim() || undefined,
        pr_commit_strategy: values.publish_mode === 'pr' ? (values.pr_commit_strategy || 'squash') : undefined,
        env: buildEnvObject(values.env || {}),
        outbound_hooks: (values.outbound_hooks || []).map((hookId) => ({ hook_id: hookId })),
        ...buildRepositoryLaunchPayload({
          flow: launchConfig?.flow,
          project: projects.find((item) => item.id === values.project_id),
          aliases: values.repository_aliases,
          repositoryAliasMapping: aliasMapping,
          flowRepositoryAlias: values.flow_repository_alias,
        }),
        ...buildRepositoryBranchOverrides(values),
      }),
    });
    writeLastRunId(response.run_id);
    const warnings = Array.isArray(response.warnings) ? response.warnings : [];
    if (warnings.length > 0) {
      Modal.warning({
        title: 'Run started with MCP warnings',
        content: (
          <div>
            <p style={{ marginTop: 0 }}>Run {response.run_id} was created, but some MCP refs were skipped.</p>
            <ul style={{ marginBottom: 0, paddingLeft: 18 }}>
              {warnings.map((warning, index) => (
                <li key={`${warning?.code || 'MCP_WARNING'}-${index}`} className="mono">
                  {formatMcpWarning(warning)}
                </li>
              ))}
            </ul>
          </div>
        ),
        okText: 'Open run',
        onOk: () => navigate(`/run-console?runId=${response.run_id}`),
      });
    } else {
      navigate(`/run-console?runId=${response.run_id}`);
    }
    message.success(`Flow started: ${response.run_id}`);
  };

  const prepareRepositoryMapping = (values) => {
    if (!launchConfig?.multirepository) {
      return {};
    }
    const flowAliases = extractFlowRepositoryAliases(launchConfig?.flow);
    const mappingState = buildRepositoryMappingState({
      flowAliases,
      selectedAliases: values.repository_aliases,
      mapping: repositoryAliasMapping,
    });
    if (mappingState.launchable) {
      return mappingState.effectiveMapping;
    }
    setRepositoryMappingOpen(true);
    message.error('Map flow aliases before launching run');
    return null;
  };

  const handleLaunch = async () => {
    try {
      const values = await form.validateFields();
      if (!selectedFlowCanonical) {
        message.error('Select a flow to launch');
        return;
      }
      const aliasMapping = prepareRepositoryMapping(values);
      if (aliasMapping === null) {
        return;
      }
      setLaunching(true);
      await createRun(values, aliasMapping);
    } catch (err) {
      if (err?.errorFields) {
        return;
      }
      message.errorFrom(err, 'Failed to start run');
    } finally {
      setLaunching(false);
    }
  };

  const prModeEnabled = useMemo(
    () => (publishModeOptions || []).some((item) => item.value === 'pr'),
    [publishModeOptions]
  );
  const selectedProject = useMemo(
    () => projects.find((item) => item.id === projectIdValue) || null,
    [projectIdValue, projects]
  );
  const selectedProjectMissingProvider = Boolean(selectedProject && !selectedProject.scm_provider_id);
  const selectedProjectIsMultirepo = projectRepositories(selectedProject).length > 1;
  const selectedFlowSummary = useMemo(
    () => flows.find((item) => item.flow_id === selectedFlowId) || null,
    [flows, selectedFlowId]
  );
  const selectedFlowIsMultirepository = Boolean(
    launchConfig?.flow ? launchConfig?.multirepository : selectedFlowSummary?.multirepository
  );
  const selectedFlowIsSingleRepository = Boolean(
    selectedFlowId && (launchConfig?.flow || selectedFlowSummary) && !selectedFlowIsMultirepository
  );
  const useMultipleRepositorySelection = selectedProjectIsMultirepo;
  const selectedFlowRequiresMultirepoProject = Boolean(
    selectedFlowIsMultirepository && selectedProject && !selectedProjectIsMultirepo
  );
  const selectedProjectRepositoryOptions = useMemo(
    () => repositoryAliasOptions(selectedProject).map((option) => {
      const repository = projectRepositories(selectedProject).find((item) => item.alias === option.value);
      const defaultBranch = repository?.default_branch || 'main';
      return {
        ...option,
        tagLabel: `repo:${option.label}->branch(${defaultBranch})`,
        label: (
          <div className="run-launch-repository-option">
            <span>
              <span className="run-launch-repository-label">alias</span>
              <span className="mono">{option.label}</span>
            </span>
            <span>
              <span className="run-launch-repository-label">branch</span>
              <span className="mono">{defaultBranch}</span>
            </span>
          </div>
        ),
      };
    }),
    [selectedProject]
  );
  const selectedRepositoryAliasList = useMemo(
    () => (Array.isArray(selectedRepositoryAliasesValue) ? selectedRepositoryAliasesValue : [])
      .map((alias) => String(alias || '').trim())
      .filter(Boolean),
    [selectedRepositoryAliasesValue]
  );
  const selectedProjectRepositories = useMemo(() => {
    const selectedAliasValues = Array.isArray(selectedRepositoryAliasesValue)
      ? selectedRepositoryAliasesValue
      : repositoryAliases(selectedProject);
    const selectedAliases = new Set(selectedAliasValues);
    return projectRepositories(selectedProject).filter((repository) => selectedAliases.has(repository.alias));
  }, [selectedProject, selectedRepositoryAliasesValue]);
  const repositoryMappingState = useMemo(() => {
    if (!launchConfig?.multirepository) {
      return null;
    }
    return buildRepositoryMappingState({
      flowAliases: extractFlowRepositoryAliases(launchConfig?.flow),
      selectedAliases: selectedRepositoryAliasesValue,
      mapping: repositoryAliasMapping,
    });
  }, [launchConfig?.flow, launchConfig?.multirepository, repositoryAliasMapping, selectedRepositoryAliasesValue]);
  const flowAliasByProjectAlias = useMemo(() => {
    const entries = Object.entries(repositoryMappingState?.effectiveMapping || {});
    return Object.fromEntries(entries.map(([flowAlias, projectAlias]) => [projectAlias, flowAlias]));
  }, [repositoryMappingState?.effectiveMapping]);
  const selectedFlowHasTooManyAliases = Boolean(
    launchConfig?.multirepository
    && !selectedFlowRequiresMultirepoProject
    && repositoryMappingState?.flowAliases?.length > selectedProjectRepositories.length
  );
  const selectedProjectAliasOptionsForMapping = useMemo(
    () => selectedProjectRepositories
      .map((repository) => ({ value: repository.alias, label: repository.alias })),
    [selectedProjectRepositories]
  );
  const selectedProjectAliasOptionsForArtifacts = useMemo(
    () => selectedProjectRepositories
      .map((repository) => ({ value: repository.alias, label: repository.alias })),
    [selectedProjectRepositories]
  );
  const flowAliasOptionsForMapping = useMemo(
    () => (repositoryMappingState?.flowAliases || [])
      .map((alias) => ({ value: alias, label: alias })),
    [repositoryMappingState?.flowAliases]
  );
  const repositoryBranchOverrides = repositoryBranchOverridesValue || {};
  const showProjectArtifactsRepositorySelect = selectedFlowIsSingleRepository
    && selectedRepositoryAliasList.length > 1;
  const showRepositoryAliasSummary = selectedProjectRepositories.length > 0
    && (
      selectedFlowHasTooManyAliases
      || selectedFlowRequiresMultirepoProject
      || selectedFlowIsMultirepository
    );
  const canLaunch = Boolean(
    projectIdValue
    && selectedFlowId
    && featureRequestValue?.trim()
    && aiSessionModeValue
    && publishModeValue
    && !selectedProjectMissingProvider
    && !selectedFlowRequiresMultirepoProject
    && !selectedFlowHasTooManyAliases
    && selectedRepositoryAliasList.length > 0
    && (!selectedFlowIsSingleRepository
      || selectedRepositoryAliasList.length <= 1
      || selectedRepositoryAliasList.includes(flowRepositoryAliasValue))
  );

  const handleLaunchShortcut = (event) => {
    if (event.key !== 'Enter' || (!event.metaKey && !event.ctrlKey)) {
      return;
    }
    event.preventDefault();
    if (!canLaunch || launching) {
      return;
    }
    handleLaunch();
  };

  const handleRepositoryAliasesChange = (aliases) => {
    const flowAliases = extractFlowRepositoryAliases(launchConfig?.flow);
    setRepositoryAliasMapping((current) => mergeRepositoryAliasMappingForSelection({
      flowAliases,
      selectedAliases: aliases,
      mapping: current,
    }));
    if (!Array.isArray(aliases) || aliases.length === 0) {
      form.setFieldValue('flow_repository_alias', undefined);
      return;
    }
    if (!aliases.includes(form.getFieldValue('flow_repository_alias'))) {
      form.setFieldValue('flow_repository_alias', aliases[0]);
    }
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
    <div className="run-launch-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Button
            type="primary"
            icon={<PlayCircleOutlined />}
            onClick={handleLaunch}
            loading={launching}
            disabled={!canLaunch}
          >
            Launch
          </Button>
        </div>
      </HeaderActionsPortal>
      <Row gutter={[16, 16]} className="run-launch-grid">
        <Col xs={24} lg={12} className="run-launch-left">
          <div className="run-launch-left-column">
            <Card className="run-launch-form-card">
              <Form layout="vertical" form={form} onKeyDown={handleLaunchShortcut}>
                <div className="run-launch-section">
                  <div className="run-launch-section-title">Launch Parameters</div>
                  <div className="run-launch-project-overrides">
                    <div className="run-launch-project-row">
                      <Form.Item
                        label="Project"
                        name="project_id"
                        className="run-launch-control-item run-launch-project-item"
                        rules={[{ required: true, message: 'Select project' }]}
                      >
                        <Select
                          options={projectOptions}
                          value={selectedProjectId || undefined}
                          onChange={(value) => {
                            setSelectedProjectId(value);
                            form.setFieldValue('project_id', value);
                          }}
                        />
                      </Form.Item>
                      {selectedProjectMissingProvider && (
                        <Alert
                          className="run-launch-repository-incompatible"
                          type="warning"
                          showIcon
                          message="Select SCM provider for this project before launching a run."
                        />
                      )}
                      {selectedProjectRepositories.length > 0 && (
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
                    {selectedProjectRepositories.length > 0 && branchOverridesOpen && (
                      <div className="run-launch-branch-overrides-fields">
                        {selectedProjectRepositories.map((repository) => (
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
                  {selectedProjectRepositoryOptions.length > 0 && (
                    useMultipleRepositorySelection ? (
                      <Form.Item
                        label="Repositories to be used for this launch"
                        name="repository_aliases"
                        className="run-launch-control-item"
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
                        label="Repositories to be used for this launch"
                        name="repository_aliases"
                        className="run-launch-control-item"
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
                        />
                      </Form.Item>
                    )
                  )}
                  {showRepositoryAliasSummary && (
                    <div className="run-launch-repository-block">
                      {selectedFlowHasTooManyAliases ? (
                        <div className="run-launch-repository-incompatible">
                          This flow is not suitable for the selected repositories.
                        </div>
                      ) : selectedFlowRequiresMultirepoProject ? (
                        <Alert
                          className="run-launch-repository-incompatible"
                          type="warning"
                          showIcon
                          message="Multirepository flows require a multirepository project."
                        />
                      ) : (
                        <div className="run-launch-repository-branches" aria-label="Selected repository branches">
                          {selectedProjectRepositories.map((repository) => {
                            const override = String(repositoryBranchOverrides?.[repository.alias] || '').trim();
                            const defaultBranch = repository.default_branch || 'main';
                            const effectiveBranch = override || defaultBranch;
                            const flowAlias = flowAliasByProjectAlias[repository.alias]
                              || (launchConfig?.multirepository ? 'context only' : '—');
                            return (
                              <div key={repository.alias} className="run-launch-repository-branch-row">
                                <div className="run-launch-repository-branch-cell">
                                  <span className="run-launch-repository-label">repo alias</span>
                                  <span className="mono run-launch-repository-value run-launch-repository-alias-value">{repository.alias}</span>
                                </div>
                                <div className="run-launch-repository-branch-cell">
                                  <span className="run-launch-repository-label">flow alias</span>
                                  <span className="mono run-launch-repository-value run-launch-repository-flow-alias-value">
                                    {flowAlias}
                                  </span>
                                </div>
                                <div className="run-launch-repository-branch-cell">
                                  <span className="run-launch-repository-label">branch</span>
                                  <span className="mono run-launch-repository-value run-launch-repository-branch-value">{effectiveBranch}</span>
                                </div>
                                {override && <Tag className="run-launch-repository-branch-tag">override</Tag>}
                              </div>
                            );
                          })}
                        </div>
                      )}
                    </div>
                  )}
                  <div className="run-launch-flow-select-row">
                    <Form.Item
                      label="Flow"
                      name="flow_id"
                      className="run-launch-control-item run-launch-flow-item"
                      rules={[{ required: true, message: 'Select flow' }]}
                    >
                      <Select
                        options={flowOptions}
                        value={selectedFlowId || undefined}
                        placeholder="Select a Flow to launch"
                        showSearch
                        optionFilterProp="label"
                        filterOption={(input, option) => {
                          const query = input.toLowerCase();
                          return (option?.canonicalName || '').toLowerCase().includes(query);
                        }}
                        onChange={(value) => {
                          setSelectedFlowId(value);
                          const flow = flows.find((item) => item.flow_id === value);
                          setSelectedFlowCanonical(flow?.canonical_name || null);
                          form.setFieldValue('flow_id', value);
                        }}
                      />
                    </Form.Item>
                    {showProjectArtifactsRepositorySelect && (
                      <Form.Item
                        label="Repository to store project scoped artifacts"
                        name="flow_repository_alias"
                        className="run-launch-control-item run-launch-flow-artifacts-item"
                        rules={[{ required: true, message: 'Select repository for project artifacts' }]}
                      >
                        <Select
                          options={selectedProjectAliasOptionsForArtifacts}
                          placeholder="Select repository alias"
                        />
                      </Form.Item>
                    )}
                    {selectedProjectIsMultirepo && selectedFlowId && selectedFlowIsMultirepository && (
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
                  {mcpPreflightWarnings.length > 0 && (
                    <Alert
                      className="run-launch-mcp-warning"
                      type="warning"
                      showIcon
                      message="MCP warnings"
                      description={(
                        <ul style={{ margin: 0, paddingLeft: 18 }}>
                          {mcpPreflightWarnings.map((warning, index) => (
                            <li key={`${warning.code}-${warning.node_id}-${warning.mcp_ref}-${index}`} className="mono">
                              {formatMcpWarning(warning)}
                            </li>
                          ))}
                        </ul>
                      )}
                    />
                  )}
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
                    label="Feature request"
                    name="feature_request"
                    className="run-launch-control-item"
                    rules={[{ required: true, message: 'Describe feature request' }]}
                  >
                    <Input.TextArea
                      rows={6}
                      placeholder="Describe the requested change"
                    />
                  </Form.Item>
                  {requiredEnvVars.length > 0 && (
                    <Card
                      size="small"
                      title="Environment variables"
                      style={{ marginBottom: 16 }}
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
                  <Form.Item name="ai_session_mode" hidden initialValue="isolated_attempt_sessions">
                    <Input />
                  </Form.Item>
                  {!showProjectArtifactsRepositorySelect && (
                    <Form.Item name="flow_repository_alias" hidden>
                      <Input />
                    </Form.Item>
                  )}
                  <Row gutter={12} className="run-launch-control-row">
                    <Col xs={24} md={12}>
                      <Form.Item
                        className="run-launch-publish-mode-item"
                        label="Publish mode"
                        name="publish_mode"
                        rules={[{ required: true, message: 'Select publish mode' }]}
                      >
                        <Select
                          options={publishModeSelectOptions}
                          onChange={(value) => {
                            if (value === 'pr' && !form.getFieldValue('pr_commit_strategy')) {
                              form.setFieldValue('pr_commit_strategy', 'squash');
                            }
                          }}
                        />
                      </Form.Item>
                    </Col>
                    <Col xs={24} md={12}>
                      <Form.Item
                        label="Gate mode"
                        name="gate_mode"
                        rules={[{ required: true, message: 'Select gate mode' }]}
                        initialValue="require_all_gates"
                      >
                        <Select
                          options={[
                            { value: 'skip_all_gates', label: 'Skip all gates' },
                            { value: 'require_all_gates', label: 'Require all gates' },
                            { value: 'require_po_gates_only', label: 'Require PO gates only' },
                          ]}
                        />
                      </Form.Item>
                    </Col>
                  </Row>
                  <Row gutter={12} className="run-launch-control-row run-launch-secondary-fields-row">
                    <Col xs={24} md={12}>
                      <Form.Item
                        label="Work branch for all selected repos"
                        name="work_branch"
                      >
                        <Input placeholder="run/&lt;runId&gt; (default)" />
                      </Form.Item>
                    </Col>
                    <Col xs={24} md={12}>
                      <Form.Item
                        label="Outbound hooks"
                        name="outbound_hooks"
                      >
                        <Select
                          mode="multiple"
                          allowClear
                          placeholder="Select hooks for this run"
                          options={outboundHooks.map((hook) => ({
                            value: hook.id,
                            label: `${hook.name} · ${hook.event}`,
                          }))}
                        />
                      </Form.Item>
                    </Col>
                  </Row>
                  {publishModeValue === 'direct_push' && (
                    <Form.Item className="run-launch-warning-item">
                      <Tag color="warning" className="run-launch-warning-tag">
                        Warning: If target branch changes before publish, run will fail with PUBLISH_FAILED.
                      </Tag>
                    </Form.Item>
                  )}
                  {prModeEnabled && publishModeValue === 'pr' && (
                    <Form.Item
                      label="PR commit strategy"
                      name="pr_commit_strategy"
                      initialValue="squash"
                      rules={[{ required: true, message: 'Select commit strategy' }]}
                    >
                      <Select
                        options={[
                          { value: 'squash', label: 'squash' },
                        ]}
                      />
                    </Form.Item>
                  )}
                </div>

                <div className="run-launch-section run-launch-section-params">
                  <div className="run-launch-section-title">Flow Parameters</div>
                  <div className="run-launch-meta">
                    <div className="run-launch-param-section">
                      <div className="run-launch-param-header">
                        <div>Expected skills</div>
                        <Tag>{(launchConfig?.skills || []).length}</Tag>
                      </div>
                      <div className="mono flow-preview-list">
                        {(launchConfig?.skills || []).length > 0
                          ? launchConfig.skills.map((skill) => `> ${skill}`).join('\n')
                          : '—'}
                      </div>
                    </div>
                    <div className="run-launch-param-section">
                      <div className="run-launch-param-header">
                        <div>Expected subagents</div>
                        <Tag>{(launchConfig?.subagents || []).length}</Tag>
                      </div>
                      <div className="mono flow-preview-list">
                        {(launchConfig?.subagents || []).length > 0
                          ? launchConfig.subagents.map((subagent) => `> ${subagent}`).join('\n')
                          : '—'}
                      </div>
                    </div>
                  </div>
                </div>
              </Form>
            </Card>
          </div>
        </Col>
        <Col xs={24} lg={12} className="run-launch-right">
          <Card className="run-launch-preview-card">
            <div className="flow-launch-dialog">
              {launchConfig?.loading && <div className="card-muted">Loading configuration...</div>}
              {!launchConfig?.loading && !selectedFlowId && (
                <div className="flow-preview-placeholder card-muted">Select a Flow to launch.</div>
              )}
              {!launchConfig?.loading && selectedFlowId && !launchConfig?.flow && (
                <div className="flow-preview-placeholder card-muted">No Flows available for launch.</div>
              )}
              {!launchConfig?.loading && selectedFlowId && launchConfig?.flow && !launchConfig?.flowSnapshot && (
                <div className="flow-preview-placeholder card-muted">Flow graph preview is unavailable.</div>
              )}
              {!launchConfig?.loading && launchConfig?.flowSnapshot && (
                <div className="flow-preview-canvas flow-canvas">
                  <LiveGraph
                    flowSnapshot={launchConfig.flowSnapshot}
                    nodeExecutions={[]}
                    activeNodeId={null}
                    isActive={false}
                    onNodeClick={null}
                  />
                </div>
              )}
            </div>
          </Card>
        </Col>
      </Row>
    </div>
  );
}
