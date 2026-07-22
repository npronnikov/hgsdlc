import { useEffect, useMemo, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useNodesState } from 'reactflow';
import { Modal } from 'antd';
import { message } from '../ui/notifications.js';
import { apiRequest } from '../api/request.js';
import { useAuth } from '../auth/AuthContext.jsx';
import { toRussianError } from '../utils/errorMessages.js';
import { formatStatusLabel } from '../components/StatusTag.jsx';
import { useThemeMode } from '../theme/ThemeContext.jsx';
import { getMonacoThemeName } from '../utils/monacoTheme.js';
import {
  DEFAULT_VERSION,
  parseMajorMinor,
  getLatestVersion,
  getMaxPublishedMajor,
  getMaxPublishedMinorForMajor,
  getDraftForMajor,
} from '../utils/flowVersionUtils.js';
import {
  buildEdges,
  parseFlowYaml,
  parseFlowYamlWithMeta,
  relayoutEditorNodes,
  DEFAULT_REWORK,
  DEFAULT_AI_ROUTING_TYPE,
} from '../utils/flowSerializer.js';
import { validateFlow } from '../utils/flowValidator.js';
import {
  buildHumanInputExecutionContextSyncContracts,
  isExecutionContextListEqual,
  isManagedArtifactListEqual,
  normalizeNodeKind,
} from '../utils/humanInputArtifacts.js';
import { NODE_KIND_META } from '../components/flow/FlowNode.jsx';
import { applyCatalogIdInput, applyCatalogScopeChange } from '../utils/catalogIdScope.js';
import { confirmOrganizationReplacement, hasPublishedOrganizationConflict } from '../utils/catalogPublishGuard.js';
import { v4 as uuidv4 } from 'uuid';

const LOCKED_DRAFT_PUBLICATION_STATUSES = new Set(['pending_approval', 'approved', 'publishing']);
const AI_DYNAMIC_RESERVED_HANDLERS = new Set(['on_success', 'on_failure', 'on_submit', 'on_approve', 'on_rework']);

function computeGraphStructureSignature(nodes) {
  const nodeSignature = nodes
    .map((node) => `${node.id}:${node.data?.nodeKind || node.data?.type || ''}`)
    .sort()
    .join('|');
  const edgeSignature = buildEdges(nodes)
    .map((edge) => `${edge.source}>${edge.target}:${edge.label || ''}`)
    .sort()
    .join('|');
  return `${nodeSignature}##${edgeSignature}`;
}

function syncHumanInputManagedOutputs(nodes) {
  const contractsByNode = buildHumanInputExecutionContextSyncContracts(nodes);
  let hasChanges = false;
  const nextNodes = nodes.map((node) => {
    const data = node.data || {};
    if (normalizeNodeKind(data) !== 'human_input') {
      return node;
    }
    const contract = contractsByNode.get(node.id) || {
      syncedExecutionContext: [],
      expectedArtifacts: [],
    };
    const expectedExecutionContext = contract.syncedExecutionContext || [];
    const expectedArtifacts = contract.expectedArtifacts || [];
    const currentExecutionContext = data.executionContext || [];
    const currentArtifacts = data.producedArtifacts || [];
    const executionContextMatches = isExecutionContextListEqual(currentExecutionContext, expectedExecutionContext);
    const outputsMatch = isManagedArtifactListEqual(currentArtifacts, expectedArtifacts);
    if (executionContextMatches && outputsMatch) {
      return node;
    }
    hasChanges = true;
    return {
      ...node,
      data: {
        ...data,
        executionContext: expectedExecutionContext,
        producedArtifacts: expectedArtifacts,
      },
    };
  });
  return hasChanges ? nextNodes : nodes;
}

const emptyFlow = {
  title: '',
  flowId: '',
  description: '',
  startNodeId: '',
  failureNodeId: '',
  codingAgent: '',
  canonicalName: '',
  teamCode: '',
  platformCode: 'FRONT',
  tags: [],
  flowKind: '',
  riskLevel: '',
  scope: 'team',
  forkedFrom: '',
  lifecycleStatus: 'active',
  publicationStatus: 'draft',
  failOnMissingDeclaredOutput: false,
  failOnMissingExpectedMutation: false,
  multirepository: false,
  responseSchema: '',
};

const toVersionOption = (item) => ({
  label: `v${item.version} · ${formatStatusLabel(item.status)}`,
  value: item.version,
  status: item.status,
  publicationStatus: item.publication_status,
  scope: item.scope || 'organization',
  flowId: item.flow_id,
  resourceVersion: item.resource_version,
});

