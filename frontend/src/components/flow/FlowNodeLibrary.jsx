import { useState } from 'react';
import { Input } from 'antd';
import { SearchOutlined } from '@ant-design/icons';
import { NODE_KIND_META } from './FlowNode.jsx';

export function FlowNodeLibrary({ disabled, onAddNode }) {
  const [query, setQuery] = useState('');
  const normalizedQuery = query.trim().toLowerCase();
  const entries = Object.entries(NODE_KIND_META).filter(([, meta]) => (
    `${meta.label} ${meta.description}`.toLowerCase().includes(normalizedQuery)
  ));

  return (
    <div className="flow-node-library">
      <Input
        allowClear
        size="small"
        prefix={<SearchOutlined />}
        placeholder="Filter node types…"
        value={query}
        onChange={(event) => setQuery(event.target.value)}
      />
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
