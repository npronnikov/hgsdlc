/**
 * FlowEditorPage — тонкий композитор страницы редактирования flow.
 *
 * Порт frontend/src/pages/FlowEditor.jsx (438 строк) с тем же DOM/className/testid
 * контрактом. Использует useFlowEditor (композитор 5 под-хуков) и под-компоненты
 * graph/editor/ui.
 */

import { useEffect, useRef, useState } from 'react';
import { Background, Controls, ReactFlow } from 'reactflow';
import 'reactflow/dist/style.css';
import { Button, Card, List, Modal, Select, Space, Typography } from 'antd';
import { BugOutlined, CompressOutlined, ExpandOutlined } from '@ant-design/icons';
import { useLocation, useNavigate, useParams } from 'react-router-dom';
import Editor from '@monaco-editor/react';

import {
  useFullscreen,
  configureMonacoThemes,
} from '@shared/index';
import { HeaderActionsPortal } from '@app/shell';

import { FlowDirectionToggle } from '../../graph/FlowDirectionToggle';
import { edgeTypes } from '../../graph/FlowEdge';
import { nodeTypes } from '../../graph/FlowNode';
import { FlowMetaPanel } from './FlowMetaPanel';
import { NodeEditPanel } from './NodeEditPanel';
import { FlowOutline } from './FlowOutline';
import { useFlowEditor } from '../hooks/useFlowEditor';
import { findFlowYamlNodeIdAtOffset } from '../../lib';

const { Title, Text } = Typography;

const NODE_TYPE_OPTIONS = [
  { key: 'ai', label: 'AI Executor' },
  { key: 'command', label: 'Shell Command' },
  { key: 'human_input', label: 'Human Input Gate' },
  { key: 'human_approval', label: 'Human Approval Gate' },
  { key: 'terminal', label: 'Stop Flow' },
];