export function useFlowEditor({ flowId, isCreateMode }) {
  const { user } = useAuth();
  const canManageCatalog = user?.roles?.includes('ADMIN') || user?.roles?.includes('FLOW_CONFIGURATOR');
  const { isDark } = useThemeMode();
  const navigate = useNavigate();
  const monacoTheme = getMonacoThemeName(isDark);

  const [flowMeta, setFlowMeta] = useState(emptyFlow);
  const [resourceVersion, setResourceVersion] = useState(0);
  const [flowVersion, setFlowVersion] = useState(isCreateMode ? '0.1' : '0.1');
  const [baseVersion, setBaseVersion] = useState('');
  const [currentStatus, setCurrentStatus] = useState(isCreateMode ? 'draft' : '');
  const [showYaml, setShowYaml] = useState(false);
  const [nodes, setNodes, onNodesChange] = useNodesState([]);
  const [selectedNodeId, setSelectedNodeId] = useState(null);
  const [versionOptions, setVersionOptions] = useState([]);
  const [skillsCatalog, setSkillsCatalog] = useState([]);
  const [subagentsCatalog, setSubagentsCatalog] = useState([]);
  const [mcpServersCatalog, setMcpServersCatalog] = useState([]);
  const [flowInstance, setFlowInstance] = useState(null);
  const flowWrapperRef = useRef(null);
  const [rawFlowYaml, setRawFlowYaml] = useState('');
  const [pendingConnection, setPendingConnection] = useState(null);
  const [routeOptions, setRouteOptions] = useState([]);
  const [routeChoice, setRouteChoice] = useState(null);
  const [nodeIdDraft, setNodeIdDraft] = useState('');
  const [contextMenu, setContextMenu] = useState(null);
  const [isEditing, setIsEditing] = useState(false);
  const [publishDialogOpen, setPublishDialogOpen] = useState(false);
  const [publishVariant, setPublishVariant] = useState('minor');
  const [graphDirection, setGraphDirection] = useState('TB');

  const latestPublishedVersion = getLatestVersion(versionOptions, 'published');
  const currentParsed = parseMajorMinor(flowVersion || baseVersion || latestPublishedVersion || DEFAULT_VERSION);
  const currentMajor = currentParsed.valid ? currentParsed.major : parseMajorMinor(DEFAULT_VERSION).major;
  const maxMinorForMajor = getMaxPublishedMinorForMajor(versionOptions, currentMajor);
  const nextDraftVersion = maxMinorForMajor !== null
    ? `${currentMajor}.${maxMinorForMajor + 1}`
    : (currentMajor === parseMajorMinor(DEFAULT_VERSION).major && !latestPublishedVersion
      ? DEFAULT_VERSION
      : `${currentMajor}.0`);
  const draftForMajor = getDraftForMajor(versionOptions, currentMajor);
  const publishVersion = draftForMajor ? draftForMajor.value : nextDraftVersion;
  const publishLabel = `Publish version -> ${publishVersion}`;
  const maxPublishedMajor = getMaxPublishedMajor(versionOptions);
  const releaseMajor = maxPublishedMajor === null ? 1 : maxPublishedMajor + 1;
  const releaseVersion = `${releaseMajor}.0`;
  const releaseLabel = `Breaking update (major) -> ${releaseVersion}`;
  const flowVersionLabel = currentStatus === 'draft' || isCreateMode
    ? 'draft'
    : (flowVersion || '0.0.0');

  const edges = useMemo(() => buildEdges(nodes), [nodes]);
  const nodeIdOptions = useMemo(
    () => nodes.map((node) => ({ value: node.id, label: node.id })),
    [nodes]
  );
  const selectedNode = nodes.find((node) => node.id === selectedNodeId);
  const selectedNodeKind = selectedNode?.data?.nodeKind || selectedNode?.data?.type || '';
  const showExecutionContextEditor = ['ai', 'human_approval', 'human_input'].includes(selectedNodeKind);
  const validationErrors = validateFlow(nodes, flowMeta, skillsCatalog, subagentsCatalog);
  const isReadOnly = !isEditing || !canManageCatalog;
  const canEditNodeId = currentStatus === 'draft' && isEditing;

  const filteredSkills = skillsCatalog.filter(
    (skill) => (!flowMeta.codingAgent || skill.codingAgent === flowMeta.codingAgent)
      && (skill.lifecycleStatus == null || skill.lifecycleStatus === 'active')
  );
  const skillOptions = filteredSkills.map((skill) => ({
    value: skill.canonical,
    label: `${skill.name} · ${skill.version}${skill.scope === 'team' ? ' (team)' : ''}`,
    disabled: skill.status !== 'published',
  }));
  const filteredSubagents = subagentsCatalog.filter(
    (subagent) => (!flowMeta.codingAgent || subagent.codingAgent === flowMeta.codingAgent)
      && (subagent.lifecycleStatus == null || subagent.lifecycleStatus === 'active')
  );
  const subagentOptions = filteredSubagents.map((subagent) => ({
    value: subagent.canonical,
    label: `${subagent.name} · ${subagent.version}${subagent.scope === 'team' ? ' (team)' : ''}`,
    disabled: subagent.status !== 'published',
  }));
  const mcpServerOptions = mcpServersCatalog
    .filter((server) => server.enabled)
    .map((server) => ({
      value: server.canonical,
      label: `${server.canonical} · ${server.transport}`,
    }));

  const publicationStatusValue = (flowMeta.publicationStatus || '').toLowerCase();
  const hasPublicationRequest = currentStatus === 'draft'
    && LOCKED_DRAFT_PUBLICATION_STATUSES.has(publicationStatusValue);
  const canEditCurrentDraft = canManageCatalog && currentStatus === 'draft' && !hasPublicationRequest;
  const canDeleteDraft = canManageCatalog
    && !isCreateMode
    && !!flowMeta.flowId
    && !!flowVersion
    && currentStatus === 'draft'
    && !hasPublicationRequest;

  const updateSelectedNode = (updates) => {
    if (!selectedNodeId) {
      return;
    }
    setNodes((prev) =>
      prev.map((node) =>
        node.id === selectedNodeId
          ? { ...node, data: { ...node.data, ...updates } }
          : node
      )
    );
  };

  const renameSelectedNodeId = (nextId) => {
    if (!selectedNodeId) {
      return;
    }
    const trimmed = nextId.trim();
    if (!trimmed) {
      return;
    }
    if (trimmed === selectedNodeId) {
      return;
    }
    const exists = nodes.some((node) => node.id === trimmed);
    if (exists) {
      message.error(`Node ID is already used: ${trimmed}`);
      return;
    }
    setNodes((prev) =>
      prev.map((node) => {
        if (node.id === selectedNodeId) {
          return { ...node, id: trimmed, data: { ...node.data, id: trimmed } };
        }
        const data = node.data || {};
        const nextData = { ...data };
        if (data.onSuccess === selectedNodeId) nextData.onSuccess = trimmed;
        if (data.onFailure === selectedNodeId) nextData.onFailure = trimmed;
        if (data.onSubmit === selectedNodeId) nextData.onSubmit = trimmed;
        if (data.onApprove === selectedNodeId) nextData.onApprove = trimmed;
        if (data.onRework?.transition === selectedNodeId) {
          nextData.onRework = { ...data.onRework, transition: trimmed };
        }
        if (Array.isArray(data.customHandlers) && data.customHandlers.length > 0) {
          nextData.customHandlers = data.customHandlers.map((handler) =>
            handler?.transition === selectedNodeId ? { ...handler, transition: trimmed } : handler);
        }
        return { ...node, data: nextData };
      })
    );
    if (flowMeta.startNodeId === selectedNodeId) {
      setFlowMeta((prev) => ({ ...prev, startNodeId: trimmed }));
    }
    if (flowMeta.failureNodeId === selectedNodeId) {
      setFlowMeta((prev) => ({ ...prev, failureNodeId: trimmed }));
    }
    setSelectedNodeId(trimmed);
  };

  const updateSelectedNodeList = (key, index, updates) => {
    if (!selectedNode) {
      return;
    }
    const current = selectedNode.data[key] || [];
    const next = current.map((item, idx) => (idx === index ? { ...item, ...updates } : item));
    updateSelectedNode({ [key]: next });
  };

  const addSelectedNodeListItem = (key, item) => {
    if (!selectedNode) {
      return;
    }
    const current = selectedNode.data[key] || [];
    updateSelectedNode({ [key]: [...current, item] });
  };

  const removeSelectedNodeListItem = (key, index) => {
    if (!selectedNode) {
      return;
    }
    const current = selectedNode.data[key] || [];
    updateSelectedNode({ [key]: current.filter((_, idx) => idx !== index) });
  };

  const updateFlowMeta = (updates) => {
    setFlowMeta((prev) => ({ ...prev, ...updates }));
  };

  const handleFlowIdChange = (value) => {
    updateFlowMeta({ flowId: applyCatalogIdInput(value, flowMeta.scope) });
  };

  const handleScopeChange = (value) => {
    setFlowMeta((prev) => {
      const next = applyCatalogScopeChange(value, prev.flowId);
      return { ...prev, scope: next.scope, flowId: next.id };
    });
  };

  const removeNodeById = (nodeId) => {
    if (isReadOnly) {
      return;
    }
    setNodes((prev) =>
      prev
        .filter((node) => node.id !== nodeId)
        .map((node) => {
          const data = node.data || {};
          const nextData = { ...data };
          if (data.onSuccess === nodeId) {
            nextData.onSuccess = '';
            nextData.onSuccessMaxLoopCount = null;
          }
          if (data.onFailure === nodeId) nextData.onFailure = '';
          if (data.onSubmit === nodeId) nextData.onSubmit = '';
          if (data.onApprove === nodeId) nextData.onApprove = '';
          if (data.onRework?.transition === nodeId) {
            nextData.onRework = { ...data.onRework, transition: '' };
          }
          if (Array.isArray(data.customHandlers) && data.customHandlers.length > 0) {
            nextData.customHandlers = data.customHandlers.map((handler) =>
              handler?.transition === nodeId ? { ...handler, transition: '' } : handler);
          }
          return { ...node, data: nextData };
        })
    );
    if (flowMeta.startNodeId === nodeId) {
      updateFlowMeta({ startNodeId: '' });
    }
    if (flowMeta.failureNodeId === nodeId) {
      updateFlowMeta({ failureNodeId: '' });
    }
    if (selectedNodeId === nodeId) {
      setSelectedNodeId(null);
    }
  };

  const getRouteOptions = (node) => {
    const data = node?.data || {};
    const kind = data.nodeKind || data.type;
    if (kind === 'ai') {
      const routingType = data.routingType || DEFAULT_AI_ROUTING_TYPE;
      if (routingType === 'dynamic') {
        const dynamicOptions = [];
        if (data.onSuccess !== undefined) {
          dynamicOptions.push({ value: 'on_success', label: 'on_success' });
        }
        if (data.onRework !== undefined) {
          dynamicOptions.push({ value: 'on_rework', label: 'on_rework' });
        }
        const customOptions = (data.customHandlers || [])
          .map((handler) => String(handler?.name || '').trim())
          .filter((name) => name.startsWith('on_') && !AI_DYNAMIC_RESERVED_HANDLERS.has(name))
          .map((name) => ({ value: name, label: name }));
        const deduped = new Map();
        [...dynamicOptions, ...customOptions].forEach((option) => {
          deduped.set(option.value, option);
        });
        return [...deduped.values()];
      }
      const options = [
        { value: 'on_success', label: 'on_success' },
      ];
      return options;
    }
    if (kind === 'command') {
      return [
        { value: 'on_success', label: 'on_success' },
      ];
    }
    if (kind === 'human_input') {
      return [
        { value: 'on_submit', label: 'on_submit' },
        { value: 'on_rework', label: 'on_rework' },
      ];
    }
    if (kind === 'human_approval') {
      return [
        { value: 'on_approve', label: 'on_approve' },
        { value: 'on_rework', label: 'on_rework' },
      ];
    }
    if (kind === 'terminal') {
      return [];
    }
    return [
      { value: 'on_success', label: 'on_success' },
    ];
  };

  const applyConnection = (sourceId, targetId, routeKey) => {
    if (!sourceId || !targetId || !routeKey) {
      return;
    }
    setNodes((prev) =>
      prev.map((node) => {
        if (node.id !== sourceId) {
          return node;
        }
        const data = { ...node.data };
        if (routeKey === 'on_success') {
          data.onSuccess = targetId;
        } else if (routeKey === 'on_submit') {
          data.onSubmit = targetId;
        } else if (routeKey === 'on_approve') {
          data.onApprove = targetId;
        } else if (routeKey === 'on_rework') {
          data.onRework = { ...(data.onRework || DEFAULT_REWORK), transition: targetId };
        } else if (routeKey.startsWith('on_')) {
          const handlers = Array.isArray(data.customHandlers) ? [...data.customHandlers] : [];
          const idx = handlers.findIndex((handler) => handler?.name === routeKey);
          if (idx >= 0) {
            handlers[idx] = { ...handlers[idx], transition: targetId };
          } else {
            handlers.push({ name: routeKey, transition: targetId, maxLoopCount: null, sessionPolicy: '' });
          }
          data.customHandlers = handlers;
        }
        return { ...node, data };
      })
    );
  };

  const removeConnection = (edge) => {
    if (!edge?.source || !edge?.label) {
      return;
    }
    const label = edge.label;
    setNodes((prev) =>
      prev.map((node) => {
        if (node.id !== edge.source) {
          return node;
        }
        const data = { ...node.data };
        if (label === 'on_success') {
          data.onSuccess = null;
          data.onSuccessMaxLoopCount = null;
        } else if (label === 'on_submit') {
          data.onSubmit = null;
        } else if (label === 'on_approve') {
          data.onApprove = null;
        } else if (label === 'on_rework' || label.startsWith('rework')) {
          if (data.onRework) {
            data.onRework = { ...data.onRework, transition: '' };
          }
        } else if (label?.startsWith?.('on_') && Array.isArray(data.customHandlers)) {
          data.customHandlers = data.customHandlers.map((handler) =>
            handler?.name === label ? { ...handler, transition: '' } : handler);
        }
        return { ...node, data };
      })
    );
  };

  const buildNodeData = (kind, id) => {
    const meta = NODE_KIND_META[kind] || NODE_KIND_META.ai;
    return {
      id,
      title: `New ${meta.label}`,
      description: '',
      nodeKind: kind,
      type: kind,
      executionContext: [],
      instruction: '',
      model: '',
      routingType: kind === 'ai' ? DEFAULT_AI_ROUTING_TYPE : undefined,
      retryPolicy: null,
      skillRefs: [],
      subagentRefs: [],
      allowedRoles: [],
      responseSchema: '',
      producedArtifacts: [],
      expectedMutations: [],
      onSuccess: '',
      onSuccessMaxLoopCount: null,
      onSubmit: '',
      onApprove: '',
      onRework: { ...DEFAULT_REWORK },
      customHandlers: [],
    };
  };

  const addNode = (kind, positionOverride) => {
    if (isReadOnly) {
      return;
    }
    setNodes((prev) => {
      const base = kind === 'ai'
        ? 'ai'
        : kind === 'command'
          ? 'command'
          : kind === 'human_input'
            ? 'input'
            : 'approval';
      let index = prev.length + 1;
      let id = `${base}-${index}`;
      const existing = new Set(prev.map((node) => node.id));
      while (existing.has(id)) {
        index += 1;
        id = `${base}-${index}`;
      }
      let position = positionOverride || { x: 120, y: 120 };
      if (!positionOverride && flowInstance && flowWrapperRef.current) {
        const bounds = flowWrapperRef.current.getBoundingClientRect();
        const center = {
          x: bounds.left + bounds.width / 2,
          y: bounds.top + bounds.height / 2,
        };
        position = flowInstance.project(center);
      }
      const nextNode = {
        id,
        type: 'flowNode',
        position,
        data: {
          ...buildNodeData(kind, id),
          edgeDirection: graphDirection,
        },
      };
      setSelectedNodeId(id);
      return [...prev, nextNode];
    });
  };

  const loadSkillsCatalog = async () => {
    try {
      const data = await apiRequest('/skills');
      const mapped = data.map((skill) => ({
        key: skill.skill_id,
        name: skill.name || skill.skill_id,
        description: skill.description || '',
        skillId: skill.skill_id,
        scope: skill.scope || 'organization',
        codingAgent: skill.coding_agent,
        status: skill.status,
        lifecycleStatus: skill.lifecycle_status,
        version: skill.version,
        canonical: skill.canonical_name,
      }));
      setSkillsCatalog(mapped);
    } catch (err) {
      message.errorFrom(err, 'Failed to load skills');
    }
  };

  const loadSubagentsCatalog = async () => {
    try {
      const data = await apiRequest('/subagents');
      const mapped = data.map((subagent) => ({
        key: subagent.subagent_id,
        name: subagent.name || subagent.subagent_id,
        description: subagent.description || '',
        subagentId: subagent.subagent_id,
        scope: subagent.scope || 'organization',
        codingAgent: subagent.coding_agent,
        status: subagent.status,
        lifecycleStatus: subagent.lifecycle_status,
        version: subagent.version,
        canonical: subagent.canonical_name,
      }));
      setSubagentsCatalog(mapped);
    } catch (err) {
      message.errorFrom(err, 'Failed to load subagents');
    }
  };

  const loadMcpServersCatalog = async () => {
    try {
      const data = await apiRequest('/settings/mcp-servers');
      const mapped = (Array.isArray(data) ? data : []).map((server) => ({
        key: server.id,
        id: server.id,
        canonical: server.canonical_name,
        description: server.description || '',
        enabled: Boolean(server.enabled),
        transport: server.transport || 'STDIO',
        requiredEnv: Array.isArray(server.required_env) ? server.required_env : [],
      })).filter((server) => server.canonical);
      setMcpServersCatalog(mapped);
    } catch (err) {
      message.errorFrom(err, 'Failed to load MCP servers');
    }
  };

  const loadFlowVersions = async (id) => {
    try {
      const versions = await apiRequest(`/flows/${id}/versions`);
      const mapped = versions.map(toVersionOption);
      setVersionOptions(mapped);
    } catch (err) {
      message.errorFrom(err, 'Failed to load flow versions');
    }
  };

  const loadFlow = async (id) => {
    try {
      const data = await apiRequest(`/flows/${id}`);
      const parsedNodes = parseFlowYaml(data.flow_yaml, data.start_node_id || '', graphDirection);
      setRawFlowYaml(data.flow_yaml || '');
      setFlowMeta((prev) => ({
        ...prev,
        flowId: data.flow_id || id,
        title: data.title || prev.title,
        description: data.description || prev.description,
        status: data.status || prev.status,
        startNodeId: data.start_node_id || prev.startNodeId,
        failureNodeId: data.failure_node_id || prev.failureNodeId,
        codingAgent: data.coding_agent || prev.codingAgent,
        canonicalName: data.canonical_name || prev.canonicalName,
        teamCode: data.team_code || '',
        platformCode: data.platform_code || 'FRONT',
        tags: data.tags || [],
        flowKind: data.flow_kind || '',
        riskLevel: data.risk_level || '',
        scope: data.scope || 'organization',
        forkedFrom: data.forked_from || '',
        lifecycleStatus: data.lifecycle_status || 'active',
        publicationStatus: data.publication_status || (data.status === 'published' ? 'published' : 'draft'),
        failOnMissingDeclaredOutput: data.fail_on_missing_declared_output ?? prev.failOnMissingDeclaredOutput,
        failOnMissingExpectedMutation: data.fail_on_missing_expected_mutation ?? prev.failOnMissingExpectedMutation,
        multirepository: data.multirepository ?? prev.multirepository,
        responseSchema: data.response_schema ? JSON.stringify(data.response_schema, null, 2) : prev.responseSchema,
      }));
      setFlowVersion(data.version || flowVersion);
      setBaseVersion(data.version || flowVersion);
      setCurrentStatus(data.status || '');
      setResourceVersion(data.resource_version ?? 0);
      setNodes(parsedNodes);
      setSelectedNodeId(parsedNodes[0]?.id || null);
      return true;
    } catch (err) {
      message.errorFrom(err, 'Failed to load flow');
      return false;
    }
  };

  const handleVersionSelect = async (value, { keepEditing = false } = {}) => {
    const selected = versionOptions.find((option) => option.value === value);
    const targetFlowId = selected?.flowId || flowMeta.flowId;
    if (!targetFlowId) {
      return false;
    }
    try {
      const data = await apiRequest(`/flows/${targetFlowId}/versions/${value}`);
      const parsedNodes = parseFlowYaml(data.flow_yaml, data.start_node_id || '', graphDirection);
      setRawFlowYaml(data.flow_yaml || '');
      setFlowMeta((prev) => ({
        ...prev,
        flowId: data.flow_id || targetFlowId,
        title: data.title || prev.title,
        description: data.description || prev.description,
        status: data.status || prev.status,
        startNodeId: data.start_node_id || prev.startNodeId,
        failureNodeId: data.failure_node_id || prev.failureNodeId,
        codingAgent: data.coding_agent || prev.codingAgent,
        canonicalName: data.canonical_name || prev.canonicalName,
        teamCode: data.team_code || '',
        platformCode: data.platform_code || 'FRONT',
        tags: data.tags || [],
        flowKind: data.flow_kind || '',
        riskLevel: data.risk_level || '',
        scope: data.scope || 'organization',
        forkedFrom: data.forked_from || '',
        lifecycleStatus: data.lifecycle_status || 'active',
        publicationStatus: data.publication_status || (data.status === 'published' ? 'published' : 'draft'),
        failOnMissingDeclaredOutput: data.fail_on_missing_declared_output ?? prev.failOnMissingDeclaredOutput,
        failOnMissingExpectedMutation: data.fail_on_missing_expected_mutation ?? prev.failOnMissingExpectedMutation,
        multirepository: data.multirepository ?? prev.multirepository,
        responseSchema: data.response_schema ? JSON.stringify(data.response_schema, null, 2) : prev.responseSchema,
      }));
      setFlowVersion(data.version || value);
      setBaseVersion(data.version || value);
      setCurrentStatus(data.status || '');
      setResourceVersion(data.resource_version ?? 0);
      setNodes(parsedNodes);
      setSelectedNodeId(parsedNodes[0]?.id || null);
      setIsEditing(keepEditing);
      return true;
    } catch (err) {
      message.errorFrom(err, 'Failed to load selected version');
      return false;
    }
  };

  const beginEditDraft = async () => {
    if (!canManageCatalog || currentStatus !== 'draft') {
      return;
    }
    if (!canEditCurrentDraft) {
      return;
    }
    const draftVersion = (flowVersion || '').trim();
    const targetFlowId = flowMeta.flowId;
    if (!targetFlowId || !draftVersion) {
      setIsEditing(true);
      return;
    }
    const refreshed = await handleVersionSelect(draftVersion, { keepEditing: true });
    if (!refreshed) {
      return;
    }
    setIsEditing(true);
  };

  const cancelEdit = async () => {
    if (isCreateMode) {
      navigate('/flows');
      return true;
    }

    const currentFlowId = flowMeta.flowId || flowId;
    const hasSavedCurrentVersion = versionOptions.some((option) => option.value === flowVersion);
    if (currentFlowId && flowVersion && hasSavedCurrentVersion) {
      return handleVersionSelect(flowVersion, { keepEditing: false });
    }
    if (currentFlowId && latestPublishedVersion) {
      return handleVersionSelect(latestPublishedVersion, { keepEditing: false });
    }
    if (currentFlowId) {
      const loaded = await loadFlow(currentFlowId);
      if (loaded) {
        setIsEditing(false);
      }
      return loaded;
    }

    setIsEditing(false);
    return true;
  };

  const buildFlowYaml = () => {
    const version = flowVersion || '0.1';
    const canonicalName = `${flowMeta.flowId}@${version}`;
    const lines = [
      `id: ${flowMeta.flowId}`,
      `version: "${version}"`,
      `canonical_name: ${canonicalName}`,
      `title: ${flowMeta.title}`,
    ];
    const desc = flowMeta.description || '';
    if (desc.includes('\n')) {
      lines.push('description: |');
      desc.split('\n').forEach((line) => lines.push(`  ${line}`));
    } else {
      lines.push(`description: ${desc}`);
    }
    lines.push(`start_node_id: ${flowMeta.startNodeId}`);
    lines.push(`failure_node_id: ${flowMeta.failureNodeId}`);
    lines.push(`fail_on_missing_declared_output: ${!!flowMeta.failOnMissingDeclaredOutput}`);
    lines.push(`fail_on_missing_expected_mutation: ${!!flowMeta.failOnMissingExpectedMutation}`);
    lines.push(`multirepository: ${!!flowMeta.multirepository}`);
    if (flowMeta.responseSchema && flowMeta.responseSchema.trim()) {
      lines.push('response_schema:');
      flowMeta.responseSchema.trim().split('\n').forEach((line) => lines.push(`  ${line}`));
    }
    lines.push('');
    lines.push('nodes:');
    nodes.forEach((node) => {
      const data = node.data || {};
      lines.push(`  - id: ${node.id}`);
      if (data.title) {
        lines.push(`    title: ${data.title}`);
      }
      if (data.description) {
        if (data.description.includes('\n')) {
          lines.push('    description: |');
          data.description.split('\n').forEach((line) => lines.push(`      ${line}`));
        } else {
          lines.push(`    description: ${data.description}`);
        }
      }
      lines.push(`    type: ${data.nodeKind || data.type || ''}`);
      const nodeKind = data.nodeKind || data.type || '';
      const aiRoutingType = nodeKind === 'ai'
        ? ((data.routingType || DEFAULT_AI_ROUTING_TYPE) === 'dynamic' ? 'dynamic' : 'static')
        : null;
      if (nodeKind !== 'command') {
        if (data.executionContext && data.executionContext.length > 0) {
          lines.push('    execution_context:');
          data.executionContext.forEach((entry) => {
            lines.push(`      - type: ${entry.type}`);
            lines.push(`        required: ${!!entry.required}`);
            if (entry.scope) {
              lines.push(`        scope: ${entry.scope}`);
            }
            if (entry.transfer_mode) {
              lines.push(`        transfer_mode: ${entry.transfer_mode}`);
            }
            if (entry.node_id) {
              lines.push(`        node_id: ${entry.node_id}`);
            }
            if (entry.path) {
              lines.push(`        path: ${entry.path}`);
            }
            if (nodeKind === 'human_input' && entry.type === 'artifact_ref') {
              lines.push(`        modifiable: ${entry.modifiable === true}`);
            }
          });
        } else {
          lines.push('    execution_context: []');
        }
      }
      if (data.instruction) {
        lines.push('    instruction: |');
        data.instruction.split('\n').forEach((line) => lines.push(`      ${line}`));
      }
      if (nodeKind === 'ai' && data.model && String(data.model).trim()) {
        lines.push(`    model: ${String(data.model).trim()}`);
      }
      const normalizedAllowedRoles = (data.allowedRoles || [])
        .filter((role) => typeof role === 'string' && role.trim())
        .map((role) => role.trim());
      if (normalizedAllowedRoles.length > 0) {
        lines.push('    allowed_roles:');
        normalizedAllowedRoles.forEach((role) => lines.push(`      - ${role}`));
      }
      const hasDynamicHandlers = nodeKind === 'ai'
        && Array.isArray(data.customHandlers)
        && data.customHandlers.some((handler) => {
          const name = String(handler?.name || '').trim();
          return name.startsWith('on_') && !AI_DYNAMIC_RESERVED_HANDLERS.has(name);
        });
      if (nodeKind === 'ai') {
        lines.push(`    routing_type: ${aiRoutingType}`);
      }
      if (nodeKind === 'ai' && data.retryPolicy) {
        const attempts = Number.parseInt(data.retryPolicy.attempts, 10);
        const onErrors = Array.isArray(data.retryPolicy.onErrors)
          ? data.retryPolicy.onErrors
            .map((item) => String(item || '').trim())
            .filter((item) => item.length > 0)
          : [];
        if (Number.isInteger(attempts) && attempts >= 1 && onErrors.length > 0) {
          lines.push('    retry_policy:');
          lines.push('      on_errors:');
          onErrors.forEach((item) => lines.push(`        - ${item}`));
          lines.push(`      attempts: ${attempts}`);
        }
      }
      if (data.skillRefs && data.skillRefs.length > 0) {
        lines.push('    skill_refs:');
        data.skillRefs.forEach((ref) => lines.push(`      - ${ref}`));
      }
      if (data.subagentRefs && data.subagentRefs.length > 0) {
        lines.push('    subagent_refs:');
        data.subagentRefs.forEach((ref) => lines.push(`      - ${ref}`));
      }
      if (data.mcpRefs && data.mcpRefs.length > 0) {
        lines.push('    mcp_refs:');
        data.mcpRefs.forEach((ref) => lines.push(`      - ${ref}`));
      }
      if (nodeKind !== 'command' && data.responseSchema && data.responseSchema.trim()) {
        lines.push('    response_schema:');
        data.responseSchema.trim().split('\n').forEach((line) => lines.push(`      ${line}`));
      }
      if (data.producedArtifacts && data.producedArtifacts.length > 0) {
        lines.push('    produced_artifacts:');
        data.producedArtifacts.forEach((artifact) => {
          lines.push('      -');
          const artifactScope = artifact.scope;
          if (artifactScope) {
            lines.push(`        scope: ${artifactScope}`);
          }
          lines.push(`        path: ${artifact.path}`);
          lines.push(`        required: ${!!artifact.required}`);
        });
      } else {
        lines.push('    produced_artifacts: []');
      }
      if (data.expectedMutations && data.expectedMutations.length > 0) {
        lines.push('    expected_mutations:');
        data.expectedMutations.forEach((mutation) => {
          lines.push('      -');
          if (mutation.scope) {
            lines.push(`        scope: ${mutation.scope}`);
          }
          lines.push(`        path: ${mutation.path}`);
          if (mutation.node_id) {
            lines.push(`        node_id: ${mutation.node_id}`);
          }
          lines.push(`        required: ${!!mutation.required}`);
        });
      } else {
        lines.push('    expected_mutations: []');
      }
      if ((nodeKind === 'command' || (nodeKind === 'ai' && aiRoutingType === 'static')) && data.onSuccess) {
        lines.push('    on_success:');
        lines.push(`      transition: ${data.onSuccess}`);
        if ((data.onSuccessMaxLoopCount ?? 0) > 0) {
          lines.push(`      max_loop_count: ${data.onSuccessMaxLoopCount}`);
        }
      }
      if (nodeKind === 'ai' && aiRoutingType === 'dynamic' && data.onSuccess) {
        lines.push('    on_success:');
        lines.push(`      transition: ${data.onSuccess}`);
        if ((data.onSuccessMaxLoopCount ?? 0) > 0) {
          lines.push(`      max_loop_count: ${data.onSuccessMaxLoopCount}`);
        }
      }
      if (data.onSubmit) {
        lines.push('    on_submit:');
        lines.push(`      transition: ${data.onSubmit}`);
      }
      if (data.onApprove) {
        lines.push('    on_approve:');
        lines.push(`      transition: ${data.onApprove}`);
      }
      if (data.onRework?.transition
        && (nodeKind === 'human_approval' || nodeKind === 'human_input')) {
        lines.push('    on_rework:');
        lines.push(`      transition: ${data.onRework.transition}`);
      }
      if (data.onRework?.transition && nodeKind === 'command') {
        lines.push('    on_rework:');
        lines.push(`      transition: ${data.onRework.transition}`);
        if ((data.onRework.maxLoopCount ?? 0) > 0) {
          lines.push(`      max_loop_count: ${data.onRework.maxLoopCount}`);
        }
        lines.push(`      keep_changes: ${data.onRework.keepChanges ?? true}`);
        lines.push(`      session_policy: ${data.onRework.sessionPolicy || 'resume_previous_session'}`);
      }
      if (data.onRework?.transition
        && nodeKind === 'ai'
        && aiRoutingType === 'dynamic') {
        lines.push('    on_rework:');
        lines.push(`      transition: ${data.onRework.transition}`);
        if ((data.onRework.maxLoopCount ?? 0) > 0) {
          lines.push(`      max_loop_count: ${data.onRework.maxLoopCount}`);
        }
        lines.push(`      keep_changes: ${data.onRework.keepChanges ?? true}`);
        lines.push(`      session_policy: ${data.onRework.sessionPolicy || 'resume_previous_session'}`);
      }
      if (nodeKind === 'ai' && aiRoutingType === 'dynamic' && hasDynamicHandlers) {
        data.customHandlers
          .filter((handler) => {
            const name = String(handler?.name || '').trim();
            return name.startsWith('on_') && !AI_DYNAMIC_RESERVED_HANDLERS.has(name);
          })
          .forEach((handler) => {
            const name = String(handler.name).trim();
            lines.push(`    ${name}:`);
            lines.push(`      transition: ${handler.transition || ''}`);
            if ((handler.maxLoopCount ?? 0) > 0) {
              lines.push(`      max_loop_count: ${handler.maxLoopCount}`);
            }
            if (handler.sessionPolicy) {
              lines.push(`      session_policy: ${handler.sessionPolicy}`);
            }
            if (handler.keepChanges !== null && handler.keepChanges !== undefined) {
              lines.push(`      keep_changes: ${handler.keepChanges}`);
            }
          });
      }
    });
    return lines.join('\n');
  };

  const saveFlow = async ({
    publish,
    release = false,
    replacementConfirmed = false,
    flowYamlOverride = null,
  }) => {
    if (!canManageCatalog) {
      message.error('Only ADMIN and FLOW_CONFIGURATOR can edit flows');
      return false;
    }
    const publication = (flowMeta.publicationStatus || '').toLowerCase();
    const isLockedAfterPublicationRequest = currentStatus === 'draft'
      && LOCKED_DRAFT_PUBLICATION_STATUSES.has(publication);
    if (!isCreateMode && isLockedAfterPublicationRequest) {
      message.error('Editing is locked after publication request');
      return false;
    }
    let effectiveMeta = flowMeta;
    if (flowYamlOverride !== null) {
      let parsedResult;
      try {
        parsedResult = parseFlowYamlWithMeta(flowYamlOverride, graphDirection);
      } catch (err) {
        message.error(`YAML parse error: ${err.message}`);
        return false;
      }
      if (!parsedResult) {
        message.error('Invalid YAML: expected a mapping at the root');
        return false;
      }
      const { meta: parsed, nodes: parsedNodes } = parsedResult;
      if (!Array.isArray(parsed.nodes) || parsed.nodes.length === 0) {
        message.error('Invalid flow YAML: "nodes" array is missing or empty');
        return false;
      }
      if (parsedNodes.length === 0) {
        message.error('Failed to parse nodes from YAML');
        return false;
      }
      effectiveMeta = {
        ...flowMeta,
        flowId: isCreateMode ? (parsed.id ?? flowMeta.flowId) : flowMeta.flowId,
        title: parsed.title ?? flowMeta.title,
        description: parsed.description ?? flowMeta.description,
        startNodeId: parsed.start_node_id ?? flowMeta.startNodeId,
        failureNodeId: parsed.failure_node_id ?? flowMeta.failureNodeId,
        codingAgent: parsed.coding_agent ?? flowMeta.codingAgent,
        platformCode: parsed.platform_code ?? flowMeta.platformCode,
        scope: parsed.scope ?? flowMeta.scope,
        flowKind: parsed.flow_kind ?? flowMeta.flowKind,
        riskLevel: parsed.risk_level ?? flowMeta.riskLevel,
        failOnMissingDeclaredOutput: parsed.fail_on_missing_declared_output ?? flowMeta.failOnMissingDeclaredOutput,
        failOnMissingExpectedMutation: parsed.fail_on_missing_expected_mutation ?? flowMeta.failOnMissingExpectedMutation,
        multirepository: parsed.multirepository ?? flowMeta.multirepository,
        responseSchema: parsed.response_schema
          ? JSON.stringify(parsed.response_schema, null, 2)
          : flowMeta.responseSchema,
      };
    }
    if (!effectiveMeta.flowId) {
      message.error('Flow ID is required');
      return false;
    }
    if (!effectiveMeta.title.trim()) {
      message.error('Name is required');
      return false;
    }
    if (!effectiveMeta.startNodeId.trim()) {
      message.error('Start node is required');
      return false;
    }
    if (!effectiveMeta.failureNodeId.trim()) {
      message.error('Failure node is required');
      return false;
    }
    if (!effectiveMeta.codingAgent.trim()) {
      message.error('coding_agent is required');
      return false;
    }
    const normalizedFlowId = effectiveMeta.flowId.trim();
    if (publish && effectiveMeta.scope === 'team' && !replacementConfirmed) {
      try {
        const versions = await apiRequest(`/flows/${normalizedFlowId}/versions`);
        if (hasPublishedOrganizationConflict(versions)) {
          const confirmed = await confirmOrganizationReplacement('flow', normalizedFlowId);
          if (!confirmed) {
            return false;
          }
          return saveFlow({
            publish,
            release,
            replacementConfirmed: true,
            flowYamlOverride,
          });
        }
      } catch {
        // Save path below handles creation when no versions exist yet.
      }
    }
    const normalizedRouteFlowId = (flowId || '').trim();
    let effectiveVersion = normalizedFlowId === normalizedRouteFlowId ? (resourceVersion ?? 0) : 0;
    if (effectiveVersion === 0 && normalizedFlowId) {
      try {
        const versions = await apiRequest(`/flows/${normalizedFlowId}/versions`);
        const baseMajor = parseMajorMinor(baseVersion || flowVersion || DEFAULT_VERSION).major;
        const matchingDraft = versions.find((item) => {
          if (item.status !== 'draft') return false;
          const parsed = parseMajorMinor(item.version);
          return parsed.valid && parsed.major === baseMajor;
        });
        if (matchingDraft) {
          effectiveVersion = matchingDraft.resource_version ?? 0;
        }
      } catch {
        // If flow does not exist yet, keep resource_version = 0 for first save.
      }
    }
    const flowYaml = flowYamlOverride ?? buildFlowYaml();
    try {
      const response = await apiRequest(`/flows/${normalizedFlowId}/save`, {
        method: 'POST',
        headers: {
          'Idempotency-Key': uuidv4(),
        },
        body: JSON.stringify({
          flow_id: normalizedFlowId,
          coding_agent: effectiveMeta.codingAgent,
          team_code: effectiveMeta.teamCode?.trim(),
          platform_code: effectiveMeta.platformCode,
          tags: effectiveMeta.tags || [],
          flow_kind: effectiveMeta.flowKind,
          risk_level: effectiveMeta.riskLevel,
          scope: effectiveMeta.scope,
          lifecycle_status: effectiveMeta.lifecycleStatus,
          forked_from: effectiveMeta.forkedFrom || undefined,
          flow_yaml: flowYaml,
          publish,
          release,
          base_version: baseVersion || undefined,
          resource_version: effectiveVersion,
        }),
      });
      setFlowMeta((prev) => ({
        ...prev,
        flowId: response.flow_id || normalizedFlowId || prev.flowId,
        title: response.title || prev.title,
        description: response.description || prev.description,
        status: response.status || prev.status,
        startNodeId: response.start_node_id || prev.startNodeId,
        failureNodeId: response.failure_node_id || prev.failureNodeId,
        codingAgent: response.coding_agent || prev.codingAgent,
        canonicalName: response.canonical_name || prev.canonicalName,
        teamCode: response.team_code || prev.teamCode,
        platformCode: response.platform_code || prev.platformCode,
        tags: response.tags || prev.tags,
        flowKind: response.flow_kind || prev.flowKind,
        riskLevel: response.risk_level || prev.riskLevel,
        scope: response.scope || prev.scope,
        forkedFrom: response.forked_from || prev.forkedFrom,
        lifecycleStatus: response.lifecycle_status || prev.lifecycleStatus,
        publicationStatus: response.publication_status || prev.publicationStatus,
        failOnMissingDeclaredOutput: response.fail_on_missing_declared_output ?? prev.failOnMissingDeclaredOutput,
        failOnMissingExpectedMutation: response.fail_on_missing_expected_mutation ?? prev.failOnMissingExpectedMutation,
        multirepository: response.multirepository ?? prev.multirepository,
        responseSchema: response.response_schema
          ? JSON.stringify(response.response_schema, null, 2)
          : prev.responseSchema,
      }));
      setFlowVersion(response.version || flowVersion);
      setCurrentStatus(response.status || currentStatus);
      setBaseVersion(response.version || baseVersion);
      setResourceVersion(response.resource_version ?? effectiveVersion);
      setRawFlowYaml(flowYaml);
      message.success(publish
        ? (response.scope === 'team' ? 'Published' : 'Publication requested')
        : 'Draft saved');
      const savedFlowId = response.flow_id || normalizedFlowId;
      if (savedFlowId) {
        loadFlowVersions(savedFlowId);
      }
      // First-save in create-mode: переход на канонический URL
      // /flows/<flowId>, иначе isCreateMode (=URL endsWith('/flows/create'))
      // остаётся true, и UI-gates вроде "Debug run" не появляются.
      // Делаем это и для save, и для publish — confirmPublish уходит
      // через тот же saveFlow.
      if (isCreateMode && savedFlowId) {
        navigate(`/flows/${encodeURIComponent(savedFlowId)}`, { replace: true });
      }
      return true;
    } catch (err) {
      message.error(toRussianError(err?.message, err?.message || 'Failed to save Flow'));
      return false;
    }
  };

  useEffect(() => {
    if (isCreateMode) {
      setFlowMeta(emptyFlow);
      setNodes([]);
      setSelectedNodeId(null);
      setRawFlowYaml('');
      setFlowVersion('0.1');
      setBaseVersion('0.1');
      setCurrentStatus('draft');
      setResourceVersion(0);
      setVersionOptions([]);
      setIsEditing(canManageCatalog);
      return;
    }
    if (!flowId) {
      return;
    }
    setNodes([]);
    setSelectedNodeId(null);
    setIsEditing(false);
    loadFlow(flowId);
    loadFlowVersions(flowId);
  }, [flowId, isCreateMode, canManageCatalog, setNodes]);

  useEffect(() => {
    loadSkillsCatalog();
    loadSubagentsCatalog();
    loadMcpServersCatalog();
  }, []);

  useEffect(() => {
    if (!contextMenu) {
      return;
    }
    const handleMouseDown = () => setContextMenu(null);
    window.addEventListener('mousedown', handleMouseDown);
    return () => window.removeEventListener('mousedown', handleMouseDown);
  }, [contextMenu]);

  useEffect(() => {
    if (isReadOnly) {
      setContextMenu(null);
    }
  }, [isReadOnly]);

  useEffect(() => {
    if (!selectedNode) {
      setNodeIdDraft('');
      return;
    }
    setNodeIdDraft(selectedNode.id);
  }, [selectedNode]);

  useEffect(() => {
    if (!flowMeta.startNodeId) {
      return;
    }
    setNodes((prev) =>
      prev.map((node) => ({
        ...node,
        data: { ...node.data, isStart: node.id === flowMeta.startNodeId },
      }))
    );
  }, [flowMeta.startNodeId, setNodes]);

  useEffect(() => {
    setNodes((prev) => syncHumanInputManagedOutputs(prev));
  }, [nodes, setNodes]);

  useEffect(() => {
    setNodes((prev) => relayoutEditorNodes(prev, graphDirection));
  }, [graphDirection, setNodes]);

  const handleStartNodeChange = (value) => {
    updateFlowMeta({ startNodeId: value });
    setNodes((prev) =>
      prev.map((node) => ({
        ...node,
        data: { ...node.data, isStart: node.id === value },
      }))
    );
  };

  const handleFailureNodeChange = (value) => {
    updateFlowMeta({ failureNodeId: value || '' });
  };

  const startDraftFromPublished = async () => {
    if (!canManageCatalog) {
      return;
    }
    if (!latestPublishedVersion) {
      message.error('A published flow is required to create a new version');
      return;
    }
    if (draftForMajor?.value) {
      await handleVersionSelect(draftForMajor.value, { keepEditing: true });
      return;
    }
    const sourceVersion = latestPublishedVersion;
    const sourceId = flowMeta.flowId;
    if (sourceId && sourceVersion) {
      updateFlowMeta({ forkedFrom: `${sourceId}@${sourceVersion}` });
    }
    setBaseVersion(sourceVersion);
    setCurrentStatus('draft');
    updateFlowMeta({ publicationStatus: 'draft' });
    setSelectedNodeId(null);
    setIsEditing(true);
    setResourceVersion(0);
    const draftVersion = nextDraftVersion;
    setFlowVersion(draftVersion);
  };

  const openPublishDialog = () => {
    setPublishVariant('minor');
    setPublishDialogOpen(true);
  };

  const deleteCurrentDraft = async () => {
    if (!canDeleteDraft) {
      return;
    }
    Modal.confirm({
      title: 'Delete draft flow?',
      content: `Flow ${flowMeta.flowId}@${flowVersion} will be removed.`,
      okText: 'Delete',
      okButtonProps: { danger: true },
      cancelText: 'Cancel',
      onOk: async () => {
        const currentFlowId = flowMeta.flowId;
        try {
          await apiRequest(`/flows/${currentFlowId}/versions/${flowVersion}/draft`, {
            method: 'DELETE',
          });
          message.success('Draft deleted');
          // После удаления уходим на список flow'ов. Случаи:
          //   - удалили единственный (draft) → flow целиком исчез,
          //     /flows/<id> теперь 404 (раньше показывали "Flow not found");
          //   - удалили draft при наличии published-версий → flow жив,
          //     но текущий контекст редактирования (этот draft) пуст.
          // В обоих случаях правильнее отправить пользователя в каталог,
          // откуда он явно выберет, что открывать дальше.
          navigate('/flows');
        } catch (err) {
          message.error(toRussianError(err?.message, 'Failed to delete Flow draft'));
        }
      },
    });
  };

  const confirmPublish = async () => {
    const ok = await saveFlow({
      publish: true,
      release: publishVariant === 'major',
    });
    if (ok) {
      setPublishDialogOpen(false);
    }
  };

  const importFlowYaml = (yamlString, options = {}) => {
    const {
      silent = false,
      preserveSelectedNodeId = false,
      preservePositionsIfStructureUnchanged = false,
    } = options;
    const failImport = (errorMessage) => {
      if (!silent) {
        message.error(errorMessage);
      }
      return false;
    };
    let result;
    try {
      result = parseFlowYamlWithMeta(yamlString, graphDirection);
    } catch (err) {
      return failImport(`YAML parse error: ${err.message}`);
    }
    if (!result) {
      return failImport('Invalid YAML: expected a mapping at the root');
    }
    const { meta: parsed, nodes: parsedNodes } = result;
    if (!Array.isArray(parsed.nodes) || parsed.nodes.length === 0) {
      return failImport('Invalid flow YAML: "nodes" array is missing or empty');
    }
    if (parsedNodes.length === 0) {
      return failImport('Failed to parse nodes from YAML');
    }
    let importedNodes = parsedNodes;
    if (preservePositionsIfStructureUnchanged) {
      const startFailureUnchanged = (parsed.start_node_id ?? '') === (flowMeta.startNodeId ?? '')
        && (parsed.failure_node_id ?? '') === (flowMeta.failureNodeId ?? '');
      if (startFailureUnchanged
        && computeGraphStructureSignature(parsedNodes) === computeGraphStructureSignature(nodes)) {
        // Only node text fields (title/description/instruction/...) changed — keep the
        // current, possibly hand-arranged positions instead of the fresh dagre relayout
        // parseFlowYamlWithMeta always computes, while still applying the text edits.
        const positionById = new Map(nodes.map((node) => [node.id, node.position]));
        importedNodes = parsedNodes.map((node) => (
          positionById.has(node.id)
            ? { ...node, position: positionById.get(node.id) }
            : node
        ));
      }
    }

    setFlowMeta((prev) => ({
      ...prev,
      flowId: isCreateMode ? (parsed.id ?? prev.flowId) : prev.flowId,
      title: parsed.title ?? prev.title,
      description: parsed.description ?? prev.description,
      startNodeId: parsed.start_node_id ?? prev.startNodeId,
      failureNodeId: parsed.failure_node_id ?? prev.failureNodeId,
      codingAgent: parsed.coding_agent ?? prev.codingAgent,
      platformCode: parsed.platform_code ?? prev.platformCode,
      scope: parsed.scope ?? prev.scope,
      flowKind: parsed.flow_kind ?? prev.flowKind,
      riskLevel: parsed.risk_level ?? prev.riskLevel,
      failOnMissingDeclaredOutput: parsed.fail_on_missing_declared_output ?? prev.failOnMissingDeclaredOutput,
      failOnMissingExpectedMutation: parsed.fail_on_missing_expected_mutation ?? prev.failOnMissingExpectedMutation,
      multirepository: parsed.multirepository ?? prev.multirepository,
      responseSchema: parsed.response_schema
        ? JSON.stringify(parsed.response_schema, null, 2)
        : prev.responseSchema,
    }));
    setNodes(importedNodes);
    setSelectedNodeId((currentSelectedNodeId) => {
      if (preserveSelectedNodeId && importedNodes.some((node) => node.id === currentSelectedNodeId)) {
        return currentSelectedNodeId;
      }
      return importedNodes[0]?.id ?? null;
    });
    setRawFlowYaml(yamlString);

    if (!silent) {
      message.success(`Imported ${importedNodes.length} nodes from YAML`);
    }
    return true;
  };

  return {
    // state
    flowMeta,
    rawFlowYaml,
    nodes,
    setNodes,
    onNodesChange,
    flowVersion,
    resourceVersion,
    baseVersion,
    currentStatus,
    showYaml,
    setShowYaml,
    selectedNodeId,
    setSelectedNodeId,
    versionOptions,
    nodeIdDraft,
    setNodeIdDraft,
    contextMenu,
    setContextMenu,
    isEditing,
    setIsEditing,
    publishDialogOpen,
    setPublishDialogOpen,
    publishVariant,
    setPublishVariant,
    graphDirection,
    setGraphDirection,
    pendingConnection,
    setPendingConnection,
    routeOptions,
    setRouteOptions,
    routeChoice,
    setRouteChoice,
    // refs
    flowWrapperRef,
    flowInstance,
    setFlowInstance,
    // derived
    edges,
    nodeIdOptions,
    selectedNode,
    selectedNodeKind,
    showExecutionContextEditor,
    validationErrors,
    isReadOnly,
    canEditNodeId,
    skillOptions,
    subagentOptions,
    mcpServerOptions,
    skillsCatalog,
    subagentsCatalog,
    mcpServersCatalog,
    monacoTheme,
    isCreateMode,
    canManageCatalog,
    // version labels
    flowVersionLabel,
    publishLabel,
    releaseLabel,
    nextDraftVersion,
    latestPublishedVersion,
    draftForMajor,
    canEditCurrentDraft,
    canDeleteDraft,
    beginEditDraft,
    cancelEdit,
    // handlers
    updateSelectedNode,
    renameSelectedNodeId,
    updateSelectedNodeList,
    addSelectedNodeListItem,
    removeSelectedNodeListItem,
    updateFlowMeta,
    handleFlowIdChange,
    handleScopeChange,
    removeNodeById,
    getRouteOptions,
    applyConnection,
    removeConnection,
    addNode,
    handleVersionSelect,
    buildFlowYaml,
    saveFlow,
    handleStartNodeChange,
    handleFailureNodeChange,
    startDraftFromPublished,
    openPublishDialog,
    deleteCurrentDraft,
    confirmPublish,
    importFlowYaml,
  };
}
