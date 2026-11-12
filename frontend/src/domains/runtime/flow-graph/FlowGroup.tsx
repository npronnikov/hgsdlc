import { memo } from 'react';
import { Handle, Position, type NodeProps } from 'reactflow';
import { useTranslation } from 'react-i18next';
import type { FlowNodeData } from '../lib/types';
import './flowGroups.css';

function FlowGroupComponent({ data }: NodeProps<FlowNodeData>): JSX.Element {
  const { t } = useTranslation();
  const group = data.groupView!;
  const vertical = data.edgeDirection !== 'LR';
  return (
    <div className={`flow-group ${group.collapsed ? 'is-collapsed' : 'is-expanded'} ${data.runStatus ? `is-${data.runStatus}` : ''}`}>
      <div className="flow-group-header">
        <button type="button" className="nodrag nopan flow-group-toggle"
          aria-expanded={!group.collapsed}
          aria-label={`${t(group.collapsed ? 'flowEditor.expandGroup' : 'flowEditor.collapseGroup')}: ${data.title}`}
          onClick={(event) => { event.stopPropagation(); group.onToggle?.(); }}>
          <span aria-hidden>{group.collapsed ? '▸' : '▾'}</span>
          <span className="flow-group-title" title={data.title}>{data.title}</span>
        </button>
        {data.isStart && <span className="flow-node-start">{t('flowEditor.badgeStart')}</span>}
        {data.isTerminal && <span className="flow-node-stop">{t('flowEditor.badgeStop')}</span>}
        {!!data.validationErrorCount && <span className="flow-node-validation-badge">{data.validationErrorCount}</span>}
        {data.runStatus && <span className="flow-group-status">{t(`flowEditor.groupStatus.${data.runStatus}`)}</span>}
      </div>
      {group.collapsed && <>
        <Handle id="main-target" type="target" position={vertical ? Position.Top : Position.Left} isConnectable={false} />
        <Handle id="main-source" type="source" position={vertical ? Position.Bottom : Position.Right} isConnectable={false} />
        {(['rework', 'loop'] as const).flatMap((route) => (['target', 'source'] as const).map((type, index) =>
          <Handle key={`${route}-${type}`} id={`${route}-${type}`} type={type} isConnectable={false}
            position={route === 'rework' ? (vertical ? Position.Left : Position.Bottom) : (vertical ? Position.Right : Position.Top)}
            style={vertical ? { top: `${38 + index * 24}%` } : { left: `${38 + index * 24}%` }} />))}
      </>}
    </div>
  );
}

export const FlowGroup = memo(FlowGroupComponent);
