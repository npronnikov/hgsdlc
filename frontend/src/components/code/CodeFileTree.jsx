import { useEffect, useState } from 'react';
import { Empty, Tree } from 'antd';
import { FileOutlined, FolderOutlined } from '@ant-design/icons';
import { changeStatusMeta, sortTreeNodes } from '../../utils/codeReview.js';

function toTreeNode(node) {
  const meta = changeStatusMeta(node.change_status);
  return {
    key: node.path,
    title: (
      <span style={{ color: meta?.color }}>
        {node.name}
        {meta && <span style={{ marginLeft: 6, fontWeight: 600 }}>{meta.short}</span>}
      </span>
    ),
    icon: node.kind === 'dir' ? <FolderOutlined /> : <FileOutlined />,
    isLeaf: node.kind !== 'dir',
    // Carry raw metadata for selection handling.
    rawKind: node.kind,
    rawPath: node.path,
    rawChangeStatus: node.change_status || null,
  };
}

// Lazy, single-level workspace tree backed by dataSource.loadTree(path).
export default function CodeFileTree({ dataSource, onSelectFile, refreshKey }) {
  const [rootNodes, setRootNodes] = useState([]);
  const [ready, setReady] = useState(true);

  useEffect(() => {
    let cancelled = false;
    dataSource
      .loadTree('')
      .then((data) => {
        if (cancelled) return;
        setReady(data.workspace_ready !== false);
        setRootNodes(sortTreeNodes(data.nodes || []).map(toTreeNode));
      })
      .catch(() => {
        if (!cancelled) setRootNodes([]);
      });
    return () => {
      cancelled = true;
    };
  }, [dataSource, refreshKey]);

  const loadChildren = (treeNode) => {
    if (treeNode.rawKind !== 'dir') return Promise.resolve();
    return dataSource.loadTree(treeNode.rawPath).then((data) => {
      const children = sortTreeNodes(data.nodes || []).map(toTreeNode);
      setRootNodes((prev) => attachChildren(prev, treeNode.key, children));
    });
  };

  if (!ready) {
    return (
      <div style={{ display: 'grid', placeItems: 'center', height: '100%' }}>
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="Workspace not ready" />
      </div>
    );
  }

  return (
    <div style={{ overflow: 'auto', height: '100%', padding: 4 }}>
      <Tree
        showIcon
        blockNode
        treeData={rootNodes}
        loadData={loadChildren}
        onSelect={(_keys, info) => {
          const node = info.node;
          if (node.rawKind === 'dir') return;
          onSelectFile({ path: node.rawPath, changeStatus: node.rawChangeStatus });
        }}
      />
    </div>
  );
}

// Immutably attaches lazily-loaded children to the matching node.
function attachChildren(nodes, key, children) {
  return nodes.map((node) => {
    if (node.key === key) {
      return { ...node, children };
    }
    if (node.children) {
      return { ...node, children: attachChildren(node.children, key, children) };
    }
    return node;
  });
}
