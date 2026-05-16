import { Button, Card, Divider, Input, InputNumber, List, Modal, Select, Switch, Typography } from 'antd';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import Editor from '@monaco-editor/react';
import { useEffect } from 'react';
import { configureMonacoThemes } from '../../utils/monacoTheme.js';
import { EXECUTION_CONTEXT_TYPES } from '../../utils/flowValidator.js';
import { DEFAULT_AI_ROUTING_TYPE, DEFAULT_REWORK } from '../../utils/flowSerializer.js';

const { Title, Text } = Typography;

const SCOPE_OPTIONS = [
  { value: 'project', label: 'Scope:project' },
  { value: 'run', label: 'Scope:run' },
];
const TRANSFER_MODE_OPTIONS = [
  { value: 'by_ref', label: 'Transfer: by ref' },
  { value: 'by_value', label: 'Transfer: by value' },
];
const MODIFIABLE_OPTIONS = [
  { value: 'no', label: 'Modifiable: NO' },
  { value: 'yes', label: 'Modifiable: YES' },
];
const ROLE_OPTIONS = [
  { value: 'ADMIN', label: 'Admin' },
  { value: 'FLOW_CONFIGURATOR', label: 'Flow Configurator' },
  { value: 'PRODUCT_OWNER', label: 'Product Owner' },
  { value: 'TECH_APPROVER', label: 'Tech Approver' },
];
const AI_RETRY_ERROR_OPTIONS = [
  {
    value: 'AGENT_EXECUTION_FAILED',
    label: 'Agent execution failed',
  },
  {
    value: 'AGENT_SESSION_RESUME_FAILED',
    label: 'Agent session resume failed',
  },
  {
    value: 'NODE_VALIDATION_FAILED',
    label: 'Node output validation failed',
  },
];
const AI_CUSTOM_HANDLER_RESERVED_NAMES = new Set([
  'on_success',
  'on_failure',
  'on_submit',
  'on_approve',
  'on_rework',
]);
const SESSION_POLICY_OPTIONS = [
  { value: 'new_session', label: 'new_session' },
  { value: 'resume_previous_session', label: 'resume_previous_session' },
];
const SHOW_AI_RESPONSE_SCHEMA_EDITOR = false;
const SHOW_EXPECTED_CHANGES_EDITOR = false;

const requiredLabel = (label) => `${label} *`;
const retryErrorLabelByCode = new Map(AI_RETRY_ERROR_OPTIONS.map((option) => [option.value, option.label]));

