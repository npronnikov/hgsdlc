/**
 * ReactFlow-node для flow-графа (editor + debug LiveGraph).
 * Порт 1:1 из frontend/src/components/flow/FlowNode.jsx + nodeTypes + NODE_KIND_META.
 */

import { memo, type CSSProperties } from 'react';
import { Handle, Position, type NodeProps } from 'reactflow';
import { useTranslation } from 'react-i18next';
import { MessageFilled } from '@ant-design/icons';
import { Tooltip } from 'antd';

import type { FlowNodeData, FlowNodeKind } from '../lib/types';
import { FlowGroup } from './FlowGroup';

// Названия типов узлов не переводятся (en.json — источник формулировок):
// это терминология платформы и в YAML она совпадает с kind'ами.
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
  external_gate: {
    label: 'External Gate',
    variant: 'gate external',
  },
};

const RUN_STATUS_CLASS: Record<string, string> = {
  running: 'is-running',
  waiting_gate: 'is-waiting-gate',
  succeeded: 'is-succeeded',
  failed: 'is-failed',
};

const EASY_CONNECT_HANDLE_STYLE: CSSProperties = {
  height: '100%',
  inset: 0,
  opacity: 0,
  transform: 'none',
  width: '100%',
};

const EASY_CONNECT_ACTIVE_HANDLE_STYLE: CSSProperties = {
  ...EASY_CONNECT_HANDLE_STYLE,
  cursor: 'crosshair',
  pointerEvents: 'all',
};

const EASY_CONNECT_INACTIVE_HANDLE_STYLE: CSSProperties = {
  ...EASY_CONNECT_HANDLE_STYLE,
  pointerEvents: 'none',
};

function FlowNodeComponent({ data, isConnectable, selected }: NodeProps<FlowNodeData>): JSX.Element {
  const { t } = useTranslation();
  const nodeData = data ?? ({} as FlowNodeData);
  const visuals = NODE_KIND_META[nodeData.nodeKind ?? ('' as FlowNodeKind)] ?? { label: '', variant: '' };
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
  const connectionInProgress = nodeData.connectionInProgress === true;
  const validationErrorCount = Number(nodeData.validationErrorCount ?? 0);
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
  ): string => {
    const routeClass = getHandleRouteClass(key);
    return [
      extraClass,
      routeClass,
      routeClass ? connectionHandleClass : 'flow-node-handle-unused',
    ].filter(Boolean).join(' ');
  };
  const fixedHandleConnectionProps = {
    isConnectableEnd: false,
    isConnectableStart: false,
  };
  const canReceiveEasyConnection = connectionInProgress
    && (connectionTargetState === 'available' || connectionTargetState === 'existing');
  const canStartEasyConnection = Boolean(isConnectable) && !connectionInProgress;
  const titleAttr = typeof nodeData.title === 'string' ? nodeData.title : undefined;
  return (
    <div
      className={`flow-node ${nodeData.suppressRunPulse ? 'suppress-run-pulse' : ''} ${visuals.variant || nodeData.variant || ''} ${hasCustomRoute ? 'flow-node-has-custom-route' : ''} ${connectionStateClass} ${statusClass} ${selected ? 'is-selected' : ''} ${validationErrorCount > 0 ? 'is-invalid' : ''}`}
    >
      <Handle
        id="easy-connect-source"
        type="source"
        position={sourcePosition}
        className="flow-node-easy-connect-handle flow-node-easy-connect-source"
        style={canStartEasyConnection
          ? EASY_CONNECT_ACTIVE_HANDLE_STYLE
          : EASY_CONNECT_INACTIVE_HANDLE_STYLE}
        isConnectableStart={canStartEasyConnection}
        isConnectableEnd={false}
      />
      <Handle
        id="easy-connect-target"
        type="target"
        position={targetPosition}
        className="flow-node-easy-connect-handle flow-node-easy-connect-target"
        style={canReceiveEasyConnection
          ? EASY_CONNECT_ACTIVE_HANDLE_STYLE
          : EASY_CONNECT_INACTIVE_HANDLE_STYLE}
        title={existingConnectionTitle}
        isConnectableStart={false}
        isConnectableEnd={Boolean(isConnectable) && canReceiveEasyConnection}
      />
      <Handle
        id="main-target"
        type="target"
        position={targetPosition}
        className={getHandleClass('mainTarget')}
        title={existingConnectionTitle}
        {...fixedHandleConnectionProps}
      />
      <Handle
        id="rework-target"
        type="target"
        position={reworkPosition}
        className={getHandleClass('reworkTarget', 'flow-node-side-handle flow-node-rework-target')}
        title={existingConnectionTitle}
        style={reworkTargetStyle}
        {...fixedHandleConnectionProps}
      />
      <Handle
        id="loop-target"
        type="target"
        position={loopPosition}
        className={getHandleClass('loopTarget', 'flow-node-side-handle flow-node-loop-target')}
        title={existingConnectionTitle}
        style={loopTargetStyle}
        {...fixedHandleConnectionProps}
      />
      <div className="flow-node-header">
        {isConnectable && (
          <span
            className="flow-node-drag-handle"
            title={t('flowEditor.dragNode')}
          />
        )}
        <div className="flow-node-heading">
          <div className="flow-node-title" title={titleAttr}>{nodeData.title}</div>
          <div className="flow-node-meta">{visuals.label || nodeData.typeLabel}</div>
        </div>
        {nodeData.nodeKind === 'ai' && nodeData.clarification?.enabled && (
          <Tooltip title={t('clarification.description')}>
            <span className="flow-node-clarification-icon">
              <MessageFilled aria-label={t('clarification.title')} />
            </span>
          </Tooltip>
        )}
        {nodeData.isStart && <span className="flow-node-start">{t('flowEditor.badgeStart')}</span>}
        {validationErrorCount > 0 && (
          <span
            className="flow-node-validation-badge"
            role="status"
            aria-label={t('flowEditor.problemsCount', { count: validationErrorCount })}
          >
            {validationErrorCount}
          </span>
        )}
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
        {...fixedHandleConnectionProps}
      />
      <Handle
        id="loop-source"
        type="source"
        position={loopPosition}
        className={getHandleClass('loopSource', 'flow-node-side-handle flow-node-loop-source')}
        title={existingConnectionTitle}
        style={loopSourceStyle}
        {...fixedHandleConnectionProps}
      />
      <Handle
        id="main-source"
        type="source"
        position={sourcePosition}
        className={getHandleClass('mainSource')}
        title={existingConnectionTitle}
        {...fixedHandleConnectionProps}
      />
    </div>
  );
}

export const FlowNode = memo(FlowNodeComponent);

export const nodeTypes = { flowNode: FlowNode, flowGroup: FlowGroup };
