/**
 * FlowOutline — обзор нод flow (count + индикатор типа + title + id) с
 * click-to-select. Порт 1:1 из frontend/src/components/flow/FlowOutline.jsx.
 *
 * В v1 жил в левой колонке workspace (Collapse «Outline»); в v2 размещён в правой
 * панели редактора — функциональность (обзор и навигация по нодам) сохранена.
 */

import { useTranslation } from 'react-i18next';

import { NODE_KIND_META } from '../../flow-graph';

interface FlowOutlineNode {
  id: string;
  data?: { nodeKind?: string; title?: string } | null;
}

export interface FlowOutlineProps {
  nodes: FlowOutlineNode[];
  selectedNodeId: string | null;
  onSelectNode: (nodeId: string) => void;
}

export function FlowOutline({ nodes, selectedNodeId, onSelectNode }: FlowOutlineProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <div className="flow-outline">
      <div className="flow-outline-count">
        {t('flowEditor.nodesCount', { count: nodes.length })}
      </div>
      {nodes.length === 0 ? (
        <div className="flow-panel-empty">{t('flowEditor.emptyNoNodes')}</div>
      ) : (
        <div className="flow-outline-list">
          {nodes.map((node) => {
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
          })}
        </div>
      )}
    </div>
  );
}
