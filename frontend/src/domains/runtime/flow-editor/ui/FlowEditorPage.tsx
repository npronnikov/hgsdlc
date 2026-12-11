import { CollapsiblePanel } from '@domains/runtime/lib';
/**
 * FlowEditorPage — тонкий композитор страницы редактирования flow.
 *
 * Порт frontend/src/pages/FlowEditor.jsx с тем же DOM/className/testid контрактом:
 * 3-колоночный flow-editor-workspace (left=Flow / center=canvas / right=Inspector),
 * каждый боковой колонка обёрнут в FlowWorkspacePanel chrome, под канвасом —
 * список ошибок по запросу. ReactFlow-канвас не менялся.
 *
 * Использует useFlowEditor (композитор 5 под-хуков) и под-компоненты graph/editor/ui.
 */

import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { flushSync } from 'react-dom';
import type { editor as MonacoEditorApi, IRange } from 'monaco-editor';
import { Background, ConnectionMode, Controls, ReactFlow, type ReactFlowInstance } from 'reactflow';
import 'reactflow/dist/style.css';
import { Button, Card, Collapse, Dropdown, List, Modal, Select, Space, Typography } from 'antd';
import {
  BugOutlined,
  CloseCircleOutlined,
  CloseOutlined,
  CompressOutlined,
  DownOutlined,
  EditOutlined,
  ExpandOutlined,
  LeftOutlined,
  RightOutlined,
  GithubOutlined,
  HolderOutlined,
  PlusOutlined,
  UploadOutlined,
} from '@ant-design/icons';
import { Link, useLocation, useParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { MonacoEditor as Editor } from '@shared/ui/MonacoEditor';

import {
  useFullscreen,
  RouterButton,
  followMenuLinkOnEnter,
  configureMonacoThemes,
  message,
} from '@shared/index';
import { HeaderActionsPortal } from '@app/shell';
import { usePermissionVisibility } from '@shared/rbac/PermissionVisibility';
import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { setFlowEditorLiveState } from '@domains/assistant';

import { useFlowGroupExpansion, useGroupedFlowGraph } from '../../flow-graph/useFlowGroups';
import { FlowDirectionToggle } from '../../flow-graph/FlowDirectionToggle';
import { edgeTypes } from '../../flow-graph/FlowEdge';
import { NODE_KIND_META, nodeTypes } from '../../flow-graph/FlowNode';
import { FlowMetaPanel, FlowVersionPanel } from './FlowMetaPanel';
import { NodeEditPanel } from './NodeEditPanel';
import { FlowOutline } from './FlowOutline';
import { FlowEditorLeaveDialog } from './FlowEditorLeaveDialog';
import { FlowValidationStatus } from './FlowValidationStatus';
import { useFlowEditor } from '../hooks/useFlowEditor';
import { useFlowEditProposal } from '../hooks/useFlowEditProposal';
import { editorDraftFields } from '../model/flowModel';
import { canOpenDebugRun } from '../model/canOpenDebugRun';
import { getExistingRouteKeys, getRouteTarget } from '../model/connectionUx';
import { findFlowYamlNodeIdAtOffset, type FlowGraphNode, type ValidationIssue } from '../../lib';
import { formatValidationMessage } from '../model/formatValidationMessage';

const { Text } = Typography;
const EXISTING_CONNECTION_FEEDBACK_MS = 1600;

// Порядок видов в списках добавления: external_gate — на позицию выше terminal.
// Названия — английские литералы из NODE_KIND_META (типы узлов не переводятся).
const NODE_TYPE_OPTIONS = [
  'ai',
  'command',
  'human_input',
  'human_approval',
  'external_gate',
  'terminal',
].map((key) => ({ key, label: NODE_KIND_META[key]!.label }));

const NODE_LIBRARY_KINDS = ['ai', 'command', 'human_input', 'human_approval', 'external_gate', 'terminal'];

const NODE_LIBRARY_DESCRIPTIONS: Record<string, string> = {
  ai: 'flowEditor.libDescAi',
  command: 'flowEditor.libDescCommand',
  human_input: 'flowEditor.libDescHumanInput',
  human_approval: 'flowEditor.libDescHumanApproval',
  terminal: 'flowEditor.libDescTerminal',
  external_gate: 'flowEditor.libDescExternalGate',
};

const NODE_LIBRARY_ENTRIES: Array<{ kind: string; label: string; description: string; variant: string }> =
  NODE_LIBRARY_KINDS.map((kind) => ({
    kind,
    label: NODE_KIND_META[kind]!.label,
    description: NODE_LIBRARY_DESCRIPTIONS[kind]!,
    variant: NODE_KIND_META[kind]!.variant,
  }));

const PANEL_OPTIONS = [
  { key: 'library', labelKey: 'flowEditor.panelFlow' },
  { key: 'inspector', labelKey: 'flowEditor.panelInspector' },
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
const FLOW_EDITOR_MIN_ZOOM = 0.25;

type MonacoYamlEditor = {
  getModel?: () => {
    getOffsetAt: (pos: { lineNumber: number; column: number }) => number;
    getFullModelRange?: () => IRange;
  } | null;
  getValue: () => string;
  setValue?: (value: string) => void;
  executeEdits?: MonacoEditorApi.IStandaloneCodeEditor['executeEdits'];
  pushUndoStop?: () => boolean;
  saveViewState?: () => MonacoEditorApi.ICodeEditorViewState | null;
  restoreViewState?: (state: MonacoEditorApi.ICodeEditorViewState | null) => void;
  onDidDispose?: (cb: () => void) => unknown;
  setSelection?: MonacoEditorApi.IStandaloneCodeEditor['setSelection'];
  revealPositionInCenter?: MonacoEditorApi.IStandaloneCodeEditor['revealPositionInCenter'];
  focus?: () => void;
  onDidChangeCursorPosition: (cb: (event: { position?: { lineNumber: number; column: number } }) => void) => void;
  addCommand: (keybinding: number, handler: () => void | Promise<void>) => void;
};
type MonacoNs = {
  KeyMod: { CtrlCmd: number };
  KeyCode: { KeyS: number };
};

type SaveContextToken = object;

interface DraftSaveCoordinator {
  token: SaveContextToken;
  routeToken: SaveContextToken;
  latestContent: string;
  latestFields: string;
  queuedContent: string | null;
  completion: Promise<boolean>;
}

interface FlowWorkspacePanelProps {
  title: string;
  onHide: () => void;
  side: 'left' | 'right';
  className?: string;
  children: ReactNode;
}

function FlowWorkspacePanel({ title, onHide, side, className = '', children }: FlowWorkspacePanelProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <Card className={`flow-workspace-panel ${className}`} aria-label={t('flowEditor.ariaPanel', { title })}>
      <div className="flow-debugger-panel-head">
        <Text strong style={{ fontSize: 12 }}>{title}</Text>
        <Button
          className="flow-debugger-hide-btn"
          type="text"
          size="small"
          icon={side === 'left' ? <LeftOutlined /> : <RightOutlined />}
          onClick={onHide}
          title={t('runConsole.ariaCollapsePanel', { panel: title })}
          aria-label={t('runConsole.ariaCollapsePanel', { panel: title })}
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
            aria-label={t('flowEditor.ariaAddNodeKind', { label: entry.label })}
            onClick={() => onAddNode(entry.kind)}
          >
            <span className="flow-node-library-name">{entry.label}</span>
            <span className="flow-node-library-description">{t(entry.description)}</span>
          </button>
        ))}
      </div>
    </div>
  );
}

