import { useEffect, useRef, useState } from 'react';
import { Background, Controls, ReactFlow } from 'reactflow';
import 'reactflow/dist/style.css';
import { Button, Card, List, Modal, Select, Space, Typography } from 'antd';
import { BugOutlined, CompressOutlined, ExpandOutlined } from '@ant-design/icons';
import { useLocation, useNavigate, useParams } from 'react-router-dom';
import Editor from '@monaco-editor/react';
import HeaderActionsPortal from '../components/HeaderActionsPortal.jsx';
import { FlowDirectionToggle } from '../components/flow/FlowDirectionToggle.jsx';
import { edgeTypes } from '../components/flow/FlowEdge.jsx';
import { nodeTypes } from '../components/flow/FlowNode.jsx';
import { FlowMetaPanel } from '../components/flow/FlowMetaPanel.jsx';
import { NodeEditPanel } from '../components/flow/NodeEditPanel.jsx';
import { useFlowEditor } from '../hooks/useFlowEditor.js';
import { useFullscreen } from '../hooks/useFullscreen.js';
import { configureMonacoThemes } from '../utils/monacoTheme.js';

const { Title, Text } = Typography;

const NODE_TYPE_OPTIONS = [
  { key: 'ai', label: 'AI Executor' },
  { key: 'command', label: 'Shell Command' },
  { key: 'human_input', label: 'Human Input Gate' },
  { key: 'human_approval', label: 'Human Approval Gate' },
  { key: 'terminal', label: 'Stop Flow' },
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
    canEditCurrentDraft, canDeleteDraft,
    canManageCatalog,
    nextDraftVersion, currentStatus,
    getRouteOptions, applyConnection, removeConnection,
    addNode, removeNodeById,
    saveFlow, openPublishDialog, deleteCurrentDraft, confirmPublish,
    startDraftFromPublished,
    beginEditDraft,
    importFlowYaml,
  } = editor;

  const [yamlEditorValue, setYamlEditorValue] = useState('');
  const canvasCardRef = useRef(null);
  const debugFlowTarget = flowMeta.canonicalName || flowMeta.flowId;
  const normalizedCurrentStatus = String(currentStatus || '').toLowerCase();
  const canShowDebugRun = debugFlowTarget
    && !isCreateMode
    && !startedInCreateMode
    && normalizedCurrentStatus !== 'published'
    && normalizedCurrentStatus !== 'draft';
  const [isCanvasFullscreen, toggleCanvasFullscreen] = useFullscreen(canvasCardRef);
  const flowCanvasKey = `${graphDirection}-${nodes[0]?.data?.edgeDirection || 'none'}`;

  useEffect(() => {
    if (showYaml) {
      const viewYaml = isEditing
        ? editor.buildFlowYaml()
        : (rawFlowYaml || editor.buildFlowYaml());
      setYamlEditorValue(viewYaml);
    }
  }, [showYaml, isEditing, rawFlowYaml]);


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
                      Publish
                    </Button>
                  ) : (
                    <Button color="primary" variant="outlined" onClick={openPublishDialog} disabled={!canEditCurrentDraft}>
                      Request publication
                    </Button>
                  )}
                  {canDeleteDraft && (
                    <Button danger type="default" onClick={deleteCurrentDraft}>
                      Delete draft
                    </Button>
                  )}
                </>
              ) : (
                <Button type="primary" onClick={startDraftFromPublished}>
                  {`Create new version ${nextDraftVersion}`}
                </Button>
              )
            )}
            {canManageCatalog && isEditing && (
              <>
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
          </Space>
        </div>
      </HeaderActionsPortal>

      <div className="split-layout flow-editor-layout">
        <div
          ref={canvasCardRef}
          className={`flow-canvas-card-shell${isCanvasFullscreen ? ' is-fullscreen' : ''}`}
        >
            <Card className="flow-canvas-card">
            <div className="flow-canvas-header">
            <div>
              <Text className="muted">Canvas</Text>
              <div className="mono">{flowMeta.flowId || 'new-flow'}@{flowVersionLabel}</div>
            </div>
            <Space>
              <Button
                type="default"
                onClick={() => {
                  if (showYaml) {
                    setShowYaml(false);
                    return;
                  }
                  setShowYaml(true);
                }}
              >
                {showYaml ? 'Show designer' : 'YAML view'}
              </Button>
              {showYaml && isEditing && (
                <Button
                  type="primary"
                  onClick={() => importFlowYaml(yamlEditorValue)}
                >
                  Apply YAML
                </Button>
              )}
              <Button
                type="default"
                icon={isCanvasFullscreen ? <CompressOutlined /> : <ExpandOutlined />}
                onClick={toggleCanvasFullscreen}
              >
                {isCanvasFullscreen ? 'Exit fullscreen' : 'Fullscreen'}
              </Button>
            </Space>
            </div>
            <div className="flow-canvas" ref={flowWrapperRef}>
              {showYaml ? (
                <Editor
                  height="100%"
                  language="yaml"
                  beforeMount={configureMonacoThemes}
                  theme={monacoTheme}
                  value={yamlEditorValue}
                  onChange={(value) => setYamlEditorValue(value ?? '')}
                  options={{ ...YAML_VIEW_OPTIONS, readOnly: isReadOnly }}
                />
              ) : (
                <>
                  <div style={{ position: 'absolute', top: 8, right: 8, zIndex: 10 }}>
                    <FlowDirectionToggle direction={graphDirection} onChange={setGraphDirection} />
                  </div>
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
        </div>

        <div className="flow-right-panel">
          <div>
            {!selectedNode ? (
              <FlowMetaPanel editor={editor} />
            ) : (
              <NodeEditPanel editor={editor} />
            )}
          </div>

            <Card className="flow-panel-card" style={{ marginTop: 16 }}>
            <Title level={5}>Validation</Title>
            {validationErrors.length === 0 ? (
              <div className="card-muted">No validation errors found.</div>
            ) : (
              <List
                dataSource={validationErrors}
                renderItem={(item) => <List.Item className="card-muted">{item}</List.Item>}
              />
            )}
            </Card>
        </div>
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