export function NodeEditPanel({ editor }) {
  const {
    selectedNode, selectedNodeKind, showExecutionContextEditor,
    nodeIdDraft, setNodeIdDraft, canEditNodeId,
    nodes,
    isReadOnly, nodeIdOptions, skillOptions, skillsCatalog,
    monacoTheme,
    flowVersion, versionOptions, handleVersionSelect, isEditing, flowMeta,
    updateSelectedNode, renameSelectedNodeId,
    updateSelectedNodeList, addSelectedNodeListItem, removeSelectedNodeListItem,
  } = editor;
  const outputsAutoManaged = selectedNodeKind === 'human_input';
  const executionContextAutoManaged = selectedNodeKind === 'human_input';
  const isOutputEditorReadOnly = isReadOnly || outputsAutoManaged;
  const aiRoutingType = selectedNodeKind === 'ai'
    ? ((selectedNode?.data?.routingType || DEFAULT_AI_ROUTING_TYPE) === 'dynamic' ? 'dynamic' : 'static')
    : DEFAULT_AI_ROUTING_TYPE;
  const dynamicAiHandlers = selectedNodeKind === 'ai' && aiRoutingType === 'dynamic'
    ? (selectedNode?.data?.customHandlers || [])
    : [];
  const normalizeCustomHandlerName = (value) => {
    const raw = String(value || '').trim().toLowerCase();
    if (!raw) {
      return '';
    }
    return raw.startsWith('on_') ? raw : `on_${raw}`;
  };
  const upsertAiCustomHandler = (index, updates) => {
    const currentHandlers = Array.isArray(selectedNode?.data?.customHandlers)
      ? selectedNode.data.customHandlers
      : [];
    if (index < 0 || index >= currentHandlers.length) {
      return;
    }
    const nextHandlers = currentHandlers.map((handler, idx) => (idx === index ? { ...handler, ...updates } : handler));
    updateSelectedNode({ customHandlers: nextHandlers });
  };
  const addAiCustomHandler = () => {
    const currentHandlers = Array.isArray(selectedNode?.data?.customHandlers)
      ? selectedNode.data.customHandlers
      : [];
    let suffix = currentHandlers.length + 1;
    let candidate = `on_route_${suffix}`;
    const used = new Set(currentHandlers.map((handler) => String(handler?.name || '').trim()));
    while (used.has(candidate) || AI_CUSTOM_HANDLER_RESERVED_NAMES.has(candidate)) {
      suffix += 1;
      candidate = `on_route_${suffix}`;
    }
    updateSelectedNode({
      customHandlers: [
        ...currentHandlers,
        { name: candidate, transition: '', maxLoopCount: null, sessionPolicy: '' },
      ],
    });
  };
  const isAiTargetNode = (nodeId) => {
    if (!nodeId) {
      return false;
    }
    const targetNode = Array.isArray(nodes) ? nodes.find((node) => node?.id === nodeId) : null;
    const targetKind = targetNode?.data?.nodeKind || targetNode?.data?.type;
    return targetKind === 'ai';
  };

  useEffect(() => {
    if (
      selectedNodeKind === 'ai'
      && aiRoutingType === 'dynamic'
      && selectedNode?.data?.checkpointBeforeRun
    ) {
      updateSelectedNode({ checkpointBeforeRun: false });
    }
  }, [selectedNodeKind, aiRoutingType, selectedNode?.data?.checkpointBeforeRun, updateSelectedNode]);

  const retryErrorOptions = (() => {
    const selected = Array.isArray(selectedNode?.data?.retryPolicy?.onErrors)
      ? selectedNode.data.retryPolicy.onErrors
      : [];
    const base = [...AI_RETRY_ERROR_OPTIONS];
    const known = new Set(base.map((item) => item.value));
    selected.forEach((code) => {
      const normalized = String(code || '').trim();
      if (!normalized || known.has(normalized)) {
        return;
      }
      base.push({
        value: normalized,
        label: 'Unknown error',
      });
      known.add(normalized);
    });
    return base;
  })();

  const renderVersionSelector = () => {
    if (flowMeta.flowId) {
      return (
        <Select
          value={flowVersion || undefined}
          options={versionOptions}
          onChange={(value) => handleVersionSelect(value)}
          className="rule-version-select"
          placeholder="Version"
          disabled={isEditing}
        />
      );
    }
    return <span className="rule-version-pill">new</span>;
  };

  return (
    <Card className="flow-panel-card">
      <div className="rule-fields-header">
        <Title level={5} style={{ margin: 0 }}>Selected node</Title>
        {renderVersionSelector()}
      </div>
      <div className="form-stack">
        <div>
          <Text className="muted">{requiredLabel('Node ID')}</Text>
          <div className="field-control">
            <Input
              value={nodeIdDraft}
              disabled={!canEditNodeId}
              title="Unique node identifier within the flow."
              onChange={(event) => {
                if (!canEditNodeId) {
                  return;
                }
                setNodeIdDraft(event.target.value);
              }}
              onBlur={(event) => {
                if (!canEditNodeId) {
                  return;
                }
                renameSelectedNodeId(event.target.value);
              }}
              onPressEnter={(event) => {
                if (!canEditNodeId) {
                  return;
                }
                renameSelectedNodeId(event.currentTarget.value);
              }}
            />
          </div>
        </div>
        <div>
          <Text className="muted">{requiredLabel('Name')}</Text>
          <div className="field-control">
            <Input
              value={selectedNode.data.title}
              disabled={isReadOnly}
              title="Short display name of the node."
              onChange={(event) => updateSelectedNode({ title: event.target.value })}
            />
          </div>
        </div>
        <div>
          <Text className="muted">Description</Text>
          <div className="field-control">
            <Input.TextArea
              rows={2}
              value={selectedNode.data.description}
              disabled={isReadOnly}
              title="Description of the node purpose."
              onChange={(event) => updateSelectedNode({ description: event.target.value })}
            />
          </div>
        </div>
        <div>
          <Text className="muted">{requiredLabel('Node type')}</Text>
          <div className="field-control">
            <Select
              value={selectedNode.data.nodeKind || selectedNode.data.type}
              disabled
              title="Node type is set when node is created and cannot be changed."
              onChange={(value) => {
                updateSelectedNode({
                  nodeKind: value,
                  type: value,
                  retryPolicy: value === 'ai' ? selectedNode.data.retryPolicy || null : null,
                  skillRefs: value === 'ai' ? selectedNode.data.skillRefs || [] : [],
                  allowedRoles: value === 'human_input' || value === 'human_approval'
                    ? selectedNode.data.allowedRoles || []
                    : [],
                  onSubmit: value === 'human_input' ? selectedNode.data.onSubmit || '' : '',
                  onApprove: value === 'human_approval' ? selectedNode.data.onApprove || '' : '',
                  onRework: value === 'human_approval'
                    || value === 'human_input'
                    || value === 'ai'
                    ? selectedNode.data.onRework || { ...DEFAULT_REWORK }
                    : { ...DEFAULT_REWORK },
                  customHandlers: value === 'ai'
                    ? (selectedNode.data.customHandlers || [])
                    : [],
                  routingType: value === 'ai'
                    ? (selectedNode.data.routingType || DEFAULT_AI_ROUTING_TYPE)
                    : undefined,
                  executionContext: value === 'command' ? [] : (selectedNode.data.executionContext || []),
                  responseSchema: value === 'command' ? '' : (selectedNode.data.responseSchema || ''),
                  onSuccess: value === 'terminal' ? '' : selectedNode.data.onSuccess || '',
                  checkpointBeforeRun: value === 'ai' || value === 'command'
                    ? (selectedNode.data.checkpointBeforeRun ?? true)
                    : false,
                });
              }}
              options={[
                { value: 'ai', label: 'AI Executor' },
                { value: 'command', label: 'Shell Command' },
                { value: 'human_input', label: 'Human Input Gate' },
                { value: 'human_approval', label: 'Human Approval Gate' },
                { value: 'terminal', label: 'Stop Flow' },
              ]}
            />
          </div>
        </div>
        {(selectedNodeKind === 'human_input' || selectedNodeKind === 'human_approval') && (
          <div>
            <Text className="muted">Approve/Input role</Text>
            <div className="field-control">
              <Select
                value={(selectedNode.data.allowedRoles || [])[0] || undefined}
                options={ROLE_OPTIONS}
                disabled={isReadOnly}
                allowClear
                placeholder="User role to pass gate"
                title="User role to pass gate"
                onChange={(value) => updateSelectedNode({ allowedRoles: value ? [value] : [] })}
              />
            </div>
            <Text type="secondary" style={{ marginTop: 4, display: 'block', fontSize: 12, textAlign: 'right' }}>Tech Approver by default</Text>
          </div>
        )}
        {showExecutionContextEditor && (
          <>
            <Divider />
            <div>
              <Title level={5}>Execution context</Title>
              <Text className="muted">Node input data</Text>
              {executionContextAutoManaged && (
                <Text type="secondary" style={{ display: 'block', marginTop: 4, marginBottom: 8 }}>
                  Auto-managed from upstream AI/Command outputs. You can change only the modifiable flag.
                </Text>
              )}
              <div className="context-list">
                {(selectedNode.data.executionContext || []).map((entry, index) => (
                  <div key={`${entry.type}-${index}`} className="context-row">
                    <div className="context-row-header">
                      <Select
                        value={entry.type}
                        options={EXECUTION_CONTEXT_TYPES}
                        disabled={isReadOnly || executionContextAutoManaged}
                        title="Input context type for the node."
                        onChange={(value) => updateSelectedNodeList(
                          'executionContext',
                          index,
                          { type: value, scope: entry.scope || 'run', transfer_mode: entry.transfer_mode || 'by_ref' }
                        )}
                      />
                      <Button
                        size="small"
                        type="default"
                        danger
                        className="artifact-delete-btn"
                        icon={<DeleteOutlined />}
                        disabled={isReadOnly || executionContextAutoManaged}
                        onClick={() => removeSelectedNodeListItem('executionContext', index)}
                      />
                    </div>
                    {entry.type === 'artifact_ref' && (
                      <div className="context-row-fields">
                        <Select
                          value={entry.scope || 'run'}
                          options={SCOPE_OPTIONS}
                          disabled={isReadOnly || executionContextAutoManaged}
                          title="Artifact lookup scope: run or project."
                          onChange={(value) => updateSelectedNodeList('executionContext', index, {
                            scope: value,
                            node_id: value === 'project' ? undefined : entry.node_id,
                          })}
                        />
                        {selectedNodeKind === 'ai' && (
                          <Select
                            value={entry.transfer_mode || 'by_ref'}
                            options={TRANSFER_MODE_OPTIONS}
                            disabled={isReadOnly}
                            title="How artifacts are transferred into AI context."
                            onChange={(value) => updateSelectedNodeList('executionContext', index, {
                              transfer_mode: value,
                            })}
                          />
                        )}
                        {(entry.scope || 'run') === 'run' && (
                          <Select
                            value={entry.node_id || undefined}
                            options={nodeIdOptions.filter((opt) => opt.value !== selectedNode.id)}
                            placeholder="source-node"
                            disabled={isReadOnly || executionContextAutoManaged}
                            title="Source node of the artifact in the current run."
                            allowClear
                            popupClassName="node-source-select-dropdown"
                            popupMatchSelectWidth
                            getPopupContainer={(trigger) => trigger.parentElement || document.body}
                            onChange={(value) => updateSelectedNodeList('executionContext', index, { node_id: value || '' })}
                          />
                        )}
                        {selectedNodeKind === 'human_input' && (
                          <Select
                            value={entry.modifiable === true ? 'yes' : 'no'}
                            options={MODIFIABLE_OPTIONS}
                            disabled={isReadOnly}
                            title="Whether this input artifact is editable on human_input gate."
                            onChange={(value) => updateSelectedNodeList('executionContext', index, { modifiable: value === 'yes' })}
                          />
                        )}
                        <Input
                          className="context-field-full"
                          value={entry.path || ''}
                          placeholder="file name"
                          disabled={isReadOnly || executionContextAutoManaged}
                          title="Path to the input artifact."
                          onChange={(event) => updateSelectedNodeList('executionContext', index, { path: event.target.value })}
                        />
                      </div>
                    )}
                  </div>
                ))}
                {!executionContextAutoManaged && (
                  <Button
                    type="default"
                    icon={<PlusOutlined />}
                    disabled={isReadOnly}
                    onClick={() =>
                      addSelectedNodeListItem('executionContext', {
                        type: 'artifact_ref',
                        required: true,
                        scope: 'run',
                        path: '',
                        transfer_mode: 'by_ref',
                      })
                    }
                  >
                    Add context
                  </Button>
                )}
              </div>
            </div>
          </>
        )}

        {selectedNodeKind === 'ai' && (
          <>
            <div>
              <Text className="muted">Instruction</Text>
              <div className="field-control">
                <Input.TextArea
                  rows={3}
                  value={selectedNode.data.instruction}
                  disabled={isReadOnly}
                  title="Instruction for the AI node."
                  onChange={(event) => updateSelectedNode({ instruction: event.target.value })}
                />
              </div>
            </div>
            {SHOW_AI_RESPONSE_SCHEMA_EDITOR && (
              <div>
                <Text className="muted">Response schema (optional, JSON)</Text>
                <div className="field-control schema-editor-wrap">
                  <Editor
                    height="120px"
                    defaultLanguage="json"
                    beforeMount={configureMonacoThemes}
                    theme={monacoTheme}
                    value={selectedNode.data.responseSchema || ''}
                    onChange={(value) => updateSelectedNode({ responseSchema: value ?? '' })}
                    options={{
                      readOnly: isReadOnly,
                      minimap: { enabled: false },
                      lineNumbers: 'off',
                      scrollBeyondLastLine: false,
                      folding: false,
                      fontSize: 12,
                      tabSize: 2,
                      automaticLayout: true,
                      wordWrap: 'on',
                      overviewRulerLanes: 0,
                      hideCursorInOverviewRuler: true,
                      scrollbar: { vertical: 'auto', horizontal: 'hidden' },
                    }}
                  />
                </div>
              </div>
            )}
          </>
        )}

        {(selectedNodeKind === 'human_input' || selectedNodeKind === 'human_approval') && (
          <div>
            <Text className="muted">Instruction for gate</Text>
            <div className="field-control">
              <Input.TextArea
                rows={3}
                value={selectedNode.data.instruction}
                disabled={isReadOnly}
                title="Instruction text shown to the user at the human gate step."
                onChange={(event) => updateSelectedNode({ instruction: event.target.value })}
              />
            </div>
          </div>
        )}

        {selectedNodeKind === 'command' && (
          <>
            <Divider />
            <div>
              <Text className="muted">Bash commands</Text>
              <div className="field-control">
                <Input.TextArea
                  rows={4}
                  value={selectedNode.data.instruction}
                  placeholder={'#!/usr/bin/env bash\nset -euo pipefail\necho "Hello"'}
                  disabled={isReadOnly}
                  title="Commands executed by the command node."
                  onChange={(event) => updateSelectedNode({ instruction: event.target.value })}
                />
              </div>
            </div>
          </>
        )}

        {(selectedNodeKind === 'command' || (selectedNodeKind === 'ai' && aiRoutingType === 'static')) && (
          <div>
            <Text className="muted">Save node state before launch</Text>
            <div
              className="field-control"
              style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12 }}
            >
              <div style={{ display: 'grid', gap: 2 }}>
                <Text>Create Git checkpoint before execution</Text>
                <Text type="secondary">
                  Saves a checkpoint before the node starts, so rework can roll back to this state.
                </Text>
              </div>
              <Switch
                checked={!!selectedNode.data.checkpointBeforeRun}
                disabled={isReadOnly}
                checkedChildren="On"
                unCheckedChildren="Off"
                onChange={(checked) => {
                  if (checked || !selectedNode.data.checkpointBeforeRun) {
                    updateSelectedNode({ checkpointBeforeRun: checked });
                    return;
                  }
                  Modal.confirm({
                    title: 'Disable Git checkpoint?',
                    content: 'If disabled, full rework will be impossible because the node will not be able to roll back its state.',
                    okText: 'Disable',
                    okButtonProps: { danger: true },
                    cancelText: 'Cancel',
                    onOk: () => updateSelectedNode({ checkpointBeforeRun: false }),
                  });
                }}
              />
            </div>
          </div>
        )}

        {selectedNodeKind === 'ai' && (
          <>
            <Divider />
            <div>
              <Title level={5}>Retry policy</Title>
              <Text className="muted">Auto-retry on selected errors</Text>
              <div className="field-control" style={{ marginTop: 8 }}>
                <Text className="muted mono">attempts</Text>
                <InputNumber
                  min={1}
                  precision={0}
                  value={selectedNode.data.retryPolicy?.attempts ?? null}
                  disabled={isReadOnly}
                  placeholder="2"
                  style={{ width: '100%' }}
                  onChange={(value) => {
                    if (value === null || value === undefined || Number.isNaN(value)) {
                      updateSelectedNode({ retryPolicy: null });
                      return;
                    }
                    const current = selectedNode.data.retryPolicy || { onErrors: [] };
                    updateSelectedNode({
                      retryPolicy: {
                        ...current,
                        attempts: Number.parseInt(value, 10),
                        onErrors: Array.isArray(current.onErrors) ? current.onErrors : [],
                      },
                    });
                  }}
                />
              </div>
              <div className="field-control" style={{ marginTop: 8 }}>
                <Text className="muted mono">on_errors</Text>
                <Select
                  mode="multiple"
                  value={selectedNode.data.retryPolicy?.onErrors || []}
                  options={retryErrorOptions}
                  optionFilterProp="label"
                  optionLabelProp="label"
                  disabled={isReadOnly}
                  placeholder="Select errors"
                  onChange={(value) => {
                    const normalized = (value || [])
                      .map((item) => String(item || '').trim())
                      .filter((item) => item.length > 0);
                    const current = selectedNode.data.retryPolicy || {};
                    if (normalized.length === 0 && !current.attempts) {
                      updateSelectedNode({ retryPolicy: null });
                      return;
                    }
                    updateSelectedNode({
                      retryPolicy: {
                        attempts: Number.parseInt(current.attempts, 10) || 1,
                        onErrors: normalized,
                      },
                    });
                  }}
                />
                {(selectedNode.data.retryPolicy?.onErrors || []).length > 0 && (
                  <Text type="secondary" style={{ display: 'block', marginTop: 6 }}>
                    {`Selected: ${(selectedNode.data.retryPolicy.onErrors || [])
                      .map((code) => retryErrorLabelByCode.get(code) || 'Unknown error')
                      .join('; ')}`}
                  </Text>
                )}
              </div>
            </div>
            <Divider />
            <div className="linked-block">
              <div className="linked-header">
                <Title level={5}>Linked skills</Title>
                <Text className="muted">AI only</Text>
              </div>
              <Select
                mode="multiple"
                options={skillOptions}
                value={selectedNode.data.skillRefs || []}
                disabled={isReadOnly}
                onChange={(value) => updateSelectedNode({ skillRefs: value })}
                placeholder="Select skills"
              />
              <List
                dataSource={selectedNode.data.skillRefs || []}
                locale={{ emptyText: 'No linked skills' }}
                renderItem={(ref) => {
                  const skill = skillsCatalog.find((item) => item.canonical === ref);
                  const description = skill?.description || '';
                  const snippet = description.length > 80
                    ? `${description.slice(0, 80)}...`
                    : description;
                  return (
                    <List.Item className="linked-item">
                      <div className="linked-rule-row">
                        <span className="mono linked-rule-name">{ref}</span>
                      </div>
                      {snippet && (
                        <Text type="secondary" className="linked-rule-description">
                          {snippet}
                        </Text>
                      )}
                    </List.Item>
                  );
                }}
              />
            </div>
          </>
        )}

        {selectedNodeKind !== 'terminal' && (
          <>
            <Divider />

            <div>
              <Title level={5}>Expected outputs</Title>
              <Text className="muted">Generated artifacts</Text>
              {outputsAutoManaged && (
                <Text type="secondary" style={{ display: 'block', marginTop: 4, marginBottom: 8 }}>
                  Auto-managed from execution_context entries with modifiable=true.
                </Text>
              )}
              <div className="context-list">
                {(selectedNode.data.producedArtifacts || []).map((entry, index) => (
                  <div key={`artifact-${index}`} className="context-row artifact-context-row">
                    <div className="context-row-header">
                      <Text className="muted">Artifact #{index + 1}</Text>
                      <Button
                        size="small"
                        type="default"
                        danger
                        className="artifact-delete-btn"
                        icon={<DeleteOutlined />}
                        disabled={isOutputEditorReadOnly}
                        onClick={() => removeSelectedNodeListItem('producedArtifacts', index)}
                      />
                    </div>
                    <div className="context-row-fields artifact-row-fields">
                      <Select
                        value={entry.scope || 'run'}
                        options={SCOPE_OPTIONS}
                        disabled={isOutputEditorReadOnly}
                        title="Scope where the artifact will be created."
                        onChange={(value) => updateSelectedNodeList('producedArtifacts', index, { scope: value })}
                      />
                      <Input
                        className="context-field-full artifact-path-input"
                        value={entry.path || ''}
                        placeholder="path"
                        disabled={isOutputEditorReadOnly}
                        title="Path of the produced artifact."
                        onChange={(event) =>
                          updateSelectedNodeList('producedArtifacts', index, { path: event.target.value })
                        }
                      />
                    </div>
                  </div>
                ))}
                {!outputsAutoManaged && (
                  <Button
                    type="default"
                    icon={<PlusOutlined />}
                    disabled={isOutputEditorReadOnly}
                    onClick={() => addSelectedNodeListItem('producedArtifacts', {
                      path: '',
                      required: true,
                      scope: 'run',
                    })}
                  >
                    Add artifact
                  </Button>
                )}
              </div>

              {SHOW_EXPECTED_CHANGES_EDITOR && (
                <>
                  <Text className="muted" style={{ marginTop: 12 }}>Expected changes</Text>
                  <div className="context-list">
                    {(selectedNode.data.expectedMutations || []).map((entry, index) => (
                      <div key={`mutation-${index}`} className="mutation-row">
                        <Select
                          value={entry.scope || 'project'}
                          options={SCOPE_OPTIONS}
                          disabled={isReadOnly}
                          title="Scope where the expected change should happen."
                          onChange={(value) => updateSelectedNodeList('expectedMutations', index, { scope: value })}
                        />
                        <Input
                          value={entry.path || ''}
                          placeholder="path"
                          disabled={isReadOnly}
                          title="Path of the file that must be changed."
                          onChange={(event) => updateSelectedNodeList('expectedMutations', index, { path: event.target.value })}
                        />
                        <Button
                          size="small"
                          type="default"
                          danger
                          icon={<DeleteOutlined />}
                          disabled={isReadOnly}
                          onClick={() => removeSelectedNodeListItem('expectedMutations', index)}
                        />
                      </div>
                    ))}
                    <Button
                      type="default"
                      icon={<PlusOutlined />}
                      disabled={isReadOnly}
                      onClick={() => addSelectedNodeListItem('expectedMutations', { path: '', required: true, scope: 'project' })}
                    >
                      Add change
                    </Button>
                  </div>
                </>
              )}
            </div>

            {selectedNodeKind === 'ai' && (
              <>
                <Divider />
                <div>
                  <Text className="muted">Routing type</Text>
                  <div className="field-control">
                    <Select
                      value={aiRoutingType}
                      disabled={isReadOnly}
                      options={[
                        { value: 'static', label: 'static' },
                        { value: 'dynamic', label: 'dynamic' },
                      ]}
                      onChange={(value) => {
                        if (value === 'dynamic') {
                          updateSelectedNode({
                            routingType: 'dynamic',
                            checkpointBeforeRun: false,
                            customHandlers: Array.isArray(selectedNode.data.customHandlers)
                              ? selectedNode.data.customHandlers
                              : [],
                          });
                          return;
                        }
                        updateSelectedNode({
                          routingType: 'static',
                          onSuccess: selectedNode.data.onSuccess || '',
                        });
                      }}
                    />
                  </div>
                </div>
                {aiRoutingType === 'dynamic' && (
                  <div>
                    <Text className="muted">Dynamic handlers</Text>
                    <Text type="secondary" style={{ display: 'block', marginTop: 4, marginBottom: 8 }}>
                      Add custom `on_*` handlers used by route from step-summary.
                    </Text>
                    <div className="context-list">
                      {dynamicAiHandlers.map((handler, index) => {
                        const normalizedName = normalizeCustomHandlerName(handler?.name);
                        const isReserved = AI_CUSTOM_HANDLER_RESERVED_NAMES.has(normalizedName);
                        return (
                          <div key={`custom-handler-${index}`} className="context-row">
                            <div className="context-row-header">
                              <Text className="muted">Handler #{index + 1}</Text>
                              <Button
                                size="small"
                                type="default"
                                danger
                                className="artifact-delete-btn"
                                icon={<DeleteOutlined />}
                                disabled={isReadOnly}
                                onClick={() => removeSelectedNodeListItem('customHandlers', index)}
                              />
                            </div>
                            <div className="context-row-fields">
                              <Input
                                value={handler?.name || ''}
                                disabled={isReadOnly}
                                placeholder="on_rework"
                                title="Custom route name, e.g. on_rework"
                                status={isReserved ? 'error' : ''}
                                onChange={(event) => upsertAiCustomHandler(index, { name: event.target.value })}
                                onBlur={(event) => {
                                  const value = normalizeCustomHandlerName(event.target.value);
                                  upsertAiCustomHandler(index, { name: value });
                                }}
                              />
                              {isReserved && (
                                <Text type="danger">System handler name is not allowed for dynamic routes.</Text>
                              )}
                              <Select
                                value={handler?.transition || undefined}
                                disabled={isReadOnly}
                                allowClear
                                options={nodeIdOptions}
                                placeholder="Select transition target"
                                onChange={(value) => upsertAiCustomHandler(index, { transition: value || '' })}
                              />
                              <InputNumber
                                min={1}
                                step={1}
                                precision={0}
                                value={handler?.maxLoopCount ?? null}
                                disabled={isReadOnly}
                                style={{ width: '100%' }}
                                placeholder="max_loop_count (optional)"
                                onChange={(value) => {
                                  const normalized = Number.isInteger(value) && value > 0 ? value : null;
                                  upsertAiCustomHandler(index, { maxLoopCount: normalized });
                                }}
                              />
                              {isAiTargetNode(handler?.transition) && (
                                <Select
                                  value={handler?.sessionPolicy || undefined}
                                  disabled={isReadOnly}
                                  allowClear
                                  options={SESSION_POLICY_OPTIONS}
                                  placeholder="session_policy (optional)"
                                  onChange={(value) => upsertAiCustomHandler(index, { sessionPolicy: value || '' })}
                                />
                              )}
                            </div>
                          </div>
                        );
                      })}
                      <Button
                        type="default"
                        icon={<PlusOutlined />}
                        disabled={isReadOnly}
                        onClick={addAiCustomHandler}
                      >
                        Add handler
                      </Button>
                    </div>
                  </div>
                )}
              </>
            )}

            <Divider />

            <div>
              <Title level={5}>Transitions</Title>
              {(selectedNodeKind === 'ai' || selectedNodeKind === 'command') && (
                <>
                  {(selectedNodeKind === 'command' || aiRoutingType === 'static') && (
                    <div className="transition-block">
                      <Text className="muted mono">on_success</Text>
                      <div className="field-control">
                        <Select
                          value={selectedNode.data.onSuccess || undefined}
                          disabled={isReadOnly}
                          allowClear
                          options={nodeIdOptions}
                          placeholder="Select node"
                          title="Transition node on success."
                          onChange={(value) => updateSelectedNode({ onSuccess: value || '' })}
                        />
                      </div>
                    </div>
                  )}
                  {selectedNodeKind === 'ai' && aiRoutingType === 'dynamic' && (
                    <>
                      <div className="transition-block">
                        <Text className="muted mono">on_success</Text>
                        <div className="field-control">
                          <Select
                            value={selectedNode.data.onSuccess || undefined}
                            disabled={isReadOnly}
                            allowClear
                            options={nodeIdOptions}
                            placeholder="Select node"
                            title="Transition node when route=on_success."
                            onChange={(value) => updateSelectedNode({ onSuccess: value || '' })}
                          />
                        </div>
                      </div>
                      <div className="transition-block">
                        <Text className="muted mono">on_rework</Text>
                        <div className="field-control">
                          <Select
                            value={(selectedNode.data.onRework || DEFAULT_REWORK).transition || undefined}
                            disabled={isReadOnly}
                            allowClear
                            options={nodeIdOptions}
                            placeholder="Select node"
                            title="Transition node when route=on_rework."
                            onChange={(value) => {
                              const current = selectedNode.data.onRework || DEFAULT_REWORK;
                              updateSelectedNode({
                                onRework: {
                                  ...current,
                                  transition: value || '',
                                },
                              });
                            }}
                          />
                        </div>
                        <div className="field-control" style={{ marginTop: 8 }}>
                          <InputNumber
                            min={1}
                            precision={0}
                            value={(selectedNode.data.onRework || DEFAULT_REWORK).maxLoopCount ?? null}
                            disabled={isReadOnly}
                            style={{ width: '100%' }}
                            placeholder="max_loop_count (optional)"
                            onChange={(value) => {
                              const normalized = Number.isInteger(value) && value > 0 ? value : null;
                              const current = selectedNode.data.onRework || DEFAULT_REWORK;
                              updateSelectedNode({
                                onRework: {
                                  ...current,
                                  maxLoopCount: normalized,
                                },
                              });
                            }}
                          />
                        </div>
                      </div>
                      <Text type="secondary">Additional dynamic routes can be configured in the Dynamic handlers section.</Text>
                    </>
                  )}
                </>
              )}
              {selectedNodeKind === 'human_input' && (
                <>
                  <div className="transition-block">
                    <Text className="muted mono">on_submit</Text>
                    <div className="field-control">
                      <Select
                        value={selectedNode.data.onSubmit || undefined}
                        disabled={isReadOnly}
                        allowClear
                        options={nodeIdOptions}
                        placeholder="Select node"
                        title="Transition node after user input."
                        onChange={(value) => updateSelectedNode({ onSubmit: value || '' })}
                      />
                    </div>
                  </div>
                  <div className="transition-block">
                    <Text className="muted mono">on_rework</Text>
                    <div className="field-control">
                      <Select
                        value={(selectedNode.data.onRework || DEFAULT_REWORK).transition || undefined}
                        disabled={isReadOnly}
                        allowClear
                        options={nodeIdOptions}
                        placeholder="Select node"
                        title="Transition node on rework."
                        onChange={(value) => {
                          const current = selectedNode.data.onRework || DEFAULT_REWORK;
                          updateSelectedNode({
                            onRework: {
                              ...current,
                              transition: value || '',
                            },
                          });
                        }}
                      />
                    </div>
                  </div>
                </>
              )}
              {selectedNodeKind === 'human_approval' && (
                <>
                  <div className="transition-block">
                    <Text className="muted mono">on_approve</Text>
                    <div className="field-control">
                      <Select
                        value={selectedNode.data.onApprove || undefined}
                        disabled={isReadOnly}
                        allowClear
                        options={nodeIdOptions}
                        placeholder="Select node"
                        title="Transition node after approve."
                        onChange={(value) => updateSelectedNode({ onApprove: value || '' })}
                      />
                    </div>
                  </div>
                  <div className="transition-block">
                    <Text className="muted mono">on_rework</Text>
                    <div className="field-control">
                      <Select
                        value={(selectedNode.data.onRework || DEFAULT_REWORK).transition || undefined}
                        disabled={isReadOnly}
                        allowClear
                        options={nodeIdOptions}
                        placeholder="Select node"
                        title="Transition node on rework."
                        onChange={(value) => {
                          const current = selectedNode.data.onRework || DEFAULT_REWORK;
                          updateSelectedNode({
                            onRework: {
                              ...current,
                              transition: value || '',
                            },
                          });
                        }}
                      />
                    </div>
                    <div
                      className="field-control"
                      style={{ marginTop: 8, display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12 }}
                    >
                      <Text type="secondary">Rework transition target for this gate.</Text>
                    </div>
                  </div>
                </>
              )}
            </div>
          </>
        )}
      </div>
    </Card>
  );
}
