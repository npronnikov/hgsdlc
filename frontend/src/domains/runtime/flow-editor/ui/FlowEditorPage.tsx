/**
 * FlowEditorPage — тонкий композитор страницы редактирования flow.
 *
 * Порт frontend/src/pages/FlowEditor.jsx с тем же DOM/className/testid контрактом:
 * 3-колоночный flow-editor-workspace (left=Flow / center=canvas / right=Inspector),
 * каждый боковой колонка обёрнут в FlowWorkspacePanel chrome, под канвасом —
 * collapsible flow-problems bar. ReactFlow-канвас не менялся.
 *
 * Использует useFlowEditor (композитор 5 под-хуков) и под-компоненты graph/editor/ui.
 */

import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { Background, ConnectionMode, Controls, ReactFlow } from 'reactflow';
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
import { useTranslation } from 'react-i18next';
import Editor from '@monaco-editor/react';

import {
  useFullscreen,
  configureMonacoThemes,
  message,
} from '@shared/index';
import { HeaderActionsPortal } from '@app/shell';
import { setFlowEditorLiveState } from '@domains/assistant';

import { FlowDirectionToggle } from '../../flow-graph/FlowDirectionToggle';
import { edgeTypes } from '../../flow-graph/FlowEdge';
import { nodeTypes } from '../../flow-graph/FlowNode';
import { FlowMetaPanel, FlowVersionPanel } from './FlowMetaPanel';
import { NodeEditPanel } from './NodeEditPanel';
import { FlowOutline } from './FlowOutline';
import { useFlowEditor } from '../hooks/useFlowEditor';
import { useFlowEditProposal } from '../hooks/useFlowEditProposal';
import { canOpenDebugRun } from '../model/canOpenDebugRun';
import { getExistingRouteKeys, getRouteTarget } from '../model/connectionUx';
import { findFlowYamlNodeIdAtOffset } from '../../lib';

const { Text } = Typography;
const EXISTING_CONNECTION_FEEDBACK_MS = 1600;

const NODE_TYPE_OPTIONS = [
  { key: 'ai', labelKey: 'flowEditor.nodeTypeAi' },
  { key: 'command', labelKey: 'flowEditor.nodeTypeCommand' },
  { key: 'human_input', labelKey: 'flowEditor.nodeTypeHumanInput' },
  { key: 'human_approval', labelKey: 'flowEditor.nodeTypeHumanApproval' },
  { key: 'terminal', labelKey: 'flowEditor.nodeTypeTerminal' },
];

const NODE_LIBRARY_ENTRIES: Array<{ kind: string; labelKey: string; description: string; variant: string }> = [
  { kind: 'ai', labelKey: 'flowEditor.nodeTypeAi', description: 'flowEditor.libDescAi', variant: 'executor ai' },
  { kind: 'command', labelKey: 'flowEditor.nodeTypeCommand', description: 'flowEditor.libDescCommand', variant: 'executor command' },
  { kind: 'human_input', labelKey: 'flowEditor.nodeTypeHumanInput', description: 'flowEditor.libDescHumanInput', variant: 'gate input' },
  { kind: 'human_approval', labelKey: 'flowEditor.nodeTypeHumanApproval', description: 'flowEditor.libDescHumanApproval', variant: 'gate approval' },
  { kind: 'terminal', labelKey: 'flowEditor.nodeTypeTerminal', description: 'flowEditor.libDescTerminal', variant: 'terminal' },
];

