import { NODE_KIND_META } from './FlowNode.jsx';

export function FlowNodeLibrary({ disabled, onAddNode }) {
  const entries = Object.entries(NODE_KIND_META);

  return (
    <div className="flow-node-library">
      <div className="flow-node-library-list">
        {entries.map(([kind, meta]) => (
          <button
            key={kind}
            type="button"
            className={`flow-node-library-item ${meta.variant}`}
            disabled={disabled}
            aria-label={`Add ${meta.label}`}
            onClick={() => onAddNode(kind)}
          >
            <span className="flow-node-library-name">{meta.label}</span>
            <span className="flow-node-library-description">{meta.description}</span>
          </button>
        ))}
      </div>
    </div>
  );
}
