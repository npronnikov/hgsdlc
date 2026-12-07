/**
 * useFlowEditor — композитор editor'а flow.
 *
 * Собирает 5 под-хуков (catalog/versions/nodes/yaml/publication) в единый API,
 * владеет корневым state (flowMeta, isEditing, graphDirection), проводит loadFlow
 * при смене flowId и валидирует граф. Цель: композитор < 250 строк, каждая
 * типовая доработка решается чтением ≤ 2 файлов одной папки hooks/.
 *
 * Раньше — god-file 1346 строк (frontend/src/hooks/useFlowEditor.js).
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { flushSync } from 'react-dom';
import { useNavigate, type NavigateOptions } from 'react-router-dom';
import { useTranslation } from 'react-i18next';

import { message } from '@shared/index';
import { useAuth, hasPermission } from '@shared/index';
import { useThemeMode, getMonacoThemeName } from '@shared/index';
import { fetchRuntimeSettings } from '@shared/api/lookups';

import { loadFlow as loadFlowApi, withdrawFlowPublication } from '../api';
import { flowResponseToMetaPatch } from '../api/flowApi';
import { editorDraftFields, emptyFlow } from '../model/flowModel';
import { readYamlDiagnostics, serverValidationIssue } from '../model/validationDiagnostics';
import { parseFlowYaml, validateFlowIssues } from '../../lib';
import type {
  EdgeDirection,
  FlowGraphNode,
  FlowMetadata,
  CatalogItem,
  SelectOption,
  FlowVersionOption,
  PendingConnection,
  FlowContextMenu,
  ValidationIssue,
} from '../../lib/types';
import { useFlowCatalog } from './useFlowCatalog';
import { useFlowVersions } from './useFlowVersions';
import { useFlowNodes } from './useFlowNodes';
import { buildFlowYamlFromGraph, useFlowYaml, type ImportFlowYamlOptions } from './useFlowYaml';
import { useFlowValidation } from './useFlowValidation';
import type { FlowValidationResponse } from '../api/flowApi';
import { useFlowPublication } from './useFlowPublication';

export interface UseFlowEditorArgs {
  flowId: string | undefined;
  isCreateMode: boolean;
}

export interface UseFlowEditorResult {
  // core state
  draftIdentity: string;
  hasUnsavedChanges: (pendingYaml?: string) => boolean;
  flowMeta: FlowMetadata;
  setFlowMeta: (updater: (prev: FlowMetadata) => FlowMetadata) => void;
  isEditing: boolean;
  setIsEditing: (value: boolean) => void;
  isCreateMode: boolean;
  canManageCatalog: boolean;
  monacoTheme: string;
  graphDirection: EdgeDirection;
  setGraphDirection: (direction: EdgeDirection) => void;
  // catalog
  skillsCatalog: CatalogItem[];
  subagentsCatalog: CatalogItem[];
  mcpServersCatalog: CatalogItem[];
  skillOptions: SelectOption[];
  subagentOptions: SelectOption[];
  mcpServerOptions: SelectOption[];
  retryableNodeErrorCodes: string[];
  // versions
  versionOptions: FlowVersionOption[];
  flowVersion: string;
  setFlowVersion: (value: string) => void;
  baseVersion: string;
  currentStatus: string;
  resourceVersion: number;
  flowVersionLabel: string;
  publishLabel: string;
  releaseLabel: string;
  nextDraftVersion: string;
  latestPublishedVersion: string;
  draftForMajor: ReturnType<typeof useFlowVersions>['draftForMajor'];
  canEditCurrentDraft: boolean;
  canDeleteDraft: boolean;
  canWithdrawPublication: boolean;
  withdrawPublication: () => Promise<void>;
  handleVersionSelect: ReturnType<typeof useFlowVersions>['handleVersionSelect'];
  startDraftFromPublished: () => Promise<void>;
  beginEditDraft: () => Promise<void>;
  /** Отмена правок, возврат к сохранённой/опубликованной версии. Порт useFlowEditor.js:701-725. */
  cancelEdit: () => Promise<boolean>;
  // nodes
  nodes: FlowGraphNode[];
  setNodes: ReturnType<typeof useFlowNodes>['setNodes'];
  onNodesChange: ReturnType<typeof useFlowNodes>['onNodesChange'];
  onNodeDragStop: ReturnType<typeof useFlowNodes>['onNodeDragStop'];
  layoutPending: boolean;
  layoutRevision: number;
  hasLayoutForCurrentNodes: boolean;
  edges: ReturnType<typeof useFlowNodes>['edges'];
  nodeIdOptions: SelectOption[];
  selectedNodeId: string | null;
  setSelectedNodeId: (id: string | null) => void;
  selectedNode: FlowGraphNode | undefined;
  selectedNodeKind: string;
  showExecutionContextEditor: boolean;
  nodeIdDraft: string;
  setNodeIdDraft: (value: string) => void;
  canEditNodeId: boolean;
  contextMenu: FlowContextMenu | null;
  setContextMenu: (menu: FlowContextMenu | null) => void;
  pendingConnection: PendingConnection | null;
  setPendingConnection: (conn: PendingConnection | null) => void;
  routeOptions: SelectOption[];
  setRouteOptions: (options: SelectOption[]) => void;
  routeChoice: string | null;
  setRouteChoice: (value: string | null) => void;
  flowWrapperRef: React.RefObject<HTMLDivElement>;
  flowInstance: ReturnType<typeof useFlowNodes>['flowInstance'];
  setFlowInstance: ReturnType<typeof useFlowNodes>['setFlowInstance'];
  updateSelectedNode: ReturnType<typeof useFlowNodes>['updateSelectedNode'];
  renameSelectedNodeId: (nextId: string) => void;
  updateSelectedNodeList: ReturnType<typeof useFlowNodes>['updateSelectedNodeList'];
  addSelectedNodeListItem: ReturnType<typeof useFlowNodes>['addSelectedNodeListItem'];
  removeSelectedNodeListItem: ReturnType<typeof useFlowNodes>['removeSelectedNodeListItem'];
  removeNodeById: (nodeId: string) => void;
  addNode: (kind: string, positionOverride?: { x: number; y: number }) => void;
  getRouteOptions: (node: FlowGraphNode | null | undefined) => SelectOption[];
  applyConnection: (sourceId: string, targetId: string, routeKey: string) => void;
  removeConnection: (edge: { source: string; label?: string | null }) => void;
  // yaml
  rawFlowYaml: string;
  showYaml: boolean;
  setShowYaml: (value: boolean) => void;
  buildFlowYaml: () => string;
  importFlowYaml: (yamlString: string, options?: ImportFlowYamlOptions) => boolean;
  // publication
  publishDialogOpen: boolean;
  setPublishDialogOpen: (open: boolean) => void;
  publishVariant: 'minor' | 'major';
  setPublishVariant: (variant: 'minor' | 'major') => void;
  saveFlow: ReturnType<typeof useFlowPublication>['saveFlow'];
  confirmPublish: () => Promise<void>;
  openPublishDialog: () => void;
  deleteCurrentDraft: () => Promise<void>;
  // validation
  validationIssues: ValidationIssue[];
  validationErrors: string[];
  validationLoading: boolean;
  validationChecking: boolean;
  validationHasResult: boolean;
  validationError: string | null;
  retryValidation: () => void;
  setValidationDraft: (yaml: string) => void;
  normalizedAssignments: FlowValidationResponse['normalized_assignments'];
  isReadOnly: boolean;
  // meta handlers
  updateFlowMeta: (updates: Partial<FlowMetadata>) => void;
  handleFlowIdChange: (value: string) => void;
  handleScopeChange: (value: string) => void;
  handleStartNodeChange: (value: string) => void;
  handleFailureNodeChange: (value: string) => void;
}

