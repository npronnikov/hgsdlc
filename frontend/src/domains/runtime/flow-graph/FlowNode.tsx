/**
 * ReactFlow-node для flow-графа (editor + debug LiveGraph).
 * Порт 1:1 из frontend/src/components/flow/FlowNode.jsx + nodeTypes + NODE_KIND_META.
 */

import { memo } from 'react';
import { Handle, Position, type NodeProps } from 'reactflow';
import { useTranslation } from 'react-i18next';

import type { FlowNodeData, FlowNodeKind } from '../lib/types';

export const NODE_KIND_META: Record<string, { labelKey: string; variant: string }> = {
  ai: {
    labelKey: 'flowEditor.nodeTypeAi',
    variant: 'executor ai',
  },
  command: {
    labelKey: 'flowEditor.nodeTypeCommand',
    variant: 'executor command',
  },
  human_input: {
    labelKey: 'flowEditor.nodeTypeHumanInput',
    variant: 'gate input',
  },
  human_approval: {
    labelKey: 'flowEditor.nodeTypeHumanApproval',
    variant: 'gate approval',
  },
  terminal: {
    labelKey: 'flowEditor.nodeTypeTerminal',
    variant: 'terminal',
  },
};

const RUN_STATUS_CLASS: Record<string, string> = {
  running: 'is-running',
  waiting_gate: 'is-waiting-gate',
  succeeded: 'is-succeeded',
  failed: 'is-failed',
};

function FlowNodeComponent({ data, isConnectable, selected }: NodeProps<FlowNodeData>): JSX.Element {
  const { t } = useTranslation();
  const nodeData = data ?? ({} as FlowNodeData);
  const visuals = NODE_KIND_META[nodeData.nodeKind ?? ('' as FlowNodeKind)] ?? { labelKey: '', variant: '' };
  const statusClass = nodeData.runStatus ? (RUN_STATUS_CLASS[nodeData.runStatus] ?? '') : '';
  const isVerticalFlow = nodeData.edgeDirection !== 'LR';
  const targetPosition = isVerticalFlow ? Position.Top : Position.Left;
  const sourcePosition = isVerticalFlow ? Position.Bottom : Position.Right;
  const reworkPosition = isVerticalFlow ? Position.Left : Position.Bottom;
  const loopPosition = isVerticalFlow ? Position.Right : Position.Top;
  const reworkTargetStyle = isVerticalFlow ? { top: '38%' } : { left: '38%' };
  const reworkSourceStyle = isVerticalFlow ? { top: '62%' } : { left: '62%' };
  const loopTargetStyle = isVerticalFlow ? { top: '38%' } : { left: '38%' };
  const loopSourceStyle = isVerticalFlow ? { top: '62%' } : { left: '62%' };
  const handleRouteTypes = nodeData.handleRouteTypes ?? {};
  const hasCustomRoute = Object.values(handleRouteTypes).includes('custom');
  const connectionTargetState = nodeData.connectionTargetState;
  const connectionStateClass = connectionTargetState
    ? `is-connection-target-${connectionTargetState}`
    : '';
  const connectionHandleClass = connectionTargetState
    ? `flow-node-handle-connection-${connectionTargetState === 'available' ? 'candidate' : connectionTargetState}`
    : '';
  const existingConnectionTitle = connectionTargetState === 'existing'
    ? t('flowEditor.connectionAlreadyExistsShort', {
      routes: (nodeData.connectionExistingRoutes ?? []).join(', '),
    })
    : undefined;
  const getHandleRouteClass = (key: keyof NonNullable<FlowNodeData['handleRouteTypes']>): string => {
    const routeType = handleRouteTypes[key];
    if (routeType === 'rework') {
      return 'flow-node-handle-rework';
    }
    if (routeType === 'custom') {
      return 'flow-node-handle-custom';
    }
    if (routeType === 'outcome') {
      return 'flow-node-handle-outcome';
    }
    if (routeType) {
      return 'flow-node-handle-main';
    }
    return '';
  };
  const getHandleClass = (
    key: keyof NonNullable<FlowNodeData['handleRouteTypes']>,
    extraClass = '',
  ): string => [extraClass, getHandleRouteClass(key), connectionHandleClass].filter(Boolean).join(' ');
  const looseHandleConnectionProps = {
    isConnectableEnd: isConnectable,
    isConnectableStart: isConnectable,
  };
  const titleAttr = typeof nodeData.title === 'string' ? nodeData.title : undefined;
  return (
    <div
      className={`flow-node ${visuals.variant || nodeData.variant || ''} ${hasCustomRoute ? 'flow-node-has-custom-route' : ''} ${connectionStateClass} ${statusClass} ${selected ? 'is-selected' : ''}`}
    >
      <Handle
        id="main-target"
        type="target"
        position={targetPosition}
        className={getHandleClass('mainTarget')}
        title={existingConnectionTitle}
        {...looseHandleConnectionProps}
      />
      <Handle
        id="rework-target"
        type="target"
        position={reworkPosition}
        className={getHandleClass('reworkTarget', 'flow-node-side-handle flow-node-rework-target')}
        title={existingConnectionTitle}
        style={reworkTargetStyle}
        {...looseHandleConnectionProps}
      />
      <Handle
        id="loop-target"
        type="target"
        position={loopPosition}
        className={getHandleClass('loopTarget', 'flow-node-side-handle flow-node-loop-target')}
        title={existingConnectionTitle}
        style={loopTargetStyle}
        {...looseHandleConnectionProps}
      />
      <div className="flow-node-header">
        <div>
          <div className="flow-node-title" title={titleAttr}>{nodeData.title}</div>
          <div className="flow-node-meta">{(visuals.labelKey && t(visuals.labelKey)) || nodeData.typeLabel}</div>
        </div>
        {nodeData.isStart && <span className="flow-node-start">{t('flowEditor.badgeStart')}</span>}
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
      {nodeData.isTerminal && <span className="flow-node-stop">{t('flowEditor.badgeStop')}</span>}
      <Handle
        id="rework-source"
        type="source"
        position={reworkPosition}
        className={getHandleClass('reworkSource', 'flow-node-side-handle flow-node-rework-source')}
        title={existingConnectionTitle}
        style={reworkSourceStyle}
        {...looseHandleConnectionProps}
      />
      <Handle
        id="loop-source"
        type="source"
        position={loopPosition}
        className={getHandleClass('loopSource', 'flow-node-side-handle flow-node-loop-source')}
        title={existingConnectionTitle}
        style={loopSourceStyle}
        {...looseHandleConnectionProps}
      />
      <Handle
        id="main-source"
        type="source"
        position={sourcePosition}
        className={getHandleClass('mainSource')}
        title={existingConnectionTitle}
        {...looseHandleConnectionProps}
      />
    </div>
  );
}

export const FlowNode = memo(FlowNodeComponent);

export const nodeTypes = { flowNode: FlowNode };