export function FlowEditorPage(): JSX.Element {
  const { t } = useTranslation();
  const permissionVisible = usePermissionVisibility();
  const { flowId } = useParams<{ flowId?: string }>();
  const location = useLocation();
  const isCreateMode = flowId === 'create' || location.pathname.endsWith('/flows/create');
  const [startedInCreateMode] = useState<boolean>(isCreateMode);
  const editor = useFlowEditor({ flowId, isCreateMode });
  // FEAT-1: live-preview an assistant flow_edit proposal as an unsaved draft and
  // react to decisions made on the chat card (accept keeps the draft, decline
  // reverts). The decision UI lives in the chat card only — no editor banner.
  useFlowEditProposal(editor, flowId, isCreateMode);

  const {
    flowMeta, nodes, setNodes, edges, onNodesChange, onNodeDragStop,
    layoutPending, layoutRevision, hasLayoutForCurrentNodes,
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
    validationIssues,
    validationErrors,
    monacoTheme,
    canEditCurrentDraft,
    canWithdrawPublication,
    withdrawPublication,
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
  const confirmationAuthority = permissionVisible && canManageCatalog && !isReadOnly;
  const modal = usePermissionModal(confirmationAuthority);
  const confirmationAuthorityRef = useRef({ allowed: confirmationAuthority, epoch: 0 });
  if (confirmationAuthorityRef.current.allowed !== confirmationAuthority) {
    confirmationAuthorityRef.current = { allowed: confirmationAuthority, epoch: confirmationAuthorityRef.current.epoch + 1 };
  }

  const [yamlEditorValue, setYamlEditorValue] = useState<string>('');
  const [visiblePanels, setVisiblePanels] = useState<string[]>(PANEL_OPTIONS.map(({ key }) => key));
  const [pendingProblemNodeId, setPendingProblemNodeId] = useState<string | null>(null);
  const problemFocusPendingRef = useRef(false);
  const problemFocusNodeIdRef = useRef<string | null>(null);
  const [activeFlowCanvasKey, setActiveFlowCanvasKey] = useState<string | null>(null);
  const setFlowInstanceRef = useRef(setFlowInstance);
  setFlowInstanceRef.current = setFlowInstance;
  const layoutFitTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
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
  const yamlGraphValueRef = useRef<string | null>(null);
  const yamlEditorRef = useRef<MonacoYamlEditor | null>(null);
  const yamlEditorValueRef = useRef<string>('');
  const yamlSyncingRef = useRef(false);
  const pendingYamlIssueRef = useRef<ValidationIssue | null>(null);
  const syncYamlEditorValue = useCallback((value: string): void => {
    yamlEditorValueRef.current = value;
    setYamlEditorValue(value);
    const instance = yamlEditorRef.current;
    if (!instance || instance.getValue() === value) return;
    const viewState = instance.saveViewState?.();
    const range = instance.getModel?.()?.getFullModelRange?.();
    yamlSyncingRef.current = true;
    try {
      instance.pushUndoStop?.();
      const edited = range && instance.executeEdits?.('flow-source-sync', [{ range, text: value }]);
      if (!edited) instance.setValue?.(value);
      instance.pushUndoStop?.();
      if (viewState) instance.restoreViewState?.(viewState);
    } finally {
      yamlSyncingRef.current = false;
    }
  }, []);
  const saveCoordinatorRef = useRef<DraftSaveCoordinator | null>(null);
  const cancelConfirmationRef = useRef<{ destroy?: () => void } | null>(null);
  const cancelConfirmationRequestRef = useRef(0);
  const teamPublishRequestRef = useRef(0);
  const pageMountedRef = useRef(true);
  const saveContextIdentity = editor.draftIdentity ?? `${isCreateMode ? 'create' : 'flow'}\u0000${flowId ?? ''}`;
  const groupExpansion = useFlowGroupExpansion(`${saveContextIdentity}\u0000${editor.flowVersion}`);
  const saveRouteContextRef = useRef<{
    identity: string;
    token: SaveContextToken;
  }>({
    identity: saveContextIdentity,
    token: {},
  });
  const saveContextRef = useRef<{
    identity: string;
    isEditing: boolean;
    token: SaveContextToken;
  }>({
    identity: saveContextIdentity,
    isEditing,
    token: {},
  });
  const fields = editorDraftFields(flowMeta, nodes);
  const saveRuntimeRef = useRef({
    fields,
    showYaml,
    isEditing,
    isReadOnly,
    importFlowYaml,
    buildFlowYaml,
    saveFlow,
    setIsEditing,
    contextToken: saveContextRef.current.token,
  });
  useLayoutEffect(() => {
    if (saveRouteContextRef.current.identity !== saveContextIdentity) {
      cancelConfirmationRequestRef.current += 1;
      teamPublishRequestRef.current += 1;
      cancelConfirmationRef.current?.destroy?.();
      cancelConfirmationRef.current = null;
      saveRouteContextRef.current = {
        identity: saveContextIdentity,
        token: {},
      };
      yamlEditorRef.current = null;
      pendingYamlIssueRef.current = null;
    }
    const context = saveContextRef.current;
    if (context.identity !== saveContextIdentity || context.isEditing !== isEditing) {
      if (context.identity !== saveContextIdentity || !isEditing) {
        if (yamlAutoApplyTimerRef.current) {
          clearTimeout(yamlAutoApplyTimerRef.current);
          yamlAutoApplyTimerRef.current = null;
        }
        yamlDirtyRef.current = false;
        yamlAppliedFromEditorRef.current = false;
        yamlGraphValueRef.current = null;
      }
      saveCoordinatorRef.current = null;
      saveContextRef.current = {
        identity: saveContextIdentity,
        isEditing,
        token: {},
      };
    }
    saveRuntimeRef.current = {
      fields,
      showYaml,
      isEditing,
      isReadOnly,
      importFlowYaml,
      buildFlowYaml,
      saveFlow,
      setIsEditing,
      contextToken: saveContextRef.current.token,
    };
  }, [
    fields,
    buildFlowYaml,
    importFlowYaml,
    isEditing,
    isReadOnly,
    saveContextIdentity,
    saveFlow,
    setIsEditing,
    showYaml,
  ]);
  useLayoutEffect(() => {
    pageMountedRef.current = true;
    return () => {
      pageMountedRef.current = false;
      saveCoordinatorRef.current = null;
      saveContextRef.current = {
        ...saveContextRef.current,
        token: {},
      };
      saveRouteContextRef.current = {
        ...saveRouteContextRef.current,
        token: {},
      };
      cancelConfirmationRequestRef.current += 1;
      teamPublishRequestRef.current += 1;
      cancelConfirmationRef.current?.destroy?.();
      cancelConfirmationRef.current = null;
      yamlEditorRef.current = null;
    };
  }, []);
  // Свежий снимок состояния для monaco-команд (Ctrl/Cmd+S), регистрируемых один раз.
  const yamlStateRef = useRef({
    showYaml,
    isEditing,
    isReadOnly,
    importFlowYaml,
  });
  useEffect(() => {
    yamlStateRef.current = { showYaml, isEditing, isReadOnly, importFlowYaml };
  });

  const clearYamlAutoApplyTimer = (): void => {
    if (yamlAutoApplyTimerRef.current) {
      clearTimeout(yamlAutoApplyTimerRef.current);
      yamlAutoApplyTimerRef.current = null;
    }
  };

  const invalidatePendingDraftSave = useCallback((): void => {
    saveCoordinatorRef.current = null;
    const nextContextToken: SaveContextToken = {};
    saveContextRef.current = {
      ...saveContextRef.current,
      token: nextContextToken,
    };
    saveRouteContextRef.current = {
      ...saveRouteContextRef.current,
      token: {},
    };
    saveRuntimeRef.current = {
      ...saveRuntimeRef.current,
      contextToken: nextContextToken,
    };
  }, []);

  const openDiscardConfirmation = useCallback((): void => {
    if (!confirmationAuthorityRef.current.allowed) return;
    const authorityEpoch = confirmationAuthorityRef.current.epoch;
    cancelConfirmationRequestRef.current += 1;
    const requestId = cancelConfirmationRequestRef.current;
    const routeToken = saveRouteContextRef.current.token;
    cancelConfirmationRef.current?.destroy?.();
    cancelConfirmationRef.current = modal.confirm({
      title: t('flowEditor.modalCancelEditTitle'),
      content: isCreateMode
        ? t('flowEditor.modalCancelEditContentCreate')
        : t('flowEditor.modalCancelEditContentEdit'),
      okText: t('flowEditor.modalDiscardChanges'),
      okButtonProps: { danger: true },
      cancelText: t('flowEditor.modalKeepEditing'),
      onOk: () => {
        if (
          cancelConfirmationRequestRef.current !== requestId
          || !confirmationAuthorityRef.current.allowed
          || confirmationAuthorityRef.current.epoch !== authorityEpoch
          || !pageMountedRef.current
          || saveRouteContextRef.current.token !== routeToken
        ) {
          return;
        }
        cancelConfirmationRef.current = null;
        invalidatePendingDraftSave();
        return cancelEdit();
      },
    });
  }, [cancelEdit, invalidatePendingDraftSave, isCreateMode, modal, t]);

  const publishTeamDraft = useCallback(async (): Promise<void> => {
    if (!pageMountedRef.current) {
      return;
    }
    const requestId = ++teamPublishRequestRef.current;
    const routeToken = saveRouteContextRef.current.token;
    const editContextToken = saveContextRef.current.token;
    const ownsPublish = (): boolean => (
      teamPublishRequestRef.current === requestId
      && pageMountedRef.current
      && saveRouteContextRef.current.token === routeToken
      && saveContextRef.current.token === editContextToken
    );
    const ok = await saveFlow({
      publish: true,
      shouldApplyResult: ownsPublish,
      shouldApplyVersionsResult: () => saveRouteContextRef.current.token === routeToken,
    });
    if (ok && ownsPublish()) {
      setIsEditing(false);
    }
  }, [saveFlow, setIsEditing]);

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

  const currentDraftContent = (): string => {
    const runtime = saveRuntimeRef.current;
    return runtime.showYaml
      ? (yamlEditorRef.current?.getValue() ?? yamlEditorValueRef.current)
      : runtime.buildFlowYaml();
  };

  const enqueuePreparedDraftSave = useCallback((
    content: string,
    token: SaveContextToken,
  ): Promise<boolean> => {
    const existing = saveCoordinatorRef.current;
    if (existing?.token === token) {
      if (existing.latestContent !== content || existing.latestFields !== saveRuntimeRef.current.fields) {
        existing.latestFields = saveRuntimeRef.current.fields;
        existing.latestContent = content;
        existing.queuedContent = content;
      }
      return existing.completion;
    }

    const coordinator: DraftSaveCoordinator = {
      token,
      routeToken: saveRouteContextRef.current.token,
      latestContent: content,
      latestFields: saveRuntimeRef.current.fields,
      queuedContent: null,
      completion: Promise.resolve(false),
    };
    saveCoordinatorRef.current = coordinator;
    const drain = async (): Promise<boolean> => {
      let nextContent = content;
      while (true) {
        if (saveContextRef.current.token !== token) {
          return false;
        }
        const executingContent = nextContent;
        const executingFields = saveRuntimeRef.current.fields;
        let confirmedContent = executingContent;
        let confirmedFields = executingFields;
        let finalizing = false;
        let ok = false;
        let didFail = false;
        let failure: unknown;
        try {
          ok = await saveRuntimeRef.current.saveFlow({
            publish: false,
            flowYamlOverride: executingContent,
            shouldApplyResult: () => saveContextRef.current.token === token,
            shouldApplyVersionsResult: () => (
              saveRouteContextRef.current.token === coordinator.routeToken
            ),
            shouldFinalizeResult: () => {
              if (
                saveContextRef.current.token !== token
                || coordinator.latestContent !== executingContent
              ) {
                return false;
              }
              const runtime = saveRuntimeRef.current;
              finalizing = currentDraftContent() === executingContent && runtime.fields === executingFields;
              return finalizing;
            },
            applyResultState: (apply) => {
              flushSync(apply);
              if (finalizing) {
                // The server can normalize the submitted catalog or graph fields.
                confirmedContent = currentDraftContent();
                confirmedFields = saveRuntimeRef.current.fields;
              }
            },
          });
        } catch (error) {
          didFail = true;
          failure = error;
        }

        if (saveContextRef.current.token !== token) {
          if (didFail) throw failure;
          return ok;
        }
        const queuedContent = coordinator.queuedContent;
        coordinator.queuedContent = null;
        if (queuedContent !== null && (queuedContent !== nextContent || coordinator.latestFields !== executingFields)) {
          nextContent = queuedContent;
          continue;
        }
        if (didFail) throw failure;
        if (ok && coordinator.latestContent === nextContent) {
          const runtime = saveRuntimeRef.current;
          if (
            currentDraftContent() === confirmedContent
            && runtime.fields === confirmedFields
            && runtime.contextToken === token
            && runtime.isEditing
            && !runtime.isReadOnly
          ) {
            runtime.setIsEditing(false);
          }
        }
        return ok;
      }
    };
    coordinator.completion = drain().finally(() => {
      if (saveCoordinatorRef.current === coordinator) {
        saveCoordinatorRef.current = null;
      }
    });
    return coordinator.completion;
  }, []);

  const saveCurrentDraftAndFinishEditing = useCallback(async (): Promise<boolean> => {
    const runtime = saveRuntimeRef.current;
    if (!runtime.isEditing || runtime.isReadOnly) {
      return false;
    }
    const content = currentDraftContent();
    const existing = saveCoordinatorRef.current;
    if (existing?.token === runtime.contextToken && existing.latestContent === content && existing.latestFields === runtime.fields) {
      return existing.completion;
    }

    if (runtime.showYaml) {
      if (yamlAutoApplyTimerRef.current) {
        clearTimeout(yamlAutoApplyTimerRef.current);
        yamlAutoApplyTimerRef.current = null;
      }
      let applied = false;
      flushSync(() => {
        yamlEditorValueRef.current = content;
        setYamlEditorValue(content);
        applied = runtime.importFlowYaml(content, {
          silent: false,
          preserveSelectedNodeId: true,
          preservePositionsIfStructureUnchanged: false,
        });
      });
      if (!applied) {
        const coordinator = saveCoordinatorRef.current;
        if (coordinator?.token === runtime.contextToken) {
          coordinator.latestContent = content;
          coordinator.latestFields = runtime.fields;
          coordinator.queuedContent = null;
        }
        return false;
      }
      yamlDirtyRef.current = false;
      yamlAppliedFromEditorRef.current = true;
    }
    return enqueuePreparedDraftSave(content, runtime.contextToken);
  }, [enqueuePreparedDraftSave]);

  const scheduleYamlAutoApply = (value: string): void => {
    clearYamlAutoApplyTimer();
    const state = yamlStateRef.current;
    if (!state.showYaml || !state.isEditing || state.isReadOnly) {
      return;
    }
    yamlAutoApplyTimerRef.current = setTimeout(() => {
      yamlAutoApplyTimerRef.current = null;
      // Silent auto-apply приземляет текстовые правки (title/description/instruction)
      // в nodes/flowMeta, удерживая инспектор live; ELK-relayout пропускается, если
      // структура графа не изменилась (сохраняет ручную раскладку нод).
      applyYamlEditorValue(value, { silent: true, preservePositionsIfStructureUnchanged: true });
    }, YAML_AUTO_APPLY_DELAY_MS);
  };

  const handleYamlEditorChange = (value: string | undefined): void => {
    if (yamlSyncingRef.current) return;
    const nextValue = value ?? '';
    yamlEditorValueRef.current = nextValue;
    yamlDirtyRef.current = true;
    yamlAppliedFromEditorRef.current = false;
    setYamlEditorValue(nextValue);
    editor.setValidationDraft?.(nextValue);
    scheduleYamlAutoApply(nextValue);
  };

  useEffect(() => clearYamlAutoApplyTimer, []);

  const canvasCardRef = useRef<HTMLDivElement>(null);
  const debugFlowTarget = flowMeta.canonicalName || flowMeta.flowId;
  const problemCount = validationErrors.length;
  useEffect(() => {
    if (problemCount === 0 && !editor.validationLoading) {
      problemFocusNodeIdRef.current = null;
    }
  }, [problemCount, editor.validationLoading]);
  useEffect(() => {
    const nodeId = problemFocusNodeIdRef.current;
    if (nodeId && !validationIssues.some((issue) => issue.nodeId === nodeId)) {
      problemFocusNodeIdRef.current = null;
      problemFocusPendingRef.current = false;
      setPendingProblemNodeId(null);
    }
  }, [validationIssues]);
  const validationErrorCountByNode = useMemo(() => {
    const counts = new Map<string, number>();
    validationIssues.forEach((issue) => {
      if (issue.nodeId) {
        counts.set(issue.nodeId, (counts.get(issue.nodeId) ?? 0) + 1);
      }
    });
    return counts;
  }, [validationIssues]);
  const canShowDebugRun = canOpenDebugRun({
    canManageCatalog,
    debugFlowTarget,
    isCreateMode,
    startedInCreateMode,
    status: currentStatus,
  });
  const [isCanvasFullscreen, toggleCanvasFullscreen] = useFullscreen(canvasCardRef);
  const flowCanvasKey = nodes[0]?.data?.edgeDirection || 'none';
  const handleFlowInit = useCallback((instance: ReactFlowInstance) => {
    setFlowInstanceRef.current(instance);
    setActiveFlowCanvasKey(flowCanvasKey);
  }, [flowCanvasKey]);

  useEffect(() => {
    if (!flowInstance || activeFlowCanvasKey !== flowCanvasKey || layoutRevision === 0) return;
    if (problemFocusNodeIdRef.current) {
      problemFocusPendingRef.current = true;
      setPendingProblemNodeId(problemFocusNodeIdRef.current);
      return;
    }
    if (problemFocusPendingRef.current) return;
    const timer = setTimeout(() => {
      layoutFitTimerRef.current = null;
      void flowInstance.fitView({ duration: 400, padding: 0.15 });
    }, 100);
    layoutFitTimerRef.current = timer;
    return () => {
      clearTimeout(timer);
      if (layoutFitTimerRef.current === timer) layoutFitTimerRef.current = null;
    };
  }, [activeFlowCanvasKey, flowCanvasKey, flowInstance, layoutRevision]);

  const isPanelVisible = (key: string): boolean => visiblePanels.includes(key);
  const togglePanel = (key: string): void => {
    setVisiblePanels((current) => (
      current.includes(key)
        ? current.filter((item) => item !== key)
        : [...current, key]
    ));
  };
  const toggleProblems = (): void => {
    setVisiblePanels((current) => (
      current.includes('validation')
        ? current.filter((item) => item !== 'validation')
        : [...current, 'validation']
    ));
  };
  const clearProblemFocus = (): void => {
    problemFocusNodeIdRef.current = null;
    problemFocusPendingRef.current = false;
    setPendingProblemNodeId(null);
  };
  const handleProblemClick = (issue: ValidationIssue): void => {
    if (issue.yamlPosition) {
      pendingYamlIssueRef.current = issue;
      setShowYaml(true);
      focusYamlProblem();
      return;
    }
    if (!issue.nodeId || !nodes.some((node) => node.id === issue.nodeId)) {
      return;
    }
    setNodes((current) => current.map((node) => ({
      ...node,
      selected: node.id === issue.nodeId,
    })));
    groupExpansion.expand(nodes.find((node) => node.id === issue.nodeId)?.data.groupId);
    setSelectedNodeId(issue.nodeId);
    setContextMenu(null);
    if (showYaml) {
      setFlowInstance(null);
    }
    setShowYaml(false);
    setVisiblePanels((current) => (
      current.includes('inspector') ? current : [...current, 'inspector']
    ));
    if (layoutFitTimerRef.current !== null) {
      clearTimeout(layoutFitTimerRef.current);
      layoutFitTimerRef.current = null;
    }
    problemFocusPendingRef.current = true;
    problemFocusNodeIdRef.current = issue.nodeId;
    setPendingProblemNodeId(issue.nodeId);
  };

  const flowActions: Array<{
    key: string;
    label: string;
    icon?: JSX.Element;
    disabled?: boolean;
  }> = !isEditing ? [
    ...(canManageCatalog && currentStatus === 'draft' ? [{
      key: 'edit', icon: <EditOutlined />, label: t('common.edit'), disabled: !canEditCurrentDraft,
    }] : []),
    ...(canShowDebugRun ? [{
      key: 'debug', icon: <BugOutlined />, label: t('flowEditor.btnDebugRun'),
    }] : []),
    ...(canManageCatalog && currentStatus === 'draft' ? [{
      key: 'publish', icon: flowMeta.scope === 'team' ? <UploadOutlined /> : <GithubOutlined />,
      label: t(flowMeta.scope === 'team' ? 'flowEditor.btnPublish' : 'flowEditor.btnRequestPublication'),
      disabled: !canEditCurrentDraft,
    }] : []),
    ...(canManageCatalog && currentStatus === 'draft' && canWithdrawPublication ? [{
      key: 'withdraw', label: t('flowEditor.btnWithdrawPublication'),
    }] : []),
    ...(canManageCatalog && currentStatus !== 'draft' && !draftForMajor ? [{
      key: 'create-version', icon: <PlusOutlined />,
      label: t('flowEditor.createNewVersion', { version: nextDraftVersion }),
    }] : []),
  ] : [];
  const singleFlowAction = flowActions.length === 1 ? flowActions[0] : undefined;
  const onFlowAction = (key: string): void => {
    if (key === 'edit') beginEditDraft();
    else if (key === 'publish') {
      if (flowMeta.scope === 'team') void publishTeamDraft();
      else openPublishDialog();
    } else if (key === 'withdraw') void withdrawPublication();
    else if (key === 'create-version') startDraftFromPublished();
  };

  const handleOutlineSelect = (nodeId: string): void => {
    clearProblemFocus();
    groupExpansion.expand(nodes.find((node) => node.id === nodeId)?.data.groupId);
    setSelectedNodeId(nodeId);
    problemFocusPendingRef.current = true;
    setPendingProblemNodeId(nodeId);
    setContextMenu(null);
  };

  // Click-in-YAML → выделение ноды на графе + Ctrl/Cmd+S → apply YAML + save.
  // Порт 1:1 из frontend/src/pages/FlowEditor.jsx:234-256.
  const handleYamlEditorMount = (monacoEditor: MonacoYamlEditor, monaco: MonacoNs): void => {
    yamlEditorRef.current = monacoEditor;
    monacoEditor.onDidDispose?.(() => {
      if (yamlEditorRef.current === monacoEditor) yamlEditorRef.current = null;
    });
    monacoEditor.addCommand(monaco.KeyMod.CtrlCmd | monaco.KeyCode.KeyS, async () => {
      await saveCurrentDraftAndFinishEditing();
    });
    monacoEditor.onDidChangeCursorPosition((event) => {
      if (yamlSyncingRef.current) return;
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
    syncYamlEditorValue(yamlEditorValueRef.current);
    focusYamlProblem();
  };

  function focusYamlProblem(): void {
    const issue = pendingYamlIssueRef.current;
    const instance = yamlEditorRef.current;
    if (!issue?.yamlPosition || !instance) return;
    pendingYamlIssueRef.current = null;
    // A click on an old result must not move the cursor in a newer buffer.
    if (instance.getValue() !== issue.yamlSource) return;
    const { line, column } = issue.yamlPosition;
    instance.setSelection?.({ startLineNumber: line, startColumn: column, endLineNumber: line, endColumn: column + 1 });
    instance.revealPositionInCenter?.({ lineNumber: line, column });
    instance.focus?.();
  }

  useEffect(() => {
    if (!showYaml) {
      yamlGraphValueRef.current = null;
      return;
    }
    // Сохранённый снимок в режиме просмотра всегда авторитетен.
    if (!isEditing) {
      yamlDirtyRef.current = false;
      yamlAppliedFromEditorRef.current = false;
      yamlGraphValueRef.current = null;
      const viewYaml = rawFlowYaml || buildFlowYaml();
      syncYamlEditorValue(viewYaml);
      return;
    }
    // Validation and selection recreate buildFlowYaml too. Compare the graph's
    // content so those renders never replace Monaco's text, cursor or undo stack.
    const viewYaml = buildFlowYaml();
    const graphChanged = yamlGraphValueRef.current !== viewYaml;
    yamlGraphValueRef.current = viewYaml;
    // Не затираем текст, который правит пользователь (dirty), и пропускаем один sync
    // сразу после apply из редактора (иначе buildFlowYaml() затрёт только что введённое).
    if (yamlDirtyRef.current) {
      return;
    }
    if (yamlAppliedFromEditorRef.current) {
      yamlAppliedFromEditorRef.current = false;
      return;
    }
    if (!graphChanged) {
      return;
    }
    syncYamlEditorValue(viewYaml);
  }, [showYaml, isEditing, rawFlowYaml, buildFlowYaml, syncYamlEditorValue]);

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

  const nodesForCanvas = useMemo<FlowGraphNode[]>(() => {
    if (layoutPending && !hasLayoutForCurrentNodes) {
      return [];
    }
    const editorNodes = nodes.map((node) => ({
      ...node,
      dragHandle: '.flow-node-drag-handle',
      data: {
        ...node.data,
        connectionInProgress: Boolean(connectionSourceNodeId),
        validationErrorCount: validationErrorCountByNode.get(node.id) ?? 0,
      },
    }));
    if (!connectionSourceNodeId) {
      if (!recentExistingConnection) {
        return editorNodes;
      }
      return editorNodes.map((node) => node.id === recentExistingConnection.target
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
      return editorNodes;
    }
    const sourceNode = nodes.find((node) => node.id === connectionSourceNodeId);
    const options = getRouteOptions(sourceNode);
    if (!sourceNode || options.length === 0) {
      return editorNodes;
    }
    return editorNodes.map((node) => {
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
  }, [connectionSourceNodeId, getRouteOptions, hasLayoutForCurrentNodes, isReadOnly, layoutPending, nodes, recentExistingConnection, validationErrorCountByNode]);

  const edgesForCanvas = useMemo(() => {
    const sourceId = connectionSourceNodeId ?? recentExistingConnection?.source ?? selectedNodeId;
    if (!sourceId) {
      return edges;
    }
    const isSelectedNodeHighlight = !connectionSourceNodeId && !recentExistingConnection;
    const sourceNode = nodes.find((node) => node.id === sourceId);
    const routeKeys = connectionSourceNodeId && sourceNode
      ? getRouteOptions(sourceNode).map((option) => option.value)
      : recentExistingConnection ? [recentExistingConnection.routeKey] : [];
    return edges.map((edge) => {
      const routeKey = typeof edge.label === 'string' ? edge.label : '';
      const isHighlighted = isSelectedNodeHighlight
        ? edge.source === sourceId
        : edge.source === sourceId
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
        ...(!isSelectedNodeHighlight ? {
          data: {
            ...edge.data,
            existingConnectionTooltip: t('flowEditor.connectionAlreadyExistsShort', { routes: routeKey }),
          },
        } : {}),
      };
    });
  }, [connectionSourceNodeId, edges, getRouteOptions, nodes, recentExistingConnection, selectedNodeId, t]);

  const groupedGraph = useGroupedFlowGraph({
    nodes: nodesForCanvas, edges: edgesForCanvas, groups: flowMeta.groups,
    expanded: groupExpansion.expanded, toggle: groupExpansion.toggle, direction: graphDirection,
  });

  useEffect(() => {
    if (!groupedGraph.revision || groupedGraph.pending || !flowInstance || showYaml || problemFocusPendingRef.current) return;
    const timer = setTimeout(() => { void flowInstance.fitView({ duration: 300, padding: 0.15 }); }, 50);
    return () => clearTimeout(timer);
  }, [groupedGraph.revision, groupedGraph.pending, flowInstance, showYaml]);

  useEffect(() => {
    if (!pendingProblemNodeId || showYaml || !flowInstance || activeFlowCanvasKey !== flowCanvasKey || layoutPending || groupedGraph.pending) {
      return;
    }
    const targetNode = (groupedGraph.revision ? groupedGraph.nodes : nodes).find((node) => node.id === pendingProblemNodeId);
    if (!targetNode) return;
    if (targetNode) {
      const focused = flowInstance.fitView({
        nodes: [targetNode],
        duration: 400,
        padding: 1.25,
        maxZoom: 1.2,
      });
      if (!focused) return;
    }
    problemFocusPendingRef.current = false;
    setPendingProblemNodeId(null);
  }, [activeFlowCanvasKey, flowCanvasKey, flowInstance, layoutPending, nodes, pendingProblemNodeId, showYaml, groupedGraph.pending, groupedGraph.revision]);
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
      {permissionVisible && (
        <FlowEditorLeaveDialog dirty={editor.hasUnsavedChanges(showYaml || yamlDirtyRef.current ? yamlEditorValue : undefined)} />
      )}
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Space>
            {singleFlowAction?.key === 'debug' ? (
              <RouterButton type="primary" icon={singleFlowAction.icon} disabled={singleFlowAction.disabled}
                to={`/flow-debug?flowId=${encodeURIComponent(debugFlowTarget)}`}>
                {singleFlowAction.label}
              </RouterButton>
            ) : singleFlowAction ? (
              <Button
                type="primary"
                icon={singleFlowAction.icon}
                disabled={singleFlowAction.disabled}
                onClick={() => onFlowAction(singleFlowAction.key)}
              >
                {singleFlowAction.label}
              </Button>
            ) : flowActions.length > 1 && (
              <Dropdown trigger={['click']} menu={{ items: flowActions.map((action) => action.key === 'debug' ? { ...action, onClick: followMenuLinkOnEnter, label: <Link className="hg-menu-link" to={`/flow-debug?flowId=${encodeURIComponent(debugFlowTarget)}`}>{action.label}</Link> } : action), onClick: ({ key }) => onFlowAction(key) }}>
                <Button type="primary" icon={<HolderOutlined aria-hidden="true" />}>
                  {t('common.actions')} <DownOutlined />
                </Button>
              </Dropdown>
            )}
            {canManageCatalog && isEditing && (
              <>
                <Button
                  onClick={openDiscardConfirmation}
                >
                  {t('common.cancel')}
                </Button>
                <Button
                  type="primary"
                  disabled={currentStatus === 'draft' && !canEditCurrentDraft}
                  onClick={() => saveCurrentDraftAndFinishEditing()}
                >
                  {t('common.save')}
                </Button>
              </>
            )}

          </Space>
        </div>
      </HeaderActionsPortal>

      <div className="flow-editor-workspace">
        <CollapsiblePanel as="aside" side="left" label={t('flowEditor.panelFlow')} collapsed={!isPanelVisible('library')}
          testId="flow-panel-left" onExpand={() => togglePanel('library')} className="flow-editor-left-column">
            <FlowWorkspacePanel
              side="left" title={t('flowEditor.panelFlow')}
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
                        groups={flowMeta.groups}
                        expandedGroups={groupExpansion.expanded}
                        onToggleGroup={groupExpansion.toggle}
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
        </CollapsiblePanel>

        <section
          ref={canvasCardRef}
          className={`flow-editor-center-column flow-canvas-card-shell${isCanvasFullscreen ? ' is-fullscreen' : ''}`}
          aria-label={t('flowEditor.ariaCanvasWorkspace')}
        >
          <Card className="flow-editor-center-card flow-canvas-card">
            <div className="flow-debugger-panel-head flow-editor-center-head">
              <div className="flow-editor-center-title">
                <Text strong style={{ fontSize: 12 }}>{t('flowEditor.panelFlow')}</Text>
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
            <div className="flow-editor-center-toolbar">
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
              <FlowValidationStatus
                loading={editor.validationLoading}
                checking={editor.validationChecking}
                hasResult={editor.validationHasResult}
                error={editor.validationError}
                problemCount={problemCount}
                problemsVisible={isPanelVisible('validation')}
                onToggleProblems={toggleProblems}
                onRetry={editor.retryValidation}
              />
            </div>
            <div className="flow-canvas" ref={flowWrapperRef}>
              {showYaml ? (
                <Editor
                  key={saveContextIdentity}
                  height="100%"
                  language="yaml"
                  beforeMount={configureMonacoThemes}
                  onMount={handleYamlEditorMount}
                  theme={monacoTheme}
                  defaultValue={yamlEditorValue}
                  onChange={handleYamlEditorChange}
                  options={{ ...YAML_VIEW_OPTIONS, readOnly: isReadOnly } as unknown as Record<string, unknown>}
                />
              ) : (
                <>
                  <ReactFlow
                    key={flowCanvasKey}
                    nodes={groupedGraph.nodes}
                    edges={groupedGraph.edges}
                    edgeTypes={edgeTypes}
                    connectionMode={ConnectionMode.Loose}
                    onNodesChange={(changes) => onNodesChange(groupedGraph.toCanonicalChanges(changes))}
                    onNodeDragStop={onNodeDragStop}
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
                      if (!nodes.some((node) => node.id === connection.source) || !nodes.some((node) => node.id === connection.target)) return;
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
                    minZoom={groupedGraph.revision ? 0.05 : FLOW_EDITOR_MIN_ZOOM}
                    fitView
                    onInit={handleFlowInit}
                    onMoveStart={(event) => {
                      if (event) clearProblemFocus();
                    }}
                    onConnectStart={(_, params) => handleConnectStart(params?.nodeId)}
                    onConnectEnd={clearConnectionCandidates}
                    onNodeClick={(_, node) => {
                      if (node.data?.groupView) return;
                      clearProblemFocus();
                      setSelectedNodeId(node.id);
                      setContextMenu(null);
                    }}
                    onPaneClick={() => {
                      clearProblemFocus();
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
                      if (isReadOnly || node.data?.groupView) {
                        return;
                      }
                      event.preventDefault();
                      clearProblemFocus();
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
                    <Controls
                      onZoomIn={clearProblemFocus}
                      onZoomOut={clearProblemFocus}
                      onFitView={clearProblemFocus}
                    />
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
                        disabled={isReadOnly}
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
                          if (!confirmationAuthorityRef.current.allowed) return;
                          const authorityEpoch = confirmationAuthorityRef.current.epoch;
                          const routeToken = saveRouteContextRef.current.token;
                          const targetId = contextMenu.nodeId || selectedNodeId;
                          setContextMenu(null);
                          modal.confirm({
                            title: t('flowEditor.modalDeleteNodeTitle'),
                            content: t('flowEditor.modalDeleteNodeContent', { nodeId: targetId }),
                            okText: t('common.delete'),
                            cancelText: t('common.cancel'),
                            okButtonProps: { danger: true },
                            onOk: () => {
                              if (!pageMountedRef.current || !confirmationAuthorityRef.current.allowed
                                  || confirmationAuthorityRef.current.epoch !== authorityEpoch
                                  || saveRouteContextRef.current.token !== routeToken) return;
                              removeNodeById(targetId);
                            },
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
          <CollapsiblePanel side="bottom" label={t('flowEditor.panelProblems')}
            railLabel={<>{t('flowEditor.panelProblems')} <span className="flow-problems-count">{problemCount}</span></>}
            collapsed={!isPanelVisible('validation')} onExpand={toggleProblems}
            testId="flow-panel-bottom" className="flow-problems-shell">
            <section
              id="flow-validation-problems"
              className={`flow-problems${problemCount ? ' has-errors' : ''}`}
              aria-label={t('flowEditor.panelProblems')}
            >
              <div className="flow-problems-header">
                <h3>{t('flowEditor.panelProblems')}</h3>
                <span className="flow-problems-count">{problemCount}</span>
                <button
                  type="button"
                  className="flow-problems-close"
                  aria-label={`${t('common.close')}: ${t('flowEditor.panelProblems')}`}
                  title={t('common.close')}
                  onClick={toggleProblems}
                >
                  <CloseOutlined aria-hidden="true" />
                </button>
              </div>
              <div className="flow-problems-body">
                <List
                  className="flow-validation-list"
                  dataSource={validationIssues}
                  locale={{ emptyText: editor.validationLoading ? t('flowEditor.validationUpdating') : t('flowEditor.validationNoErrors') }}
                  renderItem={(issue) => {
                    const text = issue.fromServer ? formatValidationMessage(issue.message, t) : issue.message;
                    const nodeTitle = nodes.find(node => node.id === issue.nodeId)?.data.title;
                    return (
                      <List.Item className="flow-validation-item">
                        <CloseCircleOutlined className="flow-validation-icon" aria-hidden="true" />
                        <div className="flow-validation-diagnostic">
                          {issue.nodeId || issue.yamlPosition ? (
                            <button
                              type="button"
                              className="flow-validation-link"
                              onClick={() => handleProblemClick(issue)}
                            >
                              {nodeTitle && <strong>{nodeTitle}</strong>}
                              <span>{text}</span>
                              {issue.nodeId && <span className="flow-validation-node-id">{issue.nodeId}</span>}
                            </button>
                          ) : text}
                          {issue.fromServer && text !== issue.message && <details>
                            <summary>{t('flowDiagnostics.details')}</summary>
                            <pre>{issue.message}</pre>
                          </details>}
                        </div>
                      </List.Item>
                    );
                  }}
                />
              </div>
            </section>
          </CollapsiblePanel>
        </section>

        <CollapsiblePanel as="aside" side="right" label={t('flowEditor.panelInspector')} collapsed={!isPanelVisible('inspector')}
          testId="flow-panel-right" onExpand={() => togglePanel('inspector')} className="flow-editor-right-column">
            <FlowWorkspacePanel
              side="right" title={t('flowEditor.panelInspector')}
              className="flow-workspace-panel--inspector"
              onHide={() => togglePanel('inspector')}
            >
              {!selectedNode ? (
                <div className="flow-panel-empty">{t('flowEditor.emptySelectNodeInspect')}</div>
              ) : (
                <NodeEditPanel editor={editor} />
              )}
            </FlowWorkspacePanel>
        </CollapsiblePanel>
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