// applyCatalogIdInput / applyCatalogScopeChange — passthrough из catalog/lib.
import {
  applyCatalogIdInput,
  applyCatalogScopeChange,
  type CatalogScope,
} from '@domains/catalog/lib';

const emptyDraft = {
  graph: buildFlowYamlFromGraph([], emptyFlow, '0.1'),
  yaml: '',
  fields: editorDraftFields(emptyFlow, []),
};

export function useFlowEditor({ flowId, isCreateMode }: UseFlowEditorArgs): UseFlowEditorResult {
  const { user, token } = useAuth();
  const canManageCatalog = hasPermission(user, 'catalog_edit');
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const navigate = useNavigate();
  const { t } = useTranslation();

  const [flowMeta, setFlowMetaState] = useState<FlowMetadata>(emptyFlow);
  const [rawFlowYaml, setRawFlowYaml] = useState('');
  const [isEditing, setIsEditing] = useState<boolean>(false);
  const [savedDraft, setSavedDraft] = useState(emptyDraft);
  const rememberLoadedVersion = useCallback((meta: FlowMetadata, nodes: FlowGraphNode[], version: string, yaml: string) => {
    setSavedDraft({ graph: buildFlowYamlFromGraph(nodes, meta, version), yaml, fields: editorDraftFields(meta, nodes) });
  }, []);
  const navigateAfterEdit = useCallback((path: string, options?: NavigateOptions) => {
    // Remove the guard before the redirect after a save or confirmed discard.
    flushSync(() => setIsEditing(false));
    navigate(path, options);
  }, [navigate]);
  const [graphDirection, setGraphDirection] = useState<EdgeDirection>('TB');
  const [retryableNodeErrorCodes, setRetryableNodeErrorCodes] = useState<string[]>([]);
  const [loadedEditorOwner, setLoadedEditorOwner] = useState<string | null>(null);
  const loadRequestRef = useRef(0);
  const actorId = typeof user?.id === 'string' ? user.id : user?.username || '';
  const editorOwner = JSON.stringify([token || '', actorId, isCreateMode ? 'create' : 'route', flowId ?? '']);
  const validationReady = isCreateMode || loadedEditorOwner === editorOwner;
  const editorOwnerRef = useRef(editorOwner);
  const editorMountedRef = useRef(true);
  editorOwnerRef.current = editorOwner;

  useEffect(() => {
    editorMountedRef.current = true;
    return () => {
      editorMountedRef.current = false;
      loadRequestRef.current += 1;
    };
  }, []);

  const setFlowMeta = (updater: (prev: FlowMetadata) => FlowMetadata): void => {
    setFlowMetaState(updater);
  };

  const updateFlowMeta = (updates: Partial<FlowMetadata>): void => {
    setFlowMetaState((prev) => ({ ...prev, ...updates }));
  };

  const handleFlowIdChange = (value: string): void => {
    updateFlowMeta({ flowId: applyCatalogIdInput(value) });
  };

  const handleScopeChange = (value: string): void => {
    setFlowMetaState((prev) => {
      const next = applyCatalogScopeChange(value as CatalogScope, prev.flowId);
      return { ...prev, scope: next.scope, flowId: next.id };
    });
  };

  useEffect(() => {
    let isMounted = true;
    fetchRuntimeSettings<{ retryable_node_error_codes?: unknown }>()
      .then((data) => {
        if (!isMounted) {
          return;
        }
        setRetryableNodeErrorCodes(Array.isArray(data?.retryable_node_error_codes)
          ? data.retryable_node_error_codes.map((code) => String(code || '').trim()).filter(Boolean)
          : []);
      })
      .catch(() => {
        if (isMounted) {
          setRetryableNodeErrorCodes([]);
        }
      });
    return () => {
      isMounted = false;
    };
  }, []);

  // ---- nodes slice ----
  const isReadOnly = !isEditing || !canManageCatalog;
  const nodesSlice = useFlowNodes({
    isReadOnly,
    isCreateMode,
    flowMeta,
    setFlowMeta,
    graphDirection,
    setGraphDirection,
  });

  // ---- catalog slice ----
  const catalogSlice = useFlowCatalog({
    codingAgent: flowMeta.codingAgent,
    canManageCatalog,
  });

  // ---- versions slice ----
  const versionsSlice = useFlowVersions({
    rememberLoadedVersion,
    editorOwner,
    flowId,
    isCreateMode,
    canManageCatalog,
    graphDirection,
    flowMeta,
    setFlowMeta,
    setRawFlowYaml,
    setNodes: nodesSlice.setNodes,
    setSelectedNodeId: nodesSlice.setSelectedNodeId,
    isEditing,
    setIsEditing,
  });

  // ---- yaml slice ----
  const yamlSlice = useFlowYaml({
    rawFlowYaml,
    setRawFlowYaml,
    nodes: nodesSlice.nodes,
    flowMeta,
    flowVersion: versionsSlice.flowVersion,
    graphDirection,
    isCreateMode,
    selectedNodeId: nodesSlice.selectedNodeId,
    setFlowMeta,
    setNodes: nodesSlice.setNodes,
    setSelectedNodeId: nodesSlice.setSelectedNodeId,
  });

  const graphYaml = useMemo(() => buildFlowYamlFromGraph(nodesSlice.nodes, flowMeta, versionsSlice.flowVersion),
    [nodesSlice.nodes, flowMeta, versionsSlice.flowVersion]);
  const sourceRef = useRef({ graph: graphYaml, raw: rawFlowYaml, yaml: rawFlowYaml || graphYaml });
  if (sourceRef.current.raw !== rawFlowYaml) {
    sourceRef.current = { graph: graphYaml, raw: rawFlowYaml, yaml: rawFlowYaml || graphYaml };
  } else if (sourceRef.current.graph !== graphYaml) {
    sourceRef.current = { graph: graphYaml, raw: rawFlowYaml, yaml: graphYaml };
  }
  const sourceIdentity = JSON.stringify([editorOwner, versionsSlice.flowVersion, sourceRef.current.yaml]);
  const [validationDraft, setValidationDraftState] = useState<{ source: string; yaml: string } | null>(null);
  const validationYaml = validationDraft?.source === sourceIdentity ? validationDraft.yaml : sourceRef.current.yaml;
  const serverValidation = useFlowValidation({ owner: `${editorOwner}\u0000${user?.username ?? ''}`, version: versionsSlice.flowVersion, yaml: validationYaml, enabled: validationReady });
  const setValidationDraft = (yaml: string) => setValidationDraftState({ source: sourceIdentity, yaml });

  // ---- publication slice ----
  const publicationSlice = useFlowPublication({
    navigateAfterEdit,
    onSaved: (yaml, meta, version) => rememberLoadedVersion(meta, nodesSlice.nodes, version, yaml),
    editorOwner,
    flowId,
    isCreateMode,
    canManageCatalog,
    flowMeta,
    setFlowMeta,
    flowVersion: versionsSlice.flowVersion,
    baseVersion: versionsSlice.baseVersion,
    setFlowVersion: versionsSlice.setFlowVersion,
    setBaseVersion: versionsSlice.setBaseVersion,
    resourceVersion: versionsSlice.resourceVersion,
    setResourceVersion: versionsSlice.setResourceVersion,
    currentStatus: versionsSlice.currentStatus,
    setCurrentStatus: versionsSlice.setCurrentStatus,
    buildFlowYaml: yamlSlice.buildFlowYaml,
    setRawFlowYaml,
    loadFlowVersions: versionsSlice.loadFlowVersions,
    canDeleteDraft: versionsSlice.canDeleteDraft,
    validateBeforeSave: serverValidation.ensureValid,
  });


  // ---- validation (derived) ----
  const localValidationIssues = useMemo(
    () => validationReady ? validateFlowIssues(
      nodesSlice.nodes,
      flowMeta,
      catalogSlice.skillsCatalog,
      catalogSlice.subagentsCatalog,
      t,
      catalogSlice.mcpServersCatalog,
      catalogSlice.mcpServersLoaded,
    ) : [],
    [
      validationReady,
      nodesSlice.nodes,
      flowMeta,
      catalogSlice.skillsCatalog,
      catalogSlice.subagentsCatalog,
      catalogSlice.mcpServersCatalog,
      catalogSlice.mcpServersLoaded,
      t,
    ],
  );
  const yamlDiagnostics = useMemo(() => readYamlDiagnostics(validationYaml, t), [validationYaml, t]);
  const validationIssues = useMemo(() => !validationReady ? [] : yamlDiagnostics.issues.length
    ? yamlDiagnostics.issues
    : [...localValidationIssues, ...serverValidation.errors.map(message => serverValidationIssue(message, yamlDiagnostics.nodeIds))],
  [validationReady, localValidationIssues, serverValidation.errors, yamlDiagnostics]);
  const validationErrors = useMemo(
    () => validationIssues.map((issue) => issue.message),
    [validationIssues],
  );

  // ---- loadFlow: перезагрузка flow с бэка. Используется useEffect'ом на смене
  // flowId и cancelEdit'ом для возврата к сохранённой версии. Порт логики из
  // frontend/src/hooks/useFlowEditor.js:550-661.
  const loadFlow = useCallback(async (flowIdToLoad: string): Promise<boolean> => {
    if (!flowIdToLoad) {
      return false;
    }
    const requestId = ++loadRequestRef.current;
    const requestOwner = editorOwner;
    const shouldApply = (): boolean => (
      editorMountedRef.current
      && requestId === loadRequestRef.current
      && requestOwner === editorOwnerRef.current
    );
    try {
      const data = await loadFlowApi(flowIdToLoad);
      if (!shouldApply()) {
        return false;
      }
      const parsedNodes = parseFlowYaml(data.flow_yaml, data.start_node_id || '', graphDirection);
      if (!shouldApply()) {
        return false;
      }
      setRawFlowYaml(data.flow_yaml ?? '');
      const meta = flowResponseToMetaPatch(data, emptyFlow);
      setFlowMetaState(meta);
      const hasVersion = Object.prototype.hasOwnProperty.call(data, 'version');
      const responseVersion = hasVersion ? String(data.version ?? '') : versionsSlice.flowVersion;
      rememberLoadedVersion(meta, parsedNodes, responseVersion, data.flow_yaml ?? '');
      if (hasVersion) {
        versionsSlice.setFlowVersion(responseVersion);
        versionsSlice.setBaseVersion(responseVersion);
      }
      versionsSlice.setCurrentStatus(data.status || '');
      versionsSlice.setResourceVersion(data.resource_version ?? 0);
      nodesSlice.setNodes(() => parsedNodes);
      nodesSlice.setSelectedNodeId(parsedNodes[0]?.id ?? null);
      setLoadedEditorOwner(requestOwner);
      return true;
    } catch (err) {
      if (!shouldApply()) {
        return false;
      }
      message.errorFrom(err, t('flowEditor.toastFailedLoadFlow'));
      return false;
    }
  }, [editorOwner, graphDirection, nodesSlice, versionsSlice, rememberLoadedVersion, t]);

  // ---- withdrawPublication: автор снимает собственную заявку ----
  const withdrawPublication = useCallback(async (): Promise<void> => {
    const targetId = flowMeta.flowId;
    const version = versionsSlice.flowVersion;
    if (!targetId || !version) return;
    try {
      await withdrawFlowPublication(targetId, version);
      message.success(t('flowEditor.toastPublicationWithdrawn'));
      await loadFlow(targetId);
    } catch (err: unknown) {
      message.errorFrom(err, t('flowEditor.toastWithdrawPublicationFailed'));
    }
  }, [flowMeta.flowId, versionsSlice.flowVersion, loadFlow, t]);

  // ---- loadFlow on flowId/create-mode change ----
  useEffect(() => {
    loadRequestRef.current += 1;
    setLoadedEditorOwner(null);
    setSavedDraft(emptyDraft);
    if (isCreateMode) {
      setFlowMetaState(emptyFlow);
      nodesSlice.setNodes(() => []);
      nodesSlice.setSelectedNodeId(null);
      setRawFlowYaml('');
      versionsSlice.setFlowVersion('0.1');
      versionsSlice.setBaseVersion('0.1');
      versionsSlice.setCurrentStatus('draft');
      versionsSlice.setResourceVersion(0);
      versionsSlice.setVersionOptions(() => []);
      setIsEditing(true);
      return;
    }
    if (!flowId) {
      return;
    }
    setFlowMetaState(emptyFlow);
    nodesSlice.setNodes(() => []);
    nodesSlice.setSelectedNodeId(null);
    setRawFlowYaml('');
    versionsSlice.setFlowVersion('0.1');
    versionsSlice.setBaseVersion('0.1');
    versionsSlice.setCurrentStatus('');
    versionsSlice.setResourceVersion(0);
    versionsSlice.setVersionOptions(() => []);
    setIsEditing(false);
    void loadFlow(flowId);
    void versionsSlice.loadFlowVersions(flowId);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [editorOwner]);

  // ---- cancelEdit: отмена правок, возврат к сохранённой/опубликованной версии.
  // Порт 1:1 из frontend/src/hooks/useFlowEditor.js:701-725.
  const cancelEdit = useCallback(async (): Promise<boolean> => {
    if (isCreateMode) {
      navigateAfterEdit('/flows');
      return true;
    }

    const currentFlowId = flowMeta.flowId || flowId;
    const hasSavedCurrentVersion = versionsSlice.versionOptions.some(
      (option: FlowVersionOption) => option.value === versionsSlice.flowVersion,
    );
    if (currentFlowId && versionsSlice.flowVersion && hasSavedCurrentVersion) {
      return versionsSlice.handleVersionSelect(versionsSlice.flowVersion, { keepEditing: false });
    }
    if (currentFlowId && versionsSlice.latestPublishedVersion) {
      return versionsSlice.handleVersionSelect(versionsSlice.latestPublishedVersion, { keepEditing: false });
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
  }, [isCreateMode, flowMeta.flowId, flowId, versionsSlice, loadFlow, navigateAfterEdit]);

  const handleStartNodeChange = (value: string): void => {
    updateFlowMeta({ startNodeId: value });
    nodesSlice.setNodes((prev) =>
      prev.map((node) => ({
        ...node,
        data: { ...((node.data ?? {}) as FlowGraphNode['data']), isStart: node.id === value },
      })),
    );
  };

  const handleFailureNodeChange = (value: string): void => {
    updateFlowMeta({ failureNodeId: value || '' });
  };

  const canEditNodeId = !isReadOnly && versionsSlice.currentStatus === 'draft';
  const hasUnsavedChanges = (pendingYaml?: string): boolean => {
    const yaml = pendingYaml ?? (rawFlowYaml || graphYaml);
    return !isReadOnly && (
      graphYaml !== savedDraft.graph || editorDraftFields(flowMeta, nodesSlice.nodes) !== savedDraft.fields
      || (yaml !== savedDraft.graph && yaml !== (savedDraft.yaml || savedDraft.graph))
      || (canEditNodeId && !!nodesSlice.selectedNode && nodesSlice.nodeIdDraft !== nodesSlice.selectedNode.id)
    );
  };

  return {
    draftIdentity: editorOwner,
    hasUnsavedChanges,
    flowMeta,
    setFlowMeta,
    isEditing,
    setIsEditing,
    isCreateMode,
    canManageCatalog,
    monacoTheme,
    graphDirection,
    setGraphDirection,
    skillsCatalog: catalogSlice.skillsCatalog,
    subagentsCatalog: catalogSlice.subagentsCatalog,
    mcpServersCatalog: catalogSlice.mcpServersCatalog,
    skillOptions: catalogSlice.skillOptions,
    subagentOptions: catalogSlice.subagentOptions,
    mcpServerOptions: catalogSlice.mcpServerOptions,
    retryableNodeErrorCodes,
    versionOptions: versionsSlice.versionOptions,
    flowVersion: versionsSlice.flowVersion,
    setFlowVersion: versionsSlice.setFlowVersion,
    baseVersion: versionsSlice.baseVersion,
    currentStatus: versionsSlice.currentStatus,
    resourceVersion: versionsSlice.resourceVersion,
    flowVersionLabel: versionsSlice.flowVersionLabel,
    publishLabel: versionsSlice.publishLabel,
    releaseLabel: versionsSlice.releaseLabel,
    nextDraftVersion: versionsSlice.nextDraftVersion,
    latestPublishedVersion: versionsSlice.latestPublishedVersion,
    draftForMajor: versionsSlice.draftForMajor,
    canEditCurrentDraft: versionsSlice.canEditCurrentDraft,
    canDeleteDraft: versionsSlice.canDeleteDraft,
    canWithdrawPublication: versionsSlice.canWithdrawPublication,
    withdrawPublication,
    handleVersionSelect: versionsSlice.handleVersionSelect,
    startDraftFromPublished: versionsSlice.startDraftFromPublished,
    beginEditDraft: versionsSlice.beginEditDraft,
    cancelEdit,
    nodes: nodesSlice.nodes,
    setNodes: nodesSlice.setNodes,
    onNodesChange: nodesSlice.onNodesChange,
    onNodeDragStop: nodesSlice.onNodeDragStop,
    layoutPending: nodesSlice.layoutPending,
    layoutRevision: nodesSlice.layoutRevision,
    hasLayoutForCurrentNodes: nodesSlice.hasLayoutForCurrentNodes,
    edges: nodesSlice.edges,
    nodeIdOptions: nodesSlice.nodeIdOptions,
    selectedNodeId: nodesSlice.selectedNodeId,
    setSelectedNodeId: nodesSlice.setSelectedNodeId,
    selectedNode: nodesSlice.selectedNode,
    selectedNodeKind: nodesSlice.selectedNodeKind,
    showExecutionContextEditor: nodesSlice.showExecutionContextEditor,
    nodeIdDraft: nodesSlice.nodeIdDraft,
    setNodeIdDraft: nodesSlice.setNodeIdDraft,
    canEditNodeId,
    contextMenu: nodesSlice.contextMenu,
    setContextMenu: nodesSlice.setContextMenu,
    pendingConnection: nodesSlice.pendingConnection,
    setPendingConnection: nodesSlice.setPendingConnection,
    routeOptions: nodesSlice.routeOptions,
    setRouteOptions: nodesSlice.setRouteOptions,
    routeChoice: nodesSlice.routeChoice,
    setRouteChoice: nodesSlice.setRouteChoice,
    flowWrapperRef: nodesSlice.flowWrapperRef,
    flowInstance: nodesSlice.flowInstance,
    setFlowInstance: nodesSlice.setFlowInstance,
    updateSelectedNode: nodesSlice.updateSelectedNode,
    renameSelectedNodeId: nodesSlice.renameSelectedNodeId,
    updateSelectedNodeList: nodesSlice.updateSelectedNodeList,
    addSelectedNodeListItem: nodesSlice.addSelectedNodeListItem,
    removeSelectedNodeListItem: nodesSlice.removeSelectedNodeListItem,
    removeNodeById: nodesSlice.removeNodeById,
    addNode: nodesSlice.addNode,
    getRouteOptions: nodesSlice.getRouteOptions,
    applyConnection: nodesSlice.applyConnection,
    removeConnection: nodesSlice.removeConnection,
    rawFlowYaml: yamlSlice.rawFlowYaml,
    showYaml: yamlSlice.showYaml,
    setShowYaml: yamlSlice.setShowYaml,
    buildFlowYaml: yamlSlice.buildFlowYaml,
    importFlowYaml: yamlSlice.importFlowYaml,
    publishDialogOpen: publicationSlice.publishDialogOpen,
    setPublishDialogOpen: publicationSlice.setPublishDialogOpen,
    publishVariant: publicationSlice.publishVariant,
    setPublishVariant: publicationSlice.setPublishVariant,
    saveFlow: publicationSlice.saveFlow,
    confirmPublish: publicationSlice.confirmPublish,
    openPublishDialog: publicationSlice.openPublishDialog,
    deleteCurrentDraft: publicationSlice.deleteCurrentDraft,
    validationIssues,
    validationErrors,
    validationLoading: serverValidation.loading,
    validationChecking: serverValidation.checking,
    validationHasResult: serverValidation.hasResult,
    validationError: serverValidation.error,
    retryValidation: serverValidation.retry,
    setValidationDraft,
    normalizedAssignments: serverValidation.normalizedAssignments,
    isReadOnly,
    updateFlowMeta,
    handleFlowIdChange,
    handleScopeChange,
    handleStartNodeChange,
    handleFailureNodeChange,
  };
}