const PANEL_OPTIONS = [
  { key: 'library', labelKey: 'flowEditor.panelFlow' },
  { key: 'inspector', labelKey: 'flowEditor.panelInspector' },
  { key: 'validation', labelKey: 'flowEditor.panelProblems' },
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
const GRAPH_DIRECTION_FIT_VIEW_DELAY_MS = 100;
const GRAPH_DIRECTION_FIT_VIEW_PADDING = 0.15;
const FLOW_EDITOR_MIN_ZOOM = 0.25;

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

interface FlowWorkspacePanelProps {
  title: string;
  onHide: () => void;
  className?: string;
  children: ReactNode;
}

function FlowWorkspacePanel({ title, onHide, className = '', children }: FlowWorkspacePanelProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <Card className={`flow-workspace-panel ${className}`} aria-label={t('flowEditor.ariaPanel', { title })}>
      <div className="flow-debugger-panel-head">
        <Text strong style={{ fontSize: 12 }}>{title}</Text>
        <Button
          className="flow-debugger-hide-btn"
          type="text"
          size="small"
          icon={<EyeInvisibleOutlined />}
          onClick={onHide}
          title={t('flowEditor.ariaPanelHide', { title })}
          aria-label={t('flowEditor.ariaPanelHide', { title })}
        />
      </div>
      <div className="flow-workspace-panel-body">{children}</div>
    </Card>
  );
}

interface FlowNodeLibraryProps {
  disabled: boolean;
  onAddNode: (kind: string) => void;
}

function FlowNodeLibrary({ disabled, onAddNode }: FlowNodeLibraryProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <div className="flow-node-library">
      <div className="flow-node-library-list">
        {NODE_LIBRARY_ENTRIES.map((entry) => (
          <button
            key={entry.kind}
            type="button"
            className={`flow-node-library-item ${entry.variant}`}
            disabled={disabled}
            aria-label={t('flowEditor.ariaAddNodeKind', { label: t(entry.labelKey) })}
            onClick={() => onAddNode(entry.kind)}
          >
            <span className="flow-node-library-name">{t(entry.labelKey)}</span>
            <span className="flow-node-library-description">{t(entry.description)}</span>
          </button>
        ))}
      </div>
    </div>
  );
}

