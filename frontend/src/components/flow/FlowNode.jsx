import { memo } from 'react';
import { Handle, Position } from 'reactflow';

export const NODE_KIND_META = {
  ai: {
    label: 'AI Executor',
    description: 'Run an AI instruction',
    variant: 'executor ai',
  },
  command: {
    label: 'Shell Command',
    description: 'Execute a shell command',
    variant: 'executor command',
  },
  human_input: {
    label: 'Human Input Gate',
    description: 'Collect human input',
    variant: 'gate input',
  },
  human_approval: {
    label: 'Human Approval Gate',
    description: 'Require human approval',
    variant: 'gate approval',
  },
  terminal: {
    label: 'Stop Flow',
    description: 'End the workflow',
    variant: 'terminal',
  },
};

const RUN_STATUS_CLASS = {
  running: 'is-running',
  waiting_gate: 'is-waiting-gate',
  succeeded: 'is-succeeded',
  failed: 'is-failed',
};

function FlowNodeComponent({ data, selected }) {
  const visuals = NODE_KIND_META[data.nodeKind] || {};
  const statusClass = RUN_STATUS_CLASS[data.runStatus] || '';
  const isVerticalFlow = data.edgeDirection === 'TB';
  const targetPosition = isVerticalFlow ? Position.Top : Position.Left;
  const sourcePosition = isVerticalFlow ? Position.Bottom : Position.Right;
  return (
    <div className={`flow-node ${visuals.variant || data.variant || ''} ${statusClass} ${selected ? 'is-selected' : ''}`}>
      <Handle type="target" position={targetPosition} />
      <div className="flow-node-header">
        <div>
          <div className="flow-node-title" title={typeof data.title === 'string' ? data.title : undefined}>{data.title}</div>
          <div className="flow-node-meta">{visuals.label || data.typeLabel}</div>
        </div>
        {data.isStart && <span className="flow-node-start">Start</span>}
        {data.runStatus === 'running' && (
          <span className="flow-node-run-badge is-running">running</span>
        )}
        {data.runStatus === 'waiting_gate' && (
          <span className="flow-node-run-badge is-waiting">waiting</span>
        )}
        {data.runStatus === 'failed' && (
          <span className="flow-node-run-badge is-failed">{data.errorCode || 'failed'}</span>
        )}
      </div>
      <div className="flow-node-id">{data.id}</div>
      {data.isTerminal && <span className="flow-node-stop">Stop</span>}
      <Handle type="source" position={sourcePosition} />
    </div>
  );
}

export const FlowNode = memo(FlowNodeComponent);

export const nodeTypes = { flowNode: FlowNode };
