import { useEffect, useRef, useState } from 'react';
import { Background, Controls, ReactFlow } from 'reactflow';
import 'reactflow/dist/style.css';
import { Button, Card, Collapse, Dropdown, List, Modal, Select, Space, Typography } from 'antd';
import {
  BugOutlined,
  CompressOutlined,
  DownOutlined,
  ExpandOutlined,
  EyeInvisibleOutlined,
  EyeOutlined,
} from '@ant-design/icons';
import { useLocation, useNavigate, useParams } from 'react-router-dom';
import Editor from '@monaco-editor/react';
import HeaderActionsPortal from '../components/HeaderActionsPortal.jsx';
import { FlowDirectionToggle } from '../components/flow/FlowDirectionToggle.jsx';
import { edgeTypes } from '../components/flow/FlowEdge.jsx';
import { nodeTypes } from '../components/flow/FlowNode.jsx';
import { FlowMetaPanel, FlowVersionPanel } from '../components/flow/FlowMetaPanel.jsx';
import { NodeEditPanel } from '../components/flow/NodeEditPanel.jsx';
import { FlowNodeLibrary } from '../components/flow/FlowNodeLibrary.jsx';
import { FlowOutline } from '../components/flow/FlowOutline.jsx';
import { useFlowEditor } from '../hooks/useFlowEditor.js';
import { useFullscreen } from '../hooks/useFullscreen.js';
import { configureMonacoThemes } from '../utils/monacoTheme.js';
import { findFlowYamlNodeIdAtOffset } from '../utils/flowSerializer.js';

const { Text } = Typography;

const NODE_TYPE_OPTIONS = [
  { key: 'ai', label: 'AI Executor' },
  { key: 'command', label: 'Shell Command' },
  { key: 'human_input', label: 'Human Input Gate' },
  { key: 'human_approval', label: 'Human Approval Gate' },
  { key: 'terminal', label: 'Stop Flow' },
];

const PANEL_OPTIONS = [
  { key: 'library', label: 'Flow' },
  { key: 'inspector', label: 'Inspector' },
  { key: 'validation', label: 'Problems' },
];

const YAML_VIEW_OPTIONS = {
  minimap: { enabled: false },
  scrollBeyondLastLine: false,
  automaticLayout: true,
  wordWrap: 'on',
  fontFamily: "'Monaco', 'Menlo', 'Ubuntu Mono', 'Consolas', 'source-code-pro', monospace",
  fontSize: 13,
  lineHeight: 20,
  tabSize: 2,
  insertSpaces: true,
};
const YAML_AUTO_APPLY_DELAY_MS = 900;

function FlowWorkspacePanel({ title, onHide, className = '', children }) {
  return (
    <Card className={`flow-workspace-panel ${className}`} aria-label={`${title} panel`}>
      <div className="flow-debugger-panel-head">
        <Text strong style={{ fontSize: 12 }}>{title}</Text>
        <Button
          className="flow-debugger-hide-btn"
          type="text"
          size="small"
          icon={<EyeInvisibleOutlined />}
          onClick={onHide}
          title={`Hide ${title.toLowerCase()} panel`}
          aria-label={`Hide ${title.toLowerCase()} panel`}
        />
      </div>
      <div className="flow-workspace-panel-body">{children}</div>
    </Card>
  );
}

