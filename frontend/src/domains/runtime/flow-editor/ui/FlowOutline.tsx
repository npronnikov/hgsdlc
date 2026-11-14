/**
 * FlowOutline — обзор нод flow (count + индикатор типа + title + id) с
 * click-to-select. Порт 1:1 из frontend/src/components/flow/FlowOutline.jsx.
 *
 * В v1 жил в левой колонке workspace (Collapse «Outline»); в v2 размещён в правой
 * панели редактора — функциональность (обзор и навигация по нодам) сохранена.
 */

import { useTranslation } from 'react-i18next';

import { readFlowGroups } from '../../lib/flowGroups';
import type { FlowGroup } from '../../lib/types';
import { NODE_KIND_META } from '../../flow-graph';

interface FlowOutlineNode {
  id: string;
  data?: { nodeKind?: string; title?: string; groupId?: string } | null;
}

export interface FlowOutlineProps {
  nodes: FlowOutlineNode[];
  groups?: FlowGroup[];
  expandedGroups?: ReadonlySet<string>;
  onToggleGroup?: (id: string) => void;
  selectedNodeId: string | null;
  onSelectNode: (nodeId: string) => void;
}

export function FlowOutline({ nodes, groups, expandedGroups, onToggleGroup, selectedNodeId, onSelectNode }: FlowOutlineProps): JSX.Element {
  const { t } = useTranslation();
  const declaredGroups = readFlowGroups(groups);
  const renderNode = (node: FlowOutlineNode): JSX.Element => {
    const meta = (node.data?.nodeKind && NODE_KIND_META[node.data.nodeKind]) || { label: '', variant: '' };
    const active = node.id === selectedNodeId;
    return (
      <button
        key={node.id}
        type="button"
        className={`flow-outline-item${active ? ' is-active' : ''}`}
        aria-label={`Select node ${node.id}`}
        aria-current={active ? 'true' : undefined}
        onClick={() => onSelectNode(node.id)}
      >
        <span className={`flow-outline-kind ${meta.variant || ''}`} />
        <span className="flow-outline-copy">
          <span className="flow-outline-title">{node.data?.title || node.id}</span>
          <span className="flow-outline-id mono">{node.id}</span>
        </span>
      </button>
    );
  };
  return (
    <div className="flow-outline">
      <div className="flow-outline-count">
        {t('flowEditor.nodesCount', { count: nodes.length })}
      </div>
      {nodes.length === 0 ? (
        <div className="flow-panel-empty">{t('flowEditor.emptyNoNodes')}</div>
      ) : (
        <div className="flow-outline-list">
          {declaredGroups.map((group) => {
            const children = nodes.filter((node) => node.data?.groupId === group.id);
            if (!children.length) return null;
            const expanded = expandedGroups?.has(group.id) ?? false;
            return <div className="flow-outline-group" key={group.id}>
              <button type="button" className="flow-group-toggle" aria-expanded={expanded}
                aria-label={`${t(expanded ? 'flowEditor.collapseGroup' : 'flowEditor.expandGroup')}: ${group.title}`}
                onClick={() => onToggleGroup?.(group.id)}>
                <span aria-hidden>{expanded ? '▾' : '▸'}</span>{group.title}
              </button>
              {expanded && <div className="flow-outline-group-nodes">{children.map(renderNode)}</div>}
            </div>;
          })}
          {nodes.filter((node) => !declaredGroups.some((group) => group.id === node.data?.groupId)).map(renderNode)}
        </div>
      )}
    </div>
  );
}