export function FlowEditorPage(): JSX.Element {
  const { t } = useTranslation();
  const { flowId } = useParams<{ flowId?: string }>();
  const location = useLocation();
  const navigate = useNavigate();
  const isCreateMode = flowId === 'create' || location.pathname.endsWith('/flows/create');
  const [startedInCreateMode] = useState<boolean>(isCreateMode);
  const editor = useFlowEditor({ flowId, isCreateMode });
  // FEAT-1: live-preview an assistant flow_edit proposal as an unsaved draft and
  // react to decisions made on the chat card (accept keeps the draft, decline
  // reverts). The decision UI lives in the chat card only — no editor banner.
  useFlowEditProposal(editor, flowId, isCreateMode);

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
    buildFlowYaml,
  } = editor;

  const [yamlEditorValue, setYamlEditorValue] = useState<string>('');
  const [visiblePanels, setVisiblePanels] = useState<string[]>(PANEL_OPTIONS.map(({ key }) => key));
  const [problemsExpanded, setProblemsExpanded] = useState<boolean>(false);
  const [connectionSourceNodeId, setConnectionSourceNodeId] = useState<string | null>(null);
  const [recentExistingConnection, setRecentExistingConnection] = useState<{
    source: string;
    target: string;
    routeKey: string;
  } | null>(null);
  const connectionSourceNodeIdRef = useRef<string | null>(null);
  const existingConnectionTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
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
  const problemCount = validationErrors.length;
  const problemsLabel = t('flowEditor.problemsCount', { count: problemCount });
  const canShowDebugRun = canOpenDebugRun({
    canManageCatalog,
    debugFlowTarget,
    isCreateMode,
    startedInCreateMode,
    status: currentStatus,
    draftForMajor: Boolean(draftForMajor),
  });
  const [isCanvasFullscreen, toggleCanvasFullscreen] = useFullscreen(canvasCardRef);
  const flowCanvasKey = `${graphDirection}-${nodes[0]?.data?.edgeDirection || 'none'}`;
  const previousGraphDirectionRef = useRef(graphDirection);

  useEffect(() => {
    const previousDirection = previousGraphDirectionRef.current;
    previousGraphDirectionRef.current = graphDirection;
    if (previousDirection === graphDirection || graphDirection !== 'LR' || !flowInstance) {
      return undefined;
    }
    const timer = setTimeout(() => {
      void flowInstance.fitView({ duration: 400, padding: GRAPH_DIRECTION_FIT_VIEW_PADDING });
    }, GRAPH_DIRECTION_FIT_VIEW_DELAY_MS);
    return () => clearTimeout(timer);
  }, [flowInstance, graphDirection]);

  const isPanelVisible = (key: string): boolean => visiblePanels.includes(key);
  const togglePanel = (key: string): void => {
    setVisiblePanels((current) => (
      current.includes(key)
        ? current.filter((item) => item !== key)
        : [...current, key]
    ));
  };
  const viewsMenu = {
    items: PANEL_OPTIONS.map(({ key, labelKey }) => {
      const isVisible = isPanelVisible(key);
      return {
        key,
        icon: isVisible ? <EyeOutlined /> : <EyeInvisibleOutlined />,
        label: (
          <span className={`flow-debugger-view-menu-label ${isVisible ? 'is-visible' : 'is-hidden'}`}>
            {t(labelKey)}
          </span>
        ),
      };
    }),
    onClick: ({ key }: { key: string }) => togglePanel(key),
  };

  const handleOutlineSelect = (nodeId: string): void => {
    setSelectedNodeId(nodeId);
    setContextMenu(null);
  };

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

  // Publish the LIVE (unsaved) editor snapshot into the assistant store so the AI
  // assistant sees the current edits, not the persisted flow (P1-4). Recompute the
  // serialized yaml each render and gate the effect on its value so it only fires
  // when the graph/meta/selection/validation actually changed. Cleared on unmount.
  const liveFlowYaml = buildFlowYaml();
  useEffect(() => {
    setFlowEditorLiveState({
      flowId: flowMeta.flowId || flowId || null,
      currentYaml: liveFlowYaml,
      selectedNodeId,
      validationErrors,
    });
    return () => {
      setFlowEditorLiveState(null);
    };
  }, [liveFlowYaml, selectedNodeId, validationErrors, flowMeta.flowId, flowId]);

  useEffect(() => () => {
    if (existingConnectionTimerRef.current) {
      clearTimeout(existingConnectionTimerRef.current);
    }
  }, []);

  const showExistingConnectionFeedback = useCallback((source: string, target: string, routeKey: string) => {
    if (existingConnectionTimerRef.current) {
      clearTimeout(existingConnectionTimerRef.current);
    }
    setRecentExistingConnection({ source, target, routeKey });
    message.info(t('flowEditor.connectionAlreadyExists', { route: routeKey, target }));
    existingConnectionTimerRef.current = setTimeout(() => {
      setRecentExistingConnection(null);
      existingConnectionTimerRef.current = null;
    }, EXISTING_CONNECTION_FEEDBACK_MS);
  }, [t]);

  const applyOrExplainConnection = useCallback((sourceId: string, targetId: string, routeKey: string) => {
    const sourceNode = nodes.find((node) => node.id === sourceId);
    if (sourceNode && getRouteTarget(sourceNode.data, routeKey) === targetId) {
      showExistingConnectionFeedback(sourceId, targetId, routeKey);
      return;
    }
    applyConnection(sourceId, targetId, routeKey);
  }, [applyConnection, nodes, showExistingConnectionFeedback]);

  const nodesForCanvas = useMemo(() => {
    if (!connectionSourceNodeId) {
      if (!recentExistingConnection) {
        return nodes;
      }
      return nodes.map((node) => node.id === recentExistingConnection.target
        ? {
          ...node,
          data: {
            ...node.data,
            connectionTargetState: 'existing' as const,
            connectionExistingRoutes: [recentExistingConnection.routeKey],
          },
        }
        : node);
    }
    if (isReadOnly) {
      return nodes;
    }
    const sourceNode = nodes.find((node) => node.id === connectionSourceNodeId);
    const options = getRouteOptions(sourceNode);
    if (!sourceNode || options.length === 0) {
      return nodes;
    }
    return nodes.map((node) => {
      const existingRoutes = getExistingRouteKeys(sourceNode.data, options, node.id);
      const connectionTargetState = node.id === connectionSourceNodeId
        ? 'unavailable'
        : existingRoutes.length > 0 ? 'existing' : 'available';
      return {
        ...node,
        data: {
          ...node.data,
          connectionTargetState,
          connectionExistingRoutes: existingRoutes,
        },
      };
    });
  }, [connectionSourceNodeId, getRouteOptions, isReadOnly, nodes, recentExistingConnection]);

  const edgesForCanvas = useMemo(() => {
    const sourceId = connectionSourceNodeId ?? recentExistingConnection?.source;
    if (!sourceId) {
      return edges;
    }
    const sourceNode = nodes.find((node) => node.id === sourceId);
    const routeKeys = connectionSourceNodeId && sourceNode
      ? getRouteOptions(sourceNode).map((option) => option.value)
      : recentExistingConnection ? [recentExistingConnection.routeKey] : [];
    return edges.map((edge) => {
      const routeKey = typeof edge.label === 'string' ? edge.label : '';
      const isHighlighted = edge.source === sourceId
        && routeKeys.includes(routeKey)
        && (recentExistingConnection
          ? edge.target === recentExistingConnection.target && routeKey === recentExistingConnection.routeKey
          : sourceNode ? getRouteTarget(sourceNode.data, routeKey) === edge.target : false);
      if (!isHighlighted) {
        return edge;
      }
      return {
        ...edge,
        className: [edge.className, 'is-existing-connection-highlighted'].filter(Boolean).join(' '),
        data: {
          ...edge.data,
          existingConnectionTooltip: t('flowEditor.connectionAlreadyExistsShort', { routes: routeKey }),
        },
      };
    });
  }, [connectionSourceNodeId, edges, getRouteOptions, nodes, recentExistingConnection, t]);

  const pendingSourceNode = pendingConnection
    ? nodes.find((node) => node.id === pendingConnection.source)
    : null;
  const routeOptionsForSelect = routeOptions.map((option) => {
    const currentTarget = pendingSourceNode ? getRouteTarget(pendingSourceNode.data, option.value) : null;
    const alreadyConnected = Boolean(currentTarget && currentTarget === pendingConnection?.target);
    return {
      ...option,
      label: (
        <span className="flow-route-option">
          <span>{option.label}{currentTarget ? ` -> ${currentTarget}` : ''}</span>
          {alreadyConnected && (
            <span className="flow-route-option-existing">{t('flowEditor.connectionExistingBadge')}</span>
          )}
        </span>
      ),
    };
  });

  const clearConnectionCandidates = useCallback(() => {
    connectionSourceNodeIdRef.current = null;
    setConnectionSourceNodeId(null);
  }, []);

  const handleConnectStart = useCallback((nodeId: string | null | undefined) => {
    if (existingConnectionTimerRef.current) {
      clearTimeout(existingConnectionTimerRef.current);
      existingConnectionTimerRef.current = null;
    }
    setRecentExistingConnection(null);
    if (isReadOnly || !nodeId) {
      clearConnectionCandidates();
      return;
    }
    const sourceNode = nodes.find((node) => node.id === nodeId);
    if (!sourceNode || getRouteOptions(sourceNode).length === 0) {
      clearConnectionCandidates();
      return;
    }
    connectionSourceNodeIdRef.current = nodeId;
    setConnectionSourceNodeId(nodeId);
  }, [clearConnectionCandidates, getRouteOptions, isReadOnly, nodes]);

  return (
    <div className={`flow-editor-page${flowMeta.scope === 'team' ? ' team-scope-page' : ''}`}>
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Space>
            {canManageCatalog && !isEditing && (
              currentStatus === 'draft' ? (
                <>
                  <Button type="default" onClick={beginEditDraft} disabled={!canEditCurrentDraft}>
                    {t('common.edit')}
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
                      {t('flowEditor.btnPublish')}
                    </Button>
                  ) : (
                    <Button color="primary" variant="outlined" onClick={openPublishDialog} disabled={!canEditCurrentDraft}>
                      {t('flowEditor.btnRequestPublication')}
                    </Button>
                  )}
                </>
              ) : (
                !draftForMajor && (
                  <Button type="primary" onClick={startDraftFromPublished}>
                    {t('flowEditor.createNewVersion', { version: nextDraftVersion })}
                  </Button>
                )
              )
            )}
            {canManageCatalog && isEditing && (
              <>
                <Button
                  onClick={() => {
                    Modal.confirm({
                      title: t('flowEditor.modalCancelEditTitle'),
                      content: isCreateMode
                        ? t('flowEditor.modalCancelEditContentCreate')
                        : t('flowEditor.modalCancelEditContentEdit'),
                      okText: t('flowEditor.modalDiscardChanges'),
                      okButtonProps: { danger: true },
                      cancelText: t('flowEditor.modalKeepEditing'),
                      onOk: cancelEdit,
                    });
                  }}
                >
                  {t('common.cancel')}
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
                  {t('common.save')}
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
                {t('flowEditor.btnDebugRun')}
              </Button>
            )}
            <Dropdown trigger={['click']} menu={viewsMenu}>
              <Button>{t('flowEditor.btnViews')} <DownOutlined /></Button>
            </Dropdown>
          </Space>
        </div>
      </HeaderActionsPortal>

      <div className="flow-editor-workspace">
        {isPanelVisible('library') && (
          <aside className="flow-editor-left-column">
            <FlowWorkspacePanel
              title={t('flowEditor.panelFlow')}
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
                    label: t('flowEditor.collapseFlowSettings'),
                    children: <FlowMetaPanel editor={editor} />,
                  },
                  {
                    key: 'version-settings',
                    label: t('flowEditor.collapseVersionSettings'),
                    children: <FlowVersionPanel editor={editor} />,
                  },
                  {
                    key: 'outline',
                    label: t('flowEditor.collapseOutline'),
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
                    label: t('flowEditor.collapseNodeLibrary'),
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
          aria-label={t('flowEditor.ariaCanvasWorkspace')}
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
                  title={isCanvasFullscreen ? t('flowEditor.btnExitFullscreen') : t('flowEditor.btnFullscreen')}
                  aria-label={isCanvasFullscreen ? t('flowEditor.ariaExitFullscreenFlow') : t('flowEditor.ariaFullscreenFlow')}
                />
              </Space>
            </div>
            <div className="flow-editor-center-tabs" role="tablist" aria-label={t('flowEditor.ariaFlowViews')}>
              <button
                type="button"
                role="tab"
                aria-selected={!showYaml}
                className={`flow-editor-center-tab${!showYaml ? ' is-active' : ''}`}
                onClick={() => setShowYaml(false)}
              >
                {t('flowEditor.tabGraph')}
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
                  options={{ ...YAML_VIEW_OPTIONS, readOnly: isReadOnly } as unknown as Record<string, unknown>}
                />
              ) : (
                <>
                  <ReactFlow
                    key={flowCanvasKey}
                    nodes={nodesForCanvas}
                    edges={edgesForCanvas}
                    edgeTypes={edgeTypes}
                    connectionMode={ConnectionMode.Loose}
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
                      const dragSourceNodeId = connectionSourceNodeIdRef.current;
                      clearConnectionCandidates();
                      if (isReadOnly) {
                        return;
                      }
                      if (!connection.source || !connection.target) {
                        return;
                      }
                      const sourceId = dragSourceNodeId
                        && (connection.source === dragSourceNodeId || connection.target === dragSourceNodeId)
                        ? dragSourceNodeId
                        : connection.source;
                      const targetId = connection.source === sourceId
                        ? connection.target
                        : connection.source;
                      if (sourceId === targetId) {
                        return;
                      }
                      const sourceNode = nodes.find((node) => node.id === sourceId);
                      const options = getRouteOptions(sourceNode);
                      if (options.length === 0) {
                        return;
                      }
                      if (options.length === 1) {
                        applyOrExplainConnection(sourceId, targetId, options[0]!.value);
                        return;
                      }
                      setPendingConnection({
                        source: sourceId,
                        target: targetId,
                      });
                      editor.setRouteOptions(options);
                      setRouteChoice(options[0]?.value || null);
                    }}
                    nodeTypes={nodeTypes}
                    nodesDraggable={!isReadOnly}
                    nodesConnectable={!isReadOnly}
                    isValidConnection={(connection) => connection.source !== connection.target}
                    minZoom={FLOW_EDITOR_MIN_ZOOM}
                    fitView
                    onInit={setFlowInstance}
                    onConnectStart={(_, params) => handleConnectStart(params?.nodeId)}
                    onConnectEnd={clearConnectionCandidates}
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
                  <div className="flow-context-title">{t('flowEditor.ctxAddNode')}</div>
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
                        {t(option.labelKey)}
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
                            title: t('flowEditor.modalDeleteNodeTitle'),
                            content: t('flowEditor.modalDeleteNodeContent', { nodeId: targetId }),
                            okText: t('common.delete'),
                            cancelText: t('common.cancel'),
                            okButtonProps: { danger: true },
                            onOk: () => removeNodeById(targetId),
                          });
                        }}
                      >
                        {t('flowEditor.btnDeleteNode')}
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
              aria-label={t('flowEditor.panelProblems')}
            >
              <button
                type="button"
                className="flow-problems-bar"
                aria-label={problemsExpanded ? t('flowEditor.ariaProblemsCollapse') : t('flowEditor.ariaProblemsExpand')}
                aria-expanded={problemsExpanded}
                onClick={() => setProblemsExpanded((value) => !value)}
              >
                <span className="flow-problems-title">{t('flowEditor.panelProblems')}</span>
                <span className={problemCount ? 'has-errors' : 'is-valid'}>{problemsLabel}</span>
              </button>
              {problemsExpanded && (
                <div className="flow-problems-body">
                  {problemCount === 0 ? (
                    <div className="flow-validation-success">{t('flowEditor.validationNoErrors')}</div>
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
              title={t('flowEditor.panelInspector')}
              className="flow-workspace-panel--inspector"
              onHide={() => togglePanel('inspector')}
            >
              {!selectedNode ? (
                <div className="flow-panel-empty">{t('flowEditor.emptySelectNodeInspect')}</div>
              ) : (
                <NodeEditPanel editor={editor} />
              )}
            </FlowWorkspacePanel>
          </aside>
        )}
      </div>

      <Modal
        title={t('flowEditor.modalRequestPubTitle')}
        open={publishDialogOpen}
        onCancel={() => setPublishDialogOpen(false)}
        onOk={confirmPublish}
        okText={t('flowEditor.modalRequestPubOk')}
        cancelText={t('common.cancel')}
      >
        <div className="dialog-form-stack">
          <div className="dialog-field">
            <Text className="muted">{t('flowEditor.fieldVersionStrategy')}</Text>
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
        title={t('flowEditor.modalSelectLinkTypeTitle')}
        okText={t('flowEditor.modalSelectLinkTypeOk')}
        cancelText={t('common.cancel')}
        onCancel={() => setPendingConnection(null)}
        onOk={() => {
          if (pendingConnection?.source && pendingConnection?.target && routeChoice) {
            applyOrExplainConnection(pendingConnection.source, pendingConnection.target, routeChoice);
          }
          setPendingConnection(null);
        }}
      >
        <Select
          value={routeChoice}
          onChange={(value: string) => setRouteChoice(value)}
          options={routeOptionsForSelect}
          className="dialog-input"
        />
      </Modal>
    </div>
  );
}