export default function FlowEditor() {
  const { flowId } = useParams();
  const location = useLocation();
  const navigate = useNavigate();
  const isCreateMode = flowId === 'create' || location.pathname.endsWith('/flows/create');
  const [startedInCreateMode] = useState(isCreateMode);
  const editor = useFlowEditor({ flowId, isCreateMode });

  const {
    flowMeta, nodes, edges, onNodesChange,
    showYaml, setShowYaml,
    rawFlowYaml,
    selectedNode, selectedNodeId, setSelectedNodeId,
    isReadOnly, isEditing, setIsEditing,
    flowWrapperRef, flowInstance, setFlowInstance,
    contextMenu, setContextMenu,
    pendingConnection, setPendingConnection,
    routeOptions, routeChoice, setRouteChoice,
    publishDialogOpen, setPublishDialogOpen,
    publishVariant, setPublishVariant,
    graphDirection, setGraphDirection,
    publishLabel, releaseLabel,
    flowVersionLabel,
    validationErrors,
    monacoTheme,
    canEditCurrentDraft,
    canManageCatalog,
    nextDraftVersion, currentStatus, draftForMajor,
    getRouteOptions, applyConnection, removeConnection,
    addNode, removeNodeById,
    saveFlow, openPublishDialog, confirmPublish,
    startDraftFromPublished,
    beginEditDraft,
    cancelEdit,
    importFlowYaml,
  } = editor;

  const [yamlEditorValue, setYamlEditorValue] = useState('');
  const [visiblePanels, setVisiblePanels] = useState(PANEL_OPTIONS.map(({ key }) => key));
  const [problemsExpanded, setProblemsExpanded] = useState(false);
  const canvasCardRef = useRef(null);
  const yamlAutoApplyTimerRef = useRef(null);
  const yamlSyncFromNodesTimerRef = useRef(null);
  const yamlDirtyRef = useRef(false);
  const yamlAppliedFromEditorRef = useRef(false);
  const yamlShortcutStateRef = useRef({
    showYaml: false,
    isEditing: false,
    isReadOnly: true,
    importFlowYaml: null,
    nodeIds: new Set(),
  });
  const debugFlowTarget = flowMeta.canonicalName || flowMeta.flowId;
  const normalizedCurrentStatus = String(currentStatus || '').toLowerCase();
  const publishActionLabel = flowMeta.scope === 'organization'
    ? 'Publish to remote git'
    : 'Publish to local catalog';
  const problemCount = validationErrors.length;
  const problemsLabel = `${problemCount} ${problemCount === 1 ? 'problem' : 'problems'}`;
  const canShowDebugRun = debugFlowTarget
    && !isCreateMode
    && !startedInCreateMode
    && normalizedCurrentStatus !== 'published'
    && normalizedCurrentStatus !== 'draft';
  const [isCanvasFullscreen, toggleCanvasFullscreen] = useFullscreen(canvasCardRef);
  const flowCanvasKey = `${graphDirection}-${nodes[0]?.data?.edgeDirection || 'none'}`;
  const isPanelVisible = (key) => visiblePanels.includes(key);
  const togglePanel = (key) => {
    setVisiblePanels((current) => (
      current.includes(key)
        ? current.filter((item) => item !== key)
        : [...current, key]
    ));
  };
  const viewsMenu = {
    items: PANEL_OPTIONS.map(({ key, label }) => {
      const isVisible = isPanelVisible(key);
      return {
        key,
        icon: isVisible ? <EyeOutlined /> : <EyeInvisibleOutlined />,
        label: (
          <span className={`flow-debugger-view-menu-label ${isVisible ? 'is-visible' : 'is-hidden'}`}>
            {label}
          </span>
        ),
      };
    }),
    onClick: ({ key }) => togglePanel(key),
  };

  const handleOutlineSelect = (nodeId) => {
    setSelectedNodeId(nodeId);
    setContextMenu(null);
  };

  const clearYamlAutoApplyTimer = () => {
    if (yamlAutoApplyTimerRef.current) {
      clearTimeout(yamlAutoApplyTimerRef.current);
      yamlAutoApplyTimerRef.current = null;
    }
  };

  const applyYamlEditorValue = (value, { silent = false, preservePositionsIfStructureUnchanged = false } = {}) => {
    const shortcutState = yamlShortcutStateRef.current;
    if (!shortcutState.showYaml || !shortcutState.isEditing || shortcutState.isReadOnly) {
      return false;
    }
    const ok = shortcutState.importFlowYaml?.(value, {
      silent,
      preserveSelectedNodeId: true,
      preservePositionsIfStructureUnchanged,
    });
    if (ok) {
      yamlDirtyRef.current = false;
      yamlAppliedFromEditorRef.current = true;
    }
    return !!ok;
  };

  const handleApplyYaml = (value = yamlEditorValue) => {
    clearYamlAutoApplyTimer();
    return applyYamlEditorValue(value, { silent: false });
  };

  const scheduleYamlAutoApply = (value) => {
    clearYamlAutoApplyTimer();
    const shortcutState = yamlShortcutStateRef.current;
    if (!shortcutState.showYaml || !shortcutState.isEditing || shortcutState.isReadOnly) {
      return;
    }
    yamlAutoApplyTimerRef.current = setTimeout(() => {
      yamlAutoApplyTimerRef.current = null;
      // Silent auto-apply always lands text edits (title/description/instruction) into
      // nodes/flowMeta so the inspector stays live; it only skips the dagre relayout
      // (keeps current node positions) when the graph structure hasn't actually changed.
      applyYamlEditorValue(value, { silent: true, preservePositionsIfStructureUnchanged: true });
    }, YAML_AUTO_APPLY_DELAY_MS);
  };

  const handleYamlEditorChange = (value) => {
    const nextValue = value ?? '';
    yamlDirtyRef.current = true;
    yamlAppliedFromEditorRef.current = false;
    setYamlEditorValue(nextValue);
    scheduleYamlAutoApply(nextValue);
  };

  const handleCancelEditing = () => {
    Modal.confirm({
      title: 'Cancel editing?',
      content: isCreateMode
        ? 'Unsaved changes will be discarded.'
        : 'Unsaved changes will be discarded and the saved flow version will be restored.',
      okText: 'Discard changes',
      okButtonProps: { danger: true },
      cancelText: 'Keep editing',
      onOk: cancelEdit,
    });
  };

  const handleYamlEditorMount = (monacoEditor, monaco) => {
    monacoEditor.addCommand(monaco.KeyMod.CtrlCmd | monaco.KeyCode.KeyS, async () => {
      const nextValue = monacoEditor.getValue();
      setYamlEditorValue(nextValue);
      const applied = handleApplyYaml(nextValue);
      if (applied) {
        await saveFlow({ publish: false, flowYamlOverride: nextValue });
      }
    });
    monacoEditor.onDidChangeCursorPosition((event) => {
      const model = monacoEditor.getModel();
      if (!model || !event?.position) {
        return;
      }
      const offset = model.getOffsetAt(event.position);
      const nodeId = findFlowYamlNodeIdAtOffset(monacoEditor.getValue(), offset);
      const shortcutState = yamlShortcutStateRef.current;
      if (!nodeId || !shortcutState.nodeIds.has(nodeId)) {
        return;
      }
      setSelectedNodeId(nodeId);
      setContextMenu(null);
    });
  };

  const syncYamlEditorFromNodes = () => {
    if (!showYaml) {
      return;
    }
    if (yamlDirtyRef.current) {
      return;
    }
    if (yamlAppliedFromEditorRef.current) {
      yamlAppliedFromEditorRef.current = false;
      return;
    }
    const viewYaml = isEditing
      ? editor.buildFlowYaml()
      : (rawFlowYaml || editor.buildFlowYaml());
    setYamlEditorValue((current) => (current === viewYaml ? current : viewYaml));
  };

  const clearYamlSyncFromNodesTimer = () => {
    if (yamlSyncFromNodesTimerRef.current) {
      clearTimeout(yamlSyncFromNodesTimerRef.current);
      yamlSyncFromNodesTimerRef.current = null;
    }
  };

  // Mode/view changes (opening the YAML tab, entering edit mode, loading a version) are not
  // continuous typing — reflect them immediately instead of waiting out the debounce below.
  useEffect(() => {
    clearYamlSyncFromNodesTimer();
    syncYamlEditorFromNodes();
  }, [showYaml, isEditing, rawFlowYaml]);

  // Inspector edits land in `nodes`/`flowMeta` on every keystroke; debounce the same
  // YAML_AUTO_APPLY_DELAY_MS as the YAML->nodes direction so the YAML view (and the
  // Monaco re-render/re-tokenize it triggers) only refreshes once typing pauses.
  useEffect(() => {
    if (!showYaml) {
      return;
    }
    clearYamlSyncFromNodesTimer();
    yamlSyncFromNodesTimerRef.current = setTimeout(() => {
      yamlSyncFromNodesTimerRef.current = null;
      syncYamlEditorFromNodes();
    }, YAML_AUTO_APPLY_DELAY_MS);
  }, [nodes, flowMeta]);

  useEffect(() => () => {
    clearYamlAutoApplyTimer();
    clearYamlSyncFromNodesTimer();
  }, []);

  useEffect(() => {
    yamlShortcutStateRef.current = {
      showYaml,
      isEditing,
      isReadOnly,
      importFlowYaml,
      nodeIds: new Set(nodes.map((node) => node.id)),
    };
  }, [showYaml, isEditing, isReadOnly, importFlowYaml, nodes]);


  return (
    <div className={`flow-editor-page${flowMeta.scope === 'team' ? ' team-scope-page' : ''}`}>
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Space>
            {canManageCatalog && !isEditing && (
              currentStatus === 'draft' ? (
                <>
                  <Button type="default" onClick={beginEditDraft} disabled={!canEditCurrentDraft}>
                    Edit
                  </Button>
                  {flowMeta.scope === 'team' ? (
                    <Button
                      color="primary"
                      variant="outlined"
                      disabled={!canEditCurrentDraft}
                      onClick={async () => {
                        const ok = await saveFlow({ publish: true });
                        if (ok) setIsEditing(false);
                      }}
                    >
                      {publishActionLabel}
                    </Button>
                  ) : (
                    <Button color="primary" variant="outlined" onClick={openPublishDialog} disabled={!canEditCurrentDraft}>
                      {publishActionLabel}
                    </Button>
                  )}
                </>
              ) : !draftForMajor ? (
                <Button type="primary" onClick={startDraftFromPublished}>
                  {`Create new version ${nextDraftVersion}`}
                </Button>
              ) : null
            )}
            {canManageCatalog && isEditing && (
              <>
                <Button onClick={handleCancelEditing}>
                  Cancel
                </Button>
                <Button
                  type="primary"
                  disabled={currentStatus === 'draft' && !canEditCurrentDraft}
                  onClick={async () => {
                    const ok = await saveFlow({ publish: false });
                    if (ok) {
                      setIsEditing(false);
                    }
                  }}
                >
                  Save
                </Button>
              </>
            )}
            {canShowDebugRun && (
              <Button
                type="default"
                icon={<BugOutlined />}
                onClick={() => navigate(`/flow-debug?flowId=${encodeURIComponent(debugFlowTarget)}`)}
                disabled={isEditing}
              >
                Debug run
              </Button>
            )}
            <Dropdown trigger={['click']} menu={viewsMenu}>
              <Button>Views <DownOutlined /></Button>
            </Dropdown>
          </Space>
        </div>
      </HeaderActionsPortal>

      <div className="flow-editor-workspace">
        {isPanelVisible('library') && (
          <aside className="flow-editor-left-column">
            <FlowWorkspacePanel
              title="Flow"
              className="flow-workspace-panel--library"
              onHide={() => togglePanel('library')}
            >
              <Collapse
                accordion
                className="flow-workspace-collapse"
                defaultActiveKey={isCreateMode ? 'flow-settings' : 'version-settings'}
                items={[
                  {
                    key: 'flow-settings',
                    label: 'Flow settings',
                    children: <FlowMetaPanel editor={editor} />,
                  },
                  {
                    key: 'version-settings',
                    label: 'Version settings',
                    children: <FlowVersionPanel editor={editor} />,
                  },
                  {
                    key: 'outline',
                    label: 'Outline',
                    children: (
                      <FlowOutline
                        nodes={nodes}
                        selectedNodeId={selectedNodeId}
                        onSelectNode={handleOutlineSelect}
                      />
                    ),
                  },
                  {
                    key: 'node-library',
                    label: 'Node library',
                    children: <FlowNodeLibrary disabled={isReadOnly} onAddNode={addNode} />,
                  },
                ]}
              />
            </FlowWorkspacePanel>
          </aside>
        )}

        <section
          ref={canvasCardRef}
          className={`flow-editor-center-column flow-canvas-card-shell${isCanvasFullscreen ? ' is-fullscreen' : ''}`}
          aria-label="Flow canvas workspace"
        >
          <Card className="flow-editor-center-card flow-canvas-card">
            <div className="flow-debugger-panel-head flow-editor-center-head">
              <div className="flow-editor-center-title">
                <Text strong style={{ fontSize: 12 }}>Flow</Text>
                <span className="mono">{flowMeta.flowId || 'new-flow'}@{flowVersionLabel}</span>
              </div>
              <Space size={4}>
                {!showYaml && (
                  <FlowDirectionToggle direction={graphDirection} onChange={setGraphDirection} />
                )}
                <Button
                  className="flow-debugger-hide-btn"
                  type="text"
                  size="small"
                  icon={isCanvasFullscreen ? <CompressOutlined /> : <ExpandOutlined />}
                  onClick={toggleCanvasFullscreen}
                  title={isCanvasFullscreen ? 'Exit fullscreen' : 'Fullscreen'}
                  aria-label={isCanvasFullscreen ? 'Exit fullscreen for flow panel' : 'Fullscreen flow panel'}
                />
              </Space>
            </div>
            <div className="flow-editor-center-tabs" role="tablist" aria-label="Flow views">
              <button
                type="button"
                role="tab"
                aria-selected={!showYaml}
                className={`flow-editor-center-tab${!showYaml ? ' is-active' : ''}`}
                onClick={() => setShowYaml(false)}
              >
                Graph
              </button>
              <button
                type="button"
                role="tab"
                aria-selected={showYaml}
                className={`flow-editor-center-tab${showYaml ? ' is-active' : ''}`}
                onClick={() => setShowYaml(true)}
              >
                YAML
              </button>
            </div>
            <div className="flow-canvas" ref={flowWrapperRef}>
              {showYaml ? (
                <Editor
                  height="100%"
                  language="yaml"
                  beforeMount={configureMonacoThemes}
                  onMount={handleYamlEditorMount}
                  theme={monacoTheme}
                  value={yamlEditorValue}
                  onChange={handleYamlEditorChange}
                  options={{ ...YAML_VIEW_OPTIONS, readOnly: isReadOnly }}
                />
              ) : (
                <>
                  <ReactFlow
                    key={flowCanvasKey}
                    nodes={nodes}
                    edges={edges}
                    edgeTypes={edgeTypes}
                    onNodesChange={onNodesChange}
                    onEdgesChange={(changes) => {
                      if (isReadOnly) {
                        return;
                      }
                      changes
                        .filter((change) => change.type === 'remove')
                        .forEach((change) => {
                          const removedEdge = edges.find((edge) => edge.id === change.id);
                          if (removedEdge) {
                            removeConnection(removedEdge);
                          }
                        });
                    }}
                    onConnect={(connection) => {
                      if (isReadOnly) {
                        return;
                      }
                      if (!connection.source || !connection.target) {
                        return;
                      }
                      const sourceNode = nodes.find((node) => node.id === connection.source);
                      const options = getRouteOptions(sourceNode);
                      if (options.length === 0) {
                        return;
                      }
                      if (options.length === 1) {
                        applyConnection(connection.source, connection.target, options[0].value);
                        return;
                      }
                      setPendingConnection({
                        source: connection.source,
                        target: connection.target,
                      });
                      editor.setRouteOptions(options);
                      setRouteChoice(options[0]?.value || null);
                    }}
                    nodeTypes={nodeTypes}
                    nodesDraggable={!isReadOnly}
                    nodesConnectable={!isReadOnly}
                    fitView
                    onInit={setFlowInstance}
                    onNodeClick={(_, node) => {
                      setSelectedNodeId(node.id);
                      setContextMenu(null);
                    }}
                    onPaneClick={() => {
                      setSelectedNodeId(null);
                      setContextMenu(null);
                    }}
                    onPaneContextMenu={(event) => {
                      if (isReadOnly) {
                        return;
                      }
                      event.preventDefault();
                      setContextMenu({
                        x: event.clientX,
                        y: event.clientY,
                        type: 'pane',
                      });
                    }}
                    onNodeContextMenu={(event, node) => {
                      if (isReadOnly) {
                        return;
                      }
                      event.preventDefault();
                      setSelectedNodeId(node.id);
                      setContextMenu({
                        x: event.clientX,
                        y: event.clientY,
                        type: 'node',
                        nodeId: node.id,
                      });
                    }}
                    proOptions={{ hideAttribution: true }}
                  >
                    <Background gap={20} color="#e2e8f0" />
                    <Controls />
                  </ReactFlow>
                </>
              )}
              {contextMenu && (
                <div
                  className="flow-context-menu"
                  style={{ top: contextMenu.y, left: contextMenu.x }}
                  onMouseDown={(event) => event.stopPropagation()}
                >
                  <div className="flow-context-title">Add node</div>
                  <div className="flow-context-section">
                    {NODE_TYPE_OPTIONS.map((option) => (
                      <Button
                        key={option.key}
                        type="default"
                        className="flow-context-add-btn"
                        onClick={() => {
                          if (flowInstance && flowWrapperRef.current) {
                            const bounds = flowWrapperRef.current.getBoundingClientRect();
                            const position = flowInstance.project({
                              x: contextMenu.x - bounds.left,
                              y: contextMenu.y - bounds.top,
                            });
                            addNode(option.key, position);
                          } else {
                            addNode(option.key);
                          }
                          setContextMenu(null);
                        }}
                      >
                        {option.label}
                      </Button>
                    ))}
                  </div>
                  {selectedNodeId && (
                    <>
                      <div className="flow-context-divider" />
                      <Button
                        danger
                        type="default"
                        onClick={() => {
                          const targetId = contextMenu.nodeId || selectedNodeId;
                          setContextMenu(null);
                          Modal.confirm({
                            title: 'Delete node?',
                            content: `Node ${targetId} will be removed with its links.`,
                            okText: 'Delete',
                            cancelText: 'Cancel',
                            okButtonProps: { danger: true },
                            onOk: () => removeNodeById(targetId),
                          });
                        }}
                      >
                        Delete node
                      </Button>
                    </>
                  )}
                </div>
              )}
            </div>
          </Card>
          {isPanelVisible('validation') && (
            <section
              className={`flow-problems${problemsExpanded ? ' is-expanded' : ''}`}
              aria-label="Problems"
            >
              <button
                type="button"
                className="flow-problems-bar"
                aria-label={`${problemsExpanded ? 'Collapse' : 'Expand'} Problems`}
                aria-expanded={problemsExpanded}
                onClick={() => setProblemsExpanded((value) => !value)}
              >
                <span className="flow-problems-title">Problems</span>
                <span className={problemCount ? 'has-errors' : 'is-valid'}>{problemsLabel}</span>
              </button>
              {problemsExpanded && (
                <div className="flow-problems-body">
                  {problemCount === 0 ? (
                    <div className="flow-validation-success">No validation errors found.</div>
                  ) : (
                    <List
                      className="flow-validation-list"
                      dataSource={validationErrors}
                      renderItem={(item) => <List.Item className="card-muted">{item}</List.Item>}
                    />
                  )}
                </div>
              )}
            </section>
          )}
        </section>

        {isPanelVisible('inspector') && (
          <aside className="flow-editor-right-column">
            <FlowWorkspacePanel
              title="Inspector"
              className="flow-workspace-panel--inspector"
              onHide={() => togglePanel('inspector')}
            >
              {!selectedNode ? (
                <div className="flow-panel-empty">Select a node to inspect its configuration.</div>
              ) : (
                <NodeEditPanel editor={editor} />
              )}
            </FlowWorkspacePanel>
          </aside>
        )}
      </div>

      <Modal
        title="Request publication"
        open={publishDialogOpen}
        onCancel={() => setPublishDialogOpen(false)}
        onOk={confirmPublish}
        okText="Request"
        cancelText="Cancel"
      >
        <div className="dialog-form-stack">
          <div className="dialog-field">
            <Text className="muted">Version strategy</Text>
            <Select
              className="dialog-input"
              value={publishVariant}
              onChange={setPublishVariant}
              options={[
                { value: 'minor', label: publishLabel },
                { value: 'major', label: releaseLabel },
              ]}
            />
          </div>
        </div>
      </Modal>
      <Modal
        open={!!pendingConnection}
        title="Select link type"
        okText="Apply"
        cancelText="Cancel"
        onCancel={() => setPendingConnection(null)}
        onOk={() => {
          if (pendingConnection?.source && pendingConnection?.target && routeChoice) {
            applyConnection(pendingConnection.source, pendingConnection.target, routeChoice);
          }
          setPendingConnection(null);
        }}
      >
        <Select
          value={routeChoice}
          onChange={(value) => setRouteChoice(value)}
          options={routeOptions}
          className="dialog-input"
        />
      </Modal>
    </div>
  );
}
