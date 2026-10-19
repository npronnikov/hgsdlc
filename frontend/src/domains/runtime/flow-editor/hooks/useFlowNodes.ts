/**
 * useFlowNodes — срез nodes/edges + CRUD + routing + nodeId drafts + context menu.
 *
 * Владеет nodes (useNodesState), selectedNodeId, nodeIdDraft, contextMenu,
 * pendingConnection, routeOptions, routeChoice. Предоставляет add/remove/rename,
 * applyConnection/removeConnection, getRouteOptions, list-item helpers
 * (updateSelectedNodeList/addSelectedNodeListItem/removeSelectedNodeListItem).
 *
 * Срез из useFlowEditor.js (lines 113-126, 156-514, 1077-1098).
 */

import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { useNodesState, type ReactFlowInstance } from 'reactflow';
import { useTranslation } from 'react-i18next';

import { message } from '@shared/index';

import {
  annotateNodeHandleRouteTypes,
  buildEdges,
  buildFlowLayoutSignature,
  buildWorkflowRoutingInputSignature,
  runFlowGraphElkLayout,
  logWorkflowLayoutDebug,
  resolveNodeCollisions,
  syncHumanInputManagedOutputs,
  DEFAULT_REWORK,
  DEFAULT_AI_ROUTING_TYPE,
} from '../../lib';
import {
  AI_DYNAMIC_RESERVED_HANDLERS,
} from '../../lib/flowValidator';
import { NODE_KIND_META } from '../../flow-graph';
import type {
  FlowGraphNode,
  FlowNodeData,
  EdgeDirection,
  SelectOption,
  PendingConnection,
  FlowContextMenu,
  FlowMetadata,
} from '../../lib/types';

export interface UseFlowNodesDeps {
  isReadOnly: boolean;
  isCreateMode: boolean;
  flowMeta: FlowMetadata;
  setFlowMeta: (updater: (prev: FlowMetadata) => FlowMetadata) => void;
  graphDirection: EdgeDirection;
  setGraphDirection: (direction: EdgeDirection) => void;
}

export interface UseFlowNodesResult {
  nodes: FlowGraphNode[];
  setNodes: (updater: (prev: FlowGraphNode[]) => FlowGraphNode[]) => void;
  onNodesChange: ReturnType<typeof useNodesState<FlowGraphNode>>[2];
  onNodeDragStop: () => void;
  layoutPending: boolean;
  layoutRevision: number;
  hasLayoutForCurrentNodes: boolean;
  edges: ReturnType<typeof buildEdges>;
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
  flowInstance: ReactFlowInstance | null;
  setFlowInstance: (instance: ReactFlowInstance | null) => void;
  // node CRUD
  updateSelectedNode: (updates: Partial<FlowNodeData>) => void;
  renameSelectedNodeId: (nextId: string) => void;
  updateSelectedNodeList: (key: string, index: number, updates: Record<string, unknown>) => void;
  addSelectedNodeListItem: (key: string, item: Record<string, unknown>) => void;
  removeSelectedNodeListItem: (key: string, index: number) => void;
  removeNodeById: (nodeId: string) => void;
  addNode: (kind: string, positionOverride?: { x: number; y: number }) => void;
  // routing
  getRouteOptions: (node: FlowGraphNode | null | undefined) => SelectOption[];
  applyConnection: (sourceId: string, targetId: string, routeKey: string) => void;
  removeConnection: (edge: { source: string; label?: string | null }) => void;
}

const patchNodeData = (
  prev: FlowGraphNode[],
  nodeId: string,
  patch: (data: FlowNodeData) => FlowNodeData,
): FlowGraphNode[] =>
  prev.map((node) =>
    node.id === nodeId
      ? { ...node, data: patch((node.data ?? {}) as FlowNodeData) }
      : node,
  );

type LayoutPositionCache = {
  key: string;
  nodeIds: string;
  positions: Map<string, { x: number; y: number }>;
};

