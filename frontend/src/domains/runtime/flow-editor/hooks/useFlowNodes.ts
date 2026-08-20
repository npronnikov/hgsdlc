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

import { useEffect, useMemo, useRef, useState } from 'react';
import { useNodesState, type ReactFlowInstance } from 'reactflow';
import { useTranslation } from 'react-i18next';

import { message } from '@shared/index';

import {
  annotateNodeHandleRouteTypes,
  buildEdges,
  relayoutEditorNodes,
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

export function useFlowNodes(deps: UseFlowNodesDeps): UseFlowNodesResult {
  const { isReadOnly, flowMeta, setFlowMeta, graphDirection } = deps;
  const { t } = useTranslation();

  const [nodes, setNodesState, onNodesChange] = useNodesState<FlowNodeData>([] as unknown as FlowGraphNode[]) as unknown as [
    FlowGraphNode[],
    (updater: (prev: FlowGraphNode[]) => FlowGraphNode[]) => void,
    ReturnType<typeof useNodesState<FlowNodeData>>[2],
  ];
  const setNodes = setNodesState;
  const [selectedNodeId, setSelectedNodeId] = useState<string | null>(null);
  const [nodeIdDraft, setNodeIdDraft] = useState<string>('');
  const [contextMenu, setContextMenu] = useState<FlowContextMenu | null>(null);
  const [pendingConnection, setPendingConnection] = useState<PendingConnection | null>(null);
  const [routeOptions, setRouteOptions] = useState<SelectOption[]>([]);
  const [routeChoice, setRouteChoice] = useState<string | null>(null);
  const [flowInstance, setFlowInstance] = useState<ReactFlowInstance | null>(null);
  const flowWrapperRef = useRef<HTMLDivElement>(null);

  const edges = useMemo(() => buildEdges(nodes), [nodes]);
  const renderedNodes = useMemo(() => annotateNodeHandleRouteTypes(nodes, edges), [nodes, edges]);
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
      setNodes((prev) =>
        prev.map((node) => ({
          ...node,
          data: { ...((node.data ?? {}) as FlowNodeData), isStart: false },
        })),
      );
      return;
    }
    setNodes((prev) =>
      prev.map((node) => ({
        ...node,
        data: { ...((node.data ?? {}) as FlowNodeData), isStart: node.id === flowMeta.startNodeId },
      })),
    );
  }, [flowMeta.startNodeId, setNodes]);

  // ---------- human_input managed outputs sync ----------
  useEffect(() => {
    setNodes((prev) => syncHumanInputManagedOutputs(prev));
  }, [nodes, setNodes]);

  // ---------- relayout on direction change ----------
  useEffect(() => {
    setNodes((prev) => relayoutEditorNodes(prev, graphDirection));
  }, [graphDirection, setNodes]);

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
        const customOptions = (data.customHandlers || [])
          .map((handler) => String(handler?.name || '').trim())
          .filter((name) => name.startsWith('on_') && !AI_DYNAMIC_RESERVED_HANDLERS.has(name))
          .map((name) => ({ value: name, label: name }));
        const deduped = new Map<string, SelectOption>();
        [...dynamicOptions, ...customOptions].forEach((option) => {
          deduped.set(option.value, option);
        });
        return [...deduped.values()];
      }
      return [{ value: 'on_success', label: 'on_success' }];
    }
    if (kind === 'command') {
      return [{ value: 'on_success', label: 'on_success' }];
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
    return [{ value: 'on_success', label: 'on_success' }];
  };

  const applyConnection = (sourceId: string, targetId: string, routeKey: string): void => {
    if (!sourceId || !targetId || !routeKey) {
      return;
    }
    setNodes((prev) =>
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
    setNodes((prev) =>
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