const YAML_VIEW_OPTIONS: Record<string, unknown> = {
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

// Дебаунс silent auto-apply YAML→граф при правке текста (порт FlowEditor.jsx:55).
const YAML_AUTO_APPLY_DELAY_MS = 900;

type MonacoYamlEditor = {
  getModel?: () => { getOffsetAt: (pos: { lineNumber: number; column: number }) => number } | null;
  getValue: () => string;
  onDidChangeCursorPosition: (cb: (event: { position?: { lineNumber: number; column: number } }) => void) => void;
  addCommand: (keybinding: number, handler: () => void | Promise<void>) => void;
};
type MonacoNs = {
  KeyMod: { CtrlCmd: number };
  KeyCode: { KeyS: number };
};

export function FlowEditorPage(): JSX.Element {
  const { flowId } = useParams<{ flowId?: string }>();
  const location = useLocation();
  const navigate = useNavigate();
  const isCreateMode = flowId === 'create' || location.pathname.endsWith('/flows/create');
  const [startedInCreateMode] = useState<boolean>(isCreateMode);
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
    nextDraftVersion, currentStatus, draftForMajor,
    getRouteOptions, applyConnection, removeConnection,
    addNode, removeNodeById,
    saveFlow, openPublishDialog, deleteCurrentDraft, confirmPublish,
    startDraftFromPublished,
    beginEditDraft,
    cancelEdit,
    importFlowYaml,
    buildFlowYaml,
  } = editor;

  const [yamlEditorValue, setYamlEditorValue] = useState<string>('');
  // YAML↔граф sync refs (порт механизма из FlowEditor.jsx:118-219).
  const yamlAutoApplyTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const yamlDirtyRef = useRef<boolean>(false);
  const yamlAppliedFromEditorRef = useRef<boolean>(false);
  // Свежий снимок состояния для monaco-команд (Ctrl/Cmd+S), регистрируемых один раз.
  const yamlStateRef = useRef({
    showYaml,
    isEditing,
    isReadOnly,
    importFlowYaml,
    saveFlow,
  });
  useEffect(() => {
    yamlStateRef.current = { showYaml, isEditing, isReadOnly, importFlowYaml, saveFlow };
  });

  const clearYamlAutoApplyTimer = (): void => {
    if (yamlAutoApplyTimerRef.current) {
      clearTimeout(yamlAutoApplyTimerRef.current);
      yamlAutoApplyTimerRef.current = null;
    }
  };

  const applyYamlEditorValue = (
    value: string,
    opts: { silent?: boolean; preservePositionsIfStructureUnchanged?: boolean } = {},
  ): boolean => {
    const { silent = false, preservePositionsIfStructureUnchanged = false } = opts;
    const state = yamlStateRef.current;
    if (!state.showYaml || !state.isEditing || state.isReadOnly) {
      return false;
    }
    const ok = state.importFlowYaml(value, {
      silent,
      preserveSelectedNodeId: true,
      preservePositionsIfStructureUnchanged,
    });
    if (ok) {
      yamlDirtyRef.current = false;
      yamlAppliedFromEditorRef.current = true;
    }
    return ok;
  };

  const handleApplyYaml = (value: string = yamlEditorValue): boolean => {
    clearYamlAutoApplyTimer();
    return applyYamlEditorValue(value, { silent: false });
  };

  const scheduleYamlAutoApply = (value: string): void => {
    clearYamlAutoApplyTimer();
    const state = yamlStateRef.current;
    if (!state.showYaml || !state.isEditing || state.isReadOnly) {
      return;
    }
    yamlAutoApplyTimerRef.current = setTimeout(() => {
      yamlAutoApplyTimerRef.current = null;
      // Silent auto-apply приземляет текстовые правки (title/description/instruction)
      // в nodes/flowMeta, удерживая инспектор live; dagre-relayout пропускается, если
      // структура графа не изменилась (сохраняет ручную раскладку нод).
      applyYamlEditorValue(value, { silent: true, preservePositionsIfStructureUnchanged: true });
    }, YAML_AUTO_APPLY_DELAY_MS);
  };

  const handleYamlEditorChange = (value: string | undefined): void => {
    const nextValue = value ?? '';
    yamlDirtyRef.current = true;
    yamlAppliedFromEditorRef.current = false;
    setYamlEditorValue(nextValue);
    scheduleYamlAutoApply(nextValue);
  };

  useEffect(() => clearYamlAutoApplyTimer, []);

  const canvasCardRef = useRef<HTMLDivElement>(null);
  const debugFlowTarget = flowMeta.canonicalName || flowMeta.flowId;
  const normalizedCurrentStatus = String(currentStatus || '').toLowerCase();
  const canShowDebugRun = debugFlowTarget
    && !isCreateMode
    && !startedInCreateMode
    && normalizedCurrentStatus !== 'published'
    && normalizedCurrentStatus !== 'draft';
  const [isCanvasFullscreen, toggleCanvasFullscreen] = useFullscreen(canvasCardRef);
  const flowCanvasKey = `${graphDirection}-${nodes[0]?.data?.edgeDirection || 'none'}`;

  // Click-in-YAML → выделение ноды на графе + Ctrl/Cmd+S → apply YAML + save.
  // Порт 1:1 из frontend/src/pages/FlowEditor.jsx:234-256.
  const handleYamlEditorMount = (monacoEditor: MonacoYamlEditor, monaco: MonacoNs): void => {
    monacoEditor.addCommand(monaco.KeyMod.CtrlCmd | monaco.KeyCode.KeyS, async () => {
      const nextValue = monacoEditor.getValue();
      setYamlEditorValue(nextValue);
      const applied = handleApplyYaml(nextValue);
      if (applied) {
        await yamlStateRef.current.saveFlow({ publish: false, flowYamlOverride: nextValue });
      }
    });
    monacoEditor.onDidChangeCursorPosition((event) => {
      const model = monacoEditor.getModel?.();
      if (!model || !event?.position) {
        return;
      }
      const offset = model.getOffsetAt(event.position);
      const nodeId = findFlowYamlNodeIdAtOffset(monacoEditor.getValue(), offset);
      const knownIds = nodes.map((n) => n.id).filter(Boolean) as string[];
      if (!nodeId || !knownIds.includes(nodeId)) {
        return;
      }
      setSelectedNodeId(nodeId);
      setContextMenu(null);
    });
  };

  useEffect(() => {
    if (!showYaml) {
      return;
    }
    // Не затираем текст, который правит пользователь (dirty), и пропускаем один sync
    // сразу после apply из редактора (иначе buildFlowYaml() затрёт только что введённое).
    if (yamlDirtyRef.current) {
      return;
    }
    if (yamlAppliedFromEditorRef.current) {
      yamlAppliedFromEditorRef.current = false;
      return;
    }
    const viewYaml = isEditing
      ? buildFlowYaml()
      : (rawFlowYaml || buildFlowYaml());
    setYamlEditorValue(viewYaml);
  }, [showYaml, isEditing, rawFlowYaml, buildFlowYaml]);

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
                !draftForMajor && (
                  <Button type="primary" onClick={startDraftFromPublished}>
                    {`Create new version ${nextDraftVersion}`}
                  </Button>
                )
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
                <Button
                  onClick={() => {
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
                  }}
                >
                  Cancel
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
          role="region"
          aria-label="Flow canvas workspace"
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
                    onClick={() => importFlowYaml(yamlEditorValue, { preservePositionsIfStructureUnchanged: true })}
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
                  onMount={handleYamlEditorMount}
                  theme={monacoTheme}
                  value={yamlEditorValue}
                  onChange={handleYamlEditorChange}
                  options={{ ...YAML_VIEW_OPTIONS, readOnly: isReadOnly } as unknown as Record<string, unknown>}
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
                            removeConnection({
                              source: removedEdge.source,
                              label: typeof removedEdge.label === 'string' ? removedEdge.label : null,
                            });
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
                        applyConnection(connection.source, connection.target, options[0]!.value);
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

        <aside className="flow-right-panel">
          <div>
            {!selectedNode ? (
              <FlowMetaPanel editor={editor} />
            ) : (
              <NodeEditPanel editor={editor} />
            )}
          </div>

          <Card className="flow-panel-card" style={{ marginTop: 16 }}>
            <Title level={5}>Outline</Title>
            <FlowOutline
              nodes={nodes}
              selectedNodeId={selectedNodeId}
              onSelectNode={(nodeId) => {
                setSelectedNodeId(nodeId);
                setContextMenu(null);
              }}
            />
          </Card>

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
        </aside>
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
          onChange={(value: string) => setRouteChoice(value)}
          options={routeOptions}
          className="dialog-input"
        />
      </Modal>
    </div>
  );
}
