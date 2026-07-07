import { useEffect, useMemo, useState } from 'react';
import { Button, Card, Col, Form, Input, Row, Select, Tag } from 'antd';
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

function normalizeAgent(value) {
  const normalized = String(value || '').trim().toLowerCase();
  return normalized || null;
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
        nodes: rawNodes,
      },
      rawNodes,
    };
  } catch (_) {
    return { snapshot: null, rawNodes: [] };
  }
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
  const [publishModeOptions, setPublishModeOptions] = useState([{ value: 'branch', label: 'Branch' }]);
  const [outboundHooks, setOutboundHooks] = useState([]);
  const [launching, setLaunching] = useState(false);
  const projectIdValue = Form.useWatch('project_id', form);
  const targetBranchValue = Form.useWatch('target_branch', form);
  const featureRequestValue = Form.useWatch('feature_request', form);
  const publishModeValue = Form.useWatch('publish_mode', form);
  const aiSessionModeValue = Form.useWatch('ai_session_mode', form);

  useEffect(() => {
    const loadData = async () => {
      try {
        const [projectData, flowData, publishModesData, runtimeSettingsData, outboundHooksData] = await Promise.all([
          apiRequest('/projects'),
          apiRequest('/flows'),
          apiRequest('/settings/publish-modes?context=run_launch'),
          apiRequest('/settings/runtime').catch(() => null),
          apiRequest('/webhooks/outbound').catch(() => []),
        ]);
        setOutboundHooks(Array.isArray(outboundHooksData) ? outboundHooksData : []);
        const availableModes = Array.isArray(publishModesData?.options)
          ? publishModesData.options.filter((item) => item?.value && item?.label)
          : [];
        setPublishModeOptions(availableModes.length > 0 ? availableModes : [{ value: 'branch', label: 'Branch' }]);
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
        form.setFieldsValue({
          project_id: initialProjectId || undefined,
          target_branch: initialProject?.default_branch || 'main',
          ai_session_mode: 'isolated_attempt_sessions',
          gate_mode: 'require_all_gates',
          publish_mode: 'branch',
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
      form.setFieldValue('target_branch', project.default_branch || 'main');
    }
  }, [selectedProjectId, projects, form]);

  useEffect(() => {
    const availableValues = new Set((publishModeOptions || []).map((item) => item.value));
    if (publishModeValue && !availableValues.has(publishModeValue)) {
      form.setFieldValue('publish_mode', publishModeOptions?.[0]?.value || 'branch');
      form.setFieldValue('pr_commit_strategy', undefined);
    }
  }, [form, publishModeOptions, publishModeValue]);

  const projectOptions = useMemo(
    () => projects.map((project) => ({ value: project.id, label: project.name })),
    [projects]
  );

  const flowOptions = useMemo(
    () => flows.map((flow) => ({
      value: flow.flow_id,
      label: flow.canonical_name || flow.flow_id,
      canonicalName: flow.canonical_name || '',
    })),
    [flows]
  );

  useEffect(() => {
    if (!selectedFlowId) {
      setLaunchConfig({ loading: false, flow: null, rules: [], skills: [], subagents: [], flowSnapshot: null });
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
        setRequiredEnvVars(keys);
        form.setFieldValue('env', {});
        setLaunchConfig({
          loading: false,
          flow: flowDetails,
          rules: flowDetails.rule_refs || [],
          skills,
          subagents,
          flowSnapshot: snapshot,
        });
      } catch (err) {
        message.errorFrom(err, 'Failed to load launch configuration');
        setRequiredEnvVars([]);
        form.setFieldValue('env', {});
        setLaunchConfig({ loading: false, flow: null, rules: [], skills: [], subagents: [], flowSnapshot: null });
      }
    };
    loadLaunchConfig();
  }, [form, selectedFlowId, flows]);

  const handleLaunch = async () => {
    try {
      const values = await form.validateFields();
      if (!selectedFlowCanonical) {
        message.error('Select a flow to launch');
        return;
      }
      setLaunching(true);
      const idempotencyKey = uuidv4();
      const response = await apiRequest('/runs', {
        method: 'POST',
        headers: { 'Idempotency-Key': idempotencyKey },
        body: JSON.stringify({
          project_id: values.project_id,
          target_branch: values.target_branch,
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
        }),
      });
      writeLastRunId(response.run_id);
      message.success(`Flow started: ${response.run_id}`);
      navigate(`/run-console?runId=${response.run_id}`);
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

  const canLaunch = Boolean(
    projectIdValue
    && selectedFlowId
    && targetBranchValue?.trim()
    && featureRequestValue?.trim()
    && aiSessionModeValue
    && publishModeValue
  );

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
              <Form layout="vertical" form={form}>
                <div className="run-launch-section">
                  <div className="run-launch-section-title">Launch Parameters</div>
                  <Row gutter={12}>
                    <Col xs={24} md={12}>
                      <Form.Item
                        label="Project"
                        name="project_id"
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
                    </Col>
                    <Col xs={24} md={12}>
                      <Form.Item
                        label="Target branch"
                        name="target_branch"
                        rules={[{ required: true, message: 'Specify target branch' }]}
                      >
                        <Input />
                      </Form.Item>
                    </Col>
                  </Row>
                  <Form.Item
                    label="Flow"
                    name="flow_id"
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
                  <Form.Item
                    label="Feature request"
                    name="feature_request"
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
                  <Row gutter={12}>
                    <Col xs={24} md={12}>
                      <Form.Item
                        className="run-launch-publish-mode-item"
                        label="Publish mode"
                        name="publish_mode"
                        rules={[{ required: true, message: 'Select publish mode' }]}
                        initialValue="branch"
                      >
                        <Select
                          options={publishModeOptions}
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
                  <Row gutter={12}>
                    <Col xs={24} md={12}>
                      <Form.Item
                        label="Work branch"
                        name="work_branch"
                      >
                        <Input placeholder="run/&lt;runId&gt; (default)" />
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
                </div>

                <div className="run-launch-section run-launch-section-params">
                  <div className="run-launch-section-title">Flow Parameters</div>
                  <div className="run-launch-meta">
                    <div className="run-launch-param-section">
                      <div className="run-launch-param-header">
                        <div>Rules</div>
                        <Tag>{(launchConfig?.rules || []).length}</Tag>
                      </div>
                      <div className="mono flow-preview-list">
                        {(launchConfig?.rules || []).length > 0
                          ? launchConfig.rules.map((rule) => `> ${rule}`).join('\n')
                          : '—'}
                      </div>
                    </div>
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
