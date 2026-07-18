import { NODE_KIND_META } from './FlowNode.jsx';

export function FlowOutline({ nodes, selectedNodeId, onSelectNode }) {
  return (
    <div className="flow-outline">
      <div className="flow-outline-count">
        {nodes.length} {nodes.length === 1 ? 'node' : 'nodes'}
      </div>
      {nodes.length === 0 ? (
        <div className="flow-panel-empty">No nodes in this flow.</div>
      ) : (
        <div className="flow-outline-list">
          {nodes.map((node) => {
            const meta = NODE_KIND_META[node.data?.nodeKind] || {};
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