const restoreCachedPositions = (
  nodes: FlowGraphNode[],
  cache: LayoutPositionCache | null,
  nodeIds: string,
): FlowGraphNode[] => {
  if (!cache || cache.nodeIds !== nodeIds) {
    return nodes;
  }
  return nodes.map((node) => {
    const position = cache.positions.get(node.id);
    return position ? { ...node, position: { ...position } } : node;
  });
};

const mergeLayoutPositions = (
  currentNodes: FlowGraphNode[],
  layoutedNodes: FlowGraphNode[],
): FlowGraphNode[] => {
  const layoutedById = new Map(layoutedNodes.map((node) => [node.id, node]));
  return currentNodes.map((node) => {
    const layoutedNode = layoutedById.get(node.id);
    if (!layoutedNode) {
      return node;
    }
    const layoutedData = (layoutedNode.data ?? {}) as FlowNodeData;
    return {
      ...node,
      position: { ...layoutedNode.position },
      data: {
        ...((node.data ?? {}) as FlowNodeData),
        edgeDirection: layoutedData.edgeDirection,
        handleRouteTypes: layoutedData.handleRouteTypes,
        workflowRank: layoutedData.workflowRank,
      },
    };
  });
};

export function useFlowNodes(deps: UseFlowNodesDeps): UseFlowNodesResult {
  const { isReadOnly, flowMeta, setFlowMeta, graphDirection } = deps;
  const { t } = useTranslation();

  const [nodes, setNodesState, onNodesChange] = useNodesState<FlowNodeData>([] as unknown as FlowGraphNode[]) as unknown as [
    FlowGraphNode[],
    (updater: (prev: FlowGraphNode[]) => FlowGraphNode[]) => void,
    ReturnType<typeof useNodesState<FlowNodeData>>[2],
  ];
  const layoutRequestRef = useRef(0);
  const currentLayoutKeyRef = useRef('');
  const lastLayoutNodeIdsRef = useRef('');
  const replacementPositionsRef = useRef<LayoutPositionCache | null>(null);
  const [layoutPendingState, setLayoutPendingState] = useState(false);
  const [layoutRevision, setLayoutRevision] = useState(0);
  const [routingRevision, setRoutingRevision] = useState(0);
  const setNodes = useCallback((updater: (prev: FlowGraphNode[]) => FlowGraphNode[]): void => {
    setNodesState((prev) => {
      const previousNodeIds = prev.map((node) => node.id).sort().join('\u0000');
      const previousPositions = new Map(prev.map((node) => [node.id, { ...node.position }]));
      const next = updater(prev);
      if (next.length === 0) {
        replacementPositionsRef.current = null;
        lastLayoutNodeIdsRef.current = '';
        return next;
      }
      if (updater.length === 0) {
        const nextNodeIds = next.map((node) => node.id).sort().join('\u0000');
        const cache = {
          key: `${graphDirection}\u0000${buildFlowLayoutSignature(next)}`,
          nodeIds: previousNodeIds,
          positions: previousPositions,
        };
        replacementPositionsRef.current = cache;
        return restoreCachedPositions(next, cache, nextNodeIds);
      }
      return next;
    });
  }, [graphDirection, setNodesState]);
  const onNodeDragStop = useCallback((): void => {
    if (isReadOnly) {
      return;
    }
    setNodes((prev) => resolveNodeCollisions(prev, {
      gap: 15,
      overlapThreshold: 0.5,
    }));
    setRoutingRevision((value) => value + 1);
  }, [isReadOnly, setNodes]);
  const [selectedNodeId, setSelectedNodeId] = useState<string | null>(null);
  const [nodeIdDraft, setNodeIdDraft] = useState<string>('');
  const [contextMenu, setContextMenu] = useState<FlowContextMenu | null>(null);
  const [pendingConnection, setPendingConnection] = useState<PendingConnection | null>(null);
  const [routeOptions, setRouteOptions] = useState<SelectOption[]>([]);
  const [routeChoice, setRouteChoice] = useState<string | null>(null);
  const [flowInstance, setFlowInstance] = useState<ReactFlowInstance | null>(null);
  const flowWrapperRef = useRef<HTMLDivElement>(null);

  const nodeIds = useMemo(
    () => nodes.map((node) => node.id).sort().join('\u0000'),
    [nodes],
  );
  const layoutKey = useMemo(
    () => `${graphDirection}\u0000${buildFlowLayoutSignature(nodes)}`,
    [graphDirection, nodes],
  );
  const layoutRequestKey = `${isReadOnly ? 'readonly' : 'editing'}\u0000${layoutKey}`;
  useLayoutEffect(() => {
    currentLayoutKeyRef.current = layoutRequestKey;
  }, [layoutRequestKey]);
  const hasLayoutForCurrentNodes = nodes.length === 0
    || !isReadOnly
    || lastLayoutNodeIdsRef.current === nodeIds;
  const layoutPending = nodes.length > 0 && (layoutPendingState || !hasLayoutForCurrentNodes);
  const routingInputKey = useMemo(
    () => `${graphDirection}\u0000${buildWorkflowRoutingInputSignature(nodes)}`,
    [graphDirection, nodes],
  );
  // Positions are intentionally committed to routing only after ELK or drag-stop.
  const edges = useMemo(
    () => buildEdges(nodes),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [layoutRevision, routingInputKey, routingRevision],
  );
  const renderedNodes = useMemo(() => annotateNodeHandleRouteTypes(nodes, edges), [nodes, edges]);

  useEffect(() => {
    logWorkflowLayoutDebug(renderedNodes, edges);
  }, [renderedNodes, edges]);
  const nodeIdOptions = useMemo<SelectOption[]>(
    () => nodes.map((node) => ({ value: node.id, label: node.id })),
    [nodes],
  );
  const selectedNode = renderedNodes.find((node) => node.id === selectedNodeId);
  const selectedNodeKind = (selectedNode?.data?.nodeKind || selectedNode?.data?.type || '') as string;
  const showExecutionContextEditor = ['ai', 'human_approval', 'human_input'].includes(selectedNodeKind);
  const canEditNodeId = deps.flowMeta ? false : false; // placeholder; real value set in composer via deps

  // ---------- selection draft sync ----------
  useEffect(() => {
    if (!selectedNode) {
      setNodeIdDraft('');
      return;
    }
    setNodeIdDraft(selectedNode.id);
  }, [selectedNode]);

  // ---------- start node badge sync ----------
  useEffect(() => {
    if (!flowMeta.startNodeId) {
      // Сбрасываем флаг isStart при пустом startNodeId
      setNodesState((prev) =>
        prev.map((node) => ({
          ...node,
          data: { ...((node.data ?? {}) as FlowNodeData), isStart: false },
        })),
      );
      return;
    }
    setNodesState((prev) =>
      prev.map((node) => ({
        ...node,
        data: { ...((node.data ?? {}) as FlowNodeData), isStart: node.id === flowMeta.startNodeId },
      })),
    );
  }, [flowMeta.startNodeId, setNodesState]);

  // ---------- human_input managed outputs sync ----------
  useEffect(() => {
    setNodesState((prev) => syncHumanInputManagedOutputs(prev));
  }, [nodes, setNodesState]);

  // ---------- asynchronous ELK layout ----------
  useEffect(() => {
    const requestId = ++layoutRequestRef.current;
    const requestLayoutKey = layoutRequestKey;
    if (nodes.length === 0) {
      lastLayoutNodeIdsRef.current = '';
      replacementPositionsRef.current = null;
      setLayoutPendingState(false);
      return;
    }
    // Every edit, including a direction change, remains staged at current
    // positions. A successful save leaves edit mode and runs ELK once.
    if (!isReadOnly) {
      setLayoutPendingState(false);
      return;
    }
    setLayoutPendingState(true);
    void runFlowGraphElkLayout(nodes, graphDirection)
      .then(({ nodes: layoutedNodes }) => {
        if (requestId !== layoutRequestRef.current || requestLayoutKey !== currentLayoutKeyRef.current) return;
        setNodesState((currentNodes) => mergeLayoutPositions(currentNodes, layoutedNodes));
        lastLayoutNodeIdsRef.current = nodeIds;
        setLayoutRevision((value) => value + 1);
        setLayoutPendingState(false);
      })
      .catch(() => {
        if (requestId !== layoutRequestRef.current || requestLayoutKey !== currentLayoutKeyRef.current) return;
        const cache = replacementPositionsRef.current;
        setNodesState((currentNodes) => (
          cache?.key === layoutKey
            ? restoreCachedPositions(currentNodes, cache, nodeIds)
            : currentNodes
        ));
        lastLayoutNodeIdsRef.current = nodeIds;
        setLayoutPendingState(false);
        message.error(t('flowEditor.toastLayoutFailed'));
      });
  // layoutKey intentionally excludes positions and feedback-only transitions.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [layoutKey, isReadOnly]);

  useEffect(() => () => {
    layoutRequestRef.current += 1;
  }, []);

  // ---------- context menu dismiss on outside mousedown ----------
  useEffect(() => {
    if (!contextMenu) {
      return;
    }
    const handleMouseDown = (): void => setContextMenu(null);
    window.addEventListener('mousedown', handleMouseDown);
    return () => window.removeEventListener('mousedown', handleMouseDown);
  }, [contextMenu]);

  useEffect(() => {
    if (isReadOnly) {
      setContextMenu(null);
    }
  }, [isReadOnly]);

  // ---------- selected-node updates ----------
  const updateSelectedNode = (updates: Partial<FlowNodeData>): void => {
    if (!selectedNodeId) {
      return;
    }
    setNodes((prev) =>
      patchNodeData(prev, selectedNodeId, (data) => ({ ...data, ...updates })),
    );
  };

  const renameSelectedNodeId = (nextId: string): void => {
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
      message.error(t('flowEditor.toastNodeIdUsed', { id: trimmed }));
      return;
    }
    setNodes((prev) =>
      prev.map((node) => {
        if (node.id === selectedNodeId) {
          return { ...node, id: trimmed, data: { ...((node.data ?? {}) as FlowNodeData), id: trimmed } };
        }
        const data = (node.data ?? {}) as FlowNodeData;
        const nextData: FlowNodeData = { ...data };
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
        // artifact_ref'ы и expected_mutations ссылаются на ноду по node_id: после
        // rename ссылка должна вести на новый id, иначе sync human_input сочтёт
        // источник не-предшественником и молча удалит запись из execution_context.
        if (Array.isArray(data.executionContext) && data.executionContext.length > 0) {
          nextData.executionContext = data.executionContext.map((entry) => (
            (entry as { node_id?: string })?.node_id === selectedNodeId
              ? { ...entry, node_id: trimmed }
              : entry
          ));
        }
        if (Array.isArray(data.expectedMutations) && data.expectedMutations.length > 0) {
          nextData.expectedMutations = data.expectedMutations.map((mutation) => (
            (mutation as { node_id?: string })?.node_id === selectedNodeId
              ? { ...mutation, node_id: trimmed }
              : mutation
          ));
        }
        return { ...node, data: nextData };
      }),
    );
    if (flowMeta.startNodeId === selectedNodeId) {
      setFlowMeta((prev) => ({ ...prev, startNodeId: trimmed }));
    }
    if (flowMeta.failureNodeId === selectedNodeId) {
      setFlowMeta((prev) => ({ ...prev, failureNodeId: trimmed }));
    }
    setSelectedNodeId(trimmed);
  };

  const updateSelectedNodeList = (
    key: string,
    index: number,
    updates: Record<string, unknown>,
  ): void => {
    if (!selectedNode) {
      return;
    }
    const data = (selectedNode.data ?? {}) as FlowNodeData;
    const current = ((data as unknown as Record<string, unknown>)[key] as Array<Record<string, unknown>>) || [];
    const next = current.map((item, idx) => (idx === index ? { ...item, ...updates } : item));
    updateSelectedNode({ [key]: next } as Partial<FlowNodeData>);
  };

  const addSelectedNodeListItem = (key: string, item: Record<string, unknown>): void => {
    if (!selectedNode) {
      return;
    }
    const data = (selectedNode.data ?? {}) as FlowNodeData;
    const current = ((data as unknown as Record<string, unknown>)[key] as Array<Record<string, unknown>>) || [];
    updateSelectedNode({ [key]: [...current, item] } as Partial<FlowNodeData>);
  };

  const removeSelectedNodeListItem = (key: string, index: number): void => {
    if (!selectedNode) {
      return;
    }
    const data = (selectedNode.data ?? {}) as FlowNodeData;
    const current = ((data as unknown as Record<string, unknown>)[key] as Array<Record<string, unknown>>) || [];
    updateSelectedNode({ [key]: current.filter((_, idx) => idx !== index) } as Partial<FlowNodeData>);
  };

  const removeNodeById = (nodeId: string): void => {
    if (isReadOnly) {
      return;
    }
    setNodes((prev) =>
      prev
        .filter((node) => node.id !== nodeId)
        .map((node) => {
          const data = (node.data ?? {}) as FlowNodeData;
          const nextData: FlowNodeData = { ...data };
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
          // Ссылки node_id на удалённую ноду убираем сразу: битый artifact_ref ни
          // фронтенд-, ни серверный валидатор не ловит, а sync human_input молча
          // превратил бы его в потерю modifiable-записи.
          if (Array.isArray(data.executionContext) && data.executionContext.length > 0) {
            nextData.executionContext = data.executionContext.filter(
              (entry) => (entry as { node_id?: string })?.node_id !== nodeId,
            );
          }
          if (Array.isArray(data.expectedMutations) && data.expectedMutations.length > 0) {
            nextData.expectedMutations = data.expectedMutations.filter(
              (mutation) => (mutation as { node_id?: string })?.node_id !== nodeId,
            );
          }
          return { ...node, data: nextData };
        }),
    );
    if (flowMeta.startNodeId === nodeId) {
      setFlowMeta((prev) => ({ ...prev, startNodeId: '' }));
    }
    if (flowMeta.failureNodeId === nodeId) {
      setFlowMeta((prev) => ({ ...prev, failureNodeId: '' }));
    }
    if (selectedNodeId === nodeId) {
      setSelectedNodeId(null);
    }
  };

  const getRouteOptions = (node: FlowGraphNode | null | undefined): SelectOption[] => {
    const data = (node?.data ?? {}) as FlowNodeData;
    const kind = (data.nodeKind || data.type || '') as string;
    // Custom on_* route options: only names already declared on the node — the
    // connection UX reconnects existing server-side routes, it never invents new ones.
    const customRouteOptions = (data.customHandlers || [])
      .map((handler) => String(handler?.name || '').trim())
      .filter((name) => name.startsWith('on_') && !AI_DYNAMIC_RESERVED_HANDLERS.has(name))
      .map((name) => ({ value: name, label: name }));
    const dedupeOptions = (options: SelectOption[]): SelectOption[] => {
      const deduped = new Map<string, SelectOption>();
      options.forEach((option) => {
        deduped.set(option.value, option);
      });
      return [...deduped.values()];
    };
    if (kind === 'ai') {
      const routingType = data.routingType || DEFAULT_AI_ROUTING_TYPE;
      if (routingType === 'dynamic') {
        const dynamicOptions: SelectOption[] = [];
        if (data.onSuccess !== undefined) {
          dynamicOptions.push({ value: 'on_success', label: 'on_success' });
        }
        if (data.onRework !== undefined) {
          dynamicOptions.push({ value: 'on_rework', label: 'on_rework' });
        }
        return dedupeOptions([...dynamicOptions, ...customRouteOptions]);
      }
      return [{ value: 'on_success', label: 'on_success' }];
    }
    if (kind === 'command') {
      // on_rework is a legal command route (server dispatches it like any other
      // step-summary route); offer it for reconnect only when it is already wired.
      const commandOptions: SelectOption[] = [{ value: 'on_success', label: 'on_success' }];
      if (data.onRework?.transition) {
        commandOptions.push({ value: 'on_rework', label: 'on_rework' });
      }
      return dedupeOptions([...commandOptions, ...customRouteOptions]);
    }
    if (kind === 'human_input' || kind === 'human_approval') {
      const gateOptions: SelectOption[] = kind === 'human_input'
        ? [{ value: 'on_submit', label: 'on_submit' }]
        : [{ value: 'on_approve', label: 'on_approve' }];
      gateOptions.push({ value: 'on_rework', label: 'on_rework' });
      // Server-legal custom handlers may exist on gates; expose them so a removed
      // custom edge can be reconnected to the same target.
      return dedupeOptions([...gateOptions, ...customRouteOptions]);
    }
    if (kind === 'terminal') {
      return [];
    }
    return [{ value: 'on_success', label: 'on_success' }];
  };

  const applyConnection = (sourceId: string, targetId: string, routeKey: string): void => {
    if (!sourceId || !targetId || !routeKey) {
      return;
    }
    setNodesState((prev) =>
      prev.map((node) => {
        if (node.id !== sourceId) {
          return node;
        }
        const data = { ...((node.data ?? {}) as FlowNodeData) };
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
            handlers[idx] = { ...handlers[idx]!, transition: targetId };
          } else {
            handlers.push({ name: routeKey, transition: targetId, maxLoopCount: null, sessionPolicy: '' });
          }
          data.customHandlers = handlers;
        }
        return { ...node, data };
      }),
    );
  };

  const removeConnection = (edge: { source: string; label?: string | null }): void => {
    if (!edge?.source || !edge.label) {
      return;
    }
    const label = edge.label;
    setNodesState((prev) =>
      prev.map((node) => {
        if (node.id !== edge.source) {
          return node;
        }
        const data = { ...((node.data ?? {}) as FlowNodeData) };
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
      }),
    );
  };

  const buildNodeData = (kind: string, id: string): FlowNodeData => {
    const meta = NODE_KIND_META[kind] || NODE_KIND_META.ai!;
    return {
      id,
      title: t('flowEditor.defaultNodeTitle', { label: t(meta.labelKey) }),
      description: '',
      nodeKind: kind as FlowNodeData['nodeKind'],
      type: kind as FlowNodeData['type'],
      executionContext: [],
      instruction: '',
      model: '',
      routingType: (kind === 'ai' ? DEFAULT_AI_ROUTING_TYPE : undefined) as FlowNodeData['routingType'],
      retryPolicy: null,
      skillRefs: [],
      subagentRefs: [],
      mcpRefs: [],
      allowedRoles: kind === 'human_input' ? [] : undefined,
      assignee: undefined,
      reviewers: undefined,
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

  const addNode = (kind: string, positionOverride?: { x: number; y: number }): void => {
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
      const nextNode: FlowGraphNode = {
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

  return {
    nodes: renderedNodes,
    setNodes,
    onNodesChange,
    onNodeDragStop,
    layoutPending,
    layoutRevision,
    hasLayoutForCurrentNodes,
    edges,
    nodeIdOptions,
    selectedNodeId,
    setSelectedNodeId,
    selectedNode,
    selectedNodeKind,
    showExecutionContextEditor,
    nodeIdDraft,
    setNodeIdDraft,
    canEditNodeId,
    contextMenu,
    setContextMenu,
    pendingConnection,
    setPendingConnection,
    routeOptions,
    setRouteOptions,
    routeChoice,
    setRouteChoice,
    flowWrapperRef,
    flowInstance,
    setFlowInstance,
    updateSelectedNode,
    renameSelectedNodeId,
    updateSelectedNodeList,
    addSelectedNodeListItem,
    removeSelectedNodeListItem,
    removeNodeById,
    addNode,
    getRouteOptions,
    applyConnection,
    removeConnection,
  };
}
