import {
  memo, useCallback, useEffect, useMemo, useRef, useState,
} from 'react';
import ReactFlow, { Background, Controls, ReactFlowProvider, useReactFlow } from 'reactflow';
import 'reactflow/dist/style.css';
import { Button, Space } from 'antd';
import { edgeTypes } from '../flow/FlowEdge.jsx';
import { nodeTypes } from '../flow/FlowNode.jsx';
import { buildFlowLayout } from '../../utils/flowLayout.js';

function buildLatestStatusByNodeId(nodeExecutions) {
  const latestByNodeId = {};
  for (const exec of nodeExecutions || []) {
    const prev = latestByNodeId[exec.node_id];
    if (!prev || new Date(exec.started_at) > new Date(prev.started_at)) {
      latestByNodeId[exec.node_id] = exec;
    }
  }
  return latestByNodeId;
}

function enrichNodesWithStatus(rfNodes, latestByNodeId) {
  if (!latestByNodeId || Object.keys(latestByNodeId).length === 0) return rfNodes;

  return rfNodes.map((node) => {
    const exec = latestByNodeId[node.id];
    return {
      ...node,
      data: {
        ...node.data,
        runStatus: exec?.status ?? null,
        errorCode: exec?.error_code ?? null,
      },
    };
  });
}

function LiveGraphCanvas({ flowSnapshot, nodeExecutions, activeNodeId, isActive, onNodeClick, direction }) {
  const { fitView, setCenter } = useReactFlow();
  const prevActiveRef = useRef(null);

  const { nodes: baseNodes, edges } = useMemo(
    () => buildFlowLayout(flowSnapshot, direction),
    [flowSnapshot, direction]
  );

  const latestStatusByNodeId = useMemo(
    () => buildLatestStatusByNodeId(nodeExecutions),
    [nodeExecutions]
  );

  // Stable signature so `nodes` keeps the same identity across polls when no
  // node status/error actually changed -> ReactFlow skips a full re-render.
  const statusSignature = useMemo(
    () => Object.entries(latestStatusByNodeId)
      .map(([id, exec]) => `${id}:${exec?.status ?? ''}:${exec?.error_code ?? ''}`)
      .sort()
      .join('|'),
    [latestStatusByNodeId]
  );

  const nodes = useMemo(
    () => enrichNodesWithStatus(baseNodes, latestStatusByNodeId),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [baseNodes, statusSignature]
  );

  useEffect(() => {
    if (activeNodeId && activeNodeId !== prevActiveRef.current) {
      prevActiveRef.current = activeNodeId;
      const node = nodes.find((n) => n.id === activeNodeId);
      if (node) {
        const timer = setTimeout(() => {
          setCenter(node.position.x + 110, node.position.y + 45, { zoom: 1.2, duration: 400 });
        }, 50);
        return () => clearTimeout(timer);
      }
    }
    return undefined;
  }, [activeNodeId, nodes, setCenter]);

  useEffect(() => {
    if (!isActive && nodes.length > 0) {
      const timer = setTimeout(() => fitView({ duration: 400, padding: 0.15 }), 100);
      return () => clearTimeout(timer);
    }
    return undefined;
  }, [isActive, fitView, nodes.length]);

  const handleNodeClick = useCallback(
    (_, node) => {
      if (onNodeClick) onNodeClick(node);
    },
    [onNodeClick]
  );

  return (
    <ReactFlow
      nodes={nodes}
      edges={edges}
      edgeTypes={edgeTypes}
      nodeTypes={nodeTypes}
      onNodeClick={handleNodeClick}
      fitView
      fitViewOptions={{ padding: 0.15 }}
      nodesDraggable={false}
      nodesConnectable={false}
      elementsSelectable
    >
      <Background />
      <Controls showInteractive={false} />
    </ReactFlow>
  );
}

function LiveGraph({
  flowSnapshot,
  nodeExecutions,
  activeNodeId,
  isActive,
  onNodeClick,
  initialDirection = 'LR',
  allowDirectionToggle = true,
}) {
  const [direction, setDirection] = useState(initialDirection);

  useEffect(() => {
    setDirection(initialDirection);
  }, [initialDirection]);

  return (
    <div style={{ position: 'relative', width: '100%', height: '100%' }}>
      {allowDirectionToggle && (
        <div style={{ position: 'absolute', top: 8, right: 8, zIndex: 10 }}>
          <Space>
            <Button
              size="small"
              type={direction === 'LR' ? 'primary' : 'default'}
              onClick={() => setDirection('LR')}
            >
              LR
            </Button>
            <Button
              size="small"
              type={direction === 'TB' ? 'primary' : 'default'}
              onClick={() => setDirection('TB')}
            >
              TB
            </Button>
          </Space>
        </div>
      )}
      <ReactFlowProvider>
        <LiveGraphCanvas
          flowSnapshot={flowSnapshot}
          nodeExecutions={nodeExecutions}
          activeNodeId={activeNodeId}
          isActive={isActive}
          onNodeClick={onNodeClick}
          direction={direction}
        />
      </ReactFlowProvider>
    </div>
  );
}

// memo: при ре-рендере RunDetailView по другим причинам (resize info-панели,
// выбор ноды, fullscreen) тяжёлый ReactFlow-граф не перерисовывается, если
// пропсы (flowSnapshot/nodeExecutions — стабильны после skip-unchanged поллинга,
// onNodeClick — useCallback) не изменились.
export default memo(LiveGraph);
