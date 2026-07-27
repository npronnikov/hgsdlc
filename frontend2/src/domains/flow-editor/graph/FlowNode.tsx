/**
 * ReactFlow-node для flow-графа (editor + debug LiveGraph).
 * Порт 1:1 из frontend/src/components/flow/FlowNode.jsx + nodeTypes + NODE_KIND_META.
 */

import { memo } from 'react';
import { Handle, Position, type NodeProps } from 'reactflow';

import type { FlowNodeData, FlowNodeKind } from '../lib/types';

export const NODE_KIND_META: Record<string, { label: string; variant: string }> = {
  ai: {
    label: 'AI Executor',
    variant: 'executor ai',
  },
  command: {
    label: 'Shell Command',
    variant: 'executor command',
  },
  human_input: {
    label: 'Human Input Gate',
    variant: 'gate input',
  },
  human_approval: {
    label: 'Human Approval Gate',
    variant: 'gate approval',
  },
  terminal: {
    label: 'Stop Flow',
    variant: 'terminal',
  },
};

const RUN_STATUS_CLASS: Record<string, string> = {
  running: 'is-running',
  waiting_gate: 'is-waiting-gate',
  succeeded: 'is-succeeded',
  failed: 'is-failed',
};

function FlowNodeComponent({ data, selected }: NodeProps<FlowNodeData>): JSX.Element {
  const nodeData = data ?? ({} as FlowNodeData);
  const visuals = NODE_KIND_META[nodeData.nodeKind ?? ('' as FlowNodeKind)] ?? { label: '', variant: '' };
  const statusClass = nodeData.runStatus ? (RUN_STATUS_CLASS[nodeData.runStatus] ?? '') : '';
  const isVerticalFlow = nodeData.edgeDirection === 'TB';
  const targetPosition = isVerticalFlow ? Position.Top : Position.Left;
  const sourcePosition = isVerticalFlow ? Position.Bottom : Position.Right;
  const titleAttr = typeof nodeData.title === 'string' ? nodeData.title : undefined;
  return (
    <div
      className={`flow-node ${visuals.variant || nodeData.variant || ''} ${statusClass} ${selected ? 'is-selected' : ''}`}
    >
      <Handle type="target" position={targetPosition} />
      <div className="flow-node-header">
        <div>
          <div className="flow-node-title" title={titleAttr}>{nodeData.title}</div>
          <div className="flow-node-meta">{visuals.label || nodeData.typeLabel}</div>
        </div>
        {nodeData.isStart && <span className="flow-node-start">Start</span>}
        {nodeData.runStatus === 'running' && (
          <span className="flow-node-run-badge is-running">running</span>
        )}
        {nodeData.runStatus === 'waiting_gate' && (
          <span className="flow-node-run-badge is-waiting">waiting</span>
        )}
        {nodeData.runStatus === 'failed' && (
          <span className="flow-node-run-badge is-failed">{nodeData.errorCode || 'failed'}</span>
        )}
      </div>
      <div className="flow-node-id">{nodeData.id}</div>
      {nodeData.isTerminal && <span className="flow-node-stop">Stop</span>}
      <Handle type="source" position={sourcePosition} />
    </div>
  );
}

export const FlowNode = memo(FlowNodeComponent);

export const nodeTypes = { flowNode: FlowNode };
