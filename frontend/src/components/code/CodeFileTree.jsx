import { useEffect, useState } from 'react';
import { Empty, Tag, Tooltip, Tree } from 'antd';
import { FileOutlined, FolderOpenOutlined, FolderOutlined } from '@ant-design/icons';
import { changeStatusMeta, sortTreeNodes } from '../../utils/codeReview.js';

function toTreeNode(node) {
  const meta = changeStatusMeta(node.change_status);
  const isDir = node.kind === 'dir';
  return {
    key: node.path,
    title: (
      <span
        className="code-tree-node-title"
        title={node.path}
        style={{
          color: meta?.color,
          fontWeight: isDir ? 500 : 400,
          textDecoration: node.change_status === 'deleted' ? 'line-through' : 'none',
        }}
      >
        <span className={isDir ? '' : 'mono'} style={{ fontSize: 13 }}>{node.name}</span>
        {meta && (
          <span style={{ marginLeft: 6, fontWeight: 700, fontSize: 11 }}>{meta.short}</span>
        )}
        {node.produced && (
          <Tooltip title="Объявлен как produced_artifact во flow">
            <Tag color="purple" style={{ marginInlineStart: 6, marginInlineEnd: 0, lineHeight: '16px' }}>
              artifact
            </Tag>
          </Tooltip>
        )}
      </span>
    ),
    isLeaf: !isDir,
    // Carry raw metadata for selection / icon handling.
    rawKind: node.kind,
    rawPath: node.path,
    rawChangeStatus: node.change_status || null,
  };
}

// Open/closed folder and file icons, resolved per node by the Tree.
function renderIcon(nodeProps) {
  const isDir = nodeProps?.data?.rawKind === 'dir';
  if (!isDir) {
    return <FileOutlined style={{ color: 'var(--text-secondary, #8c8c8c)' }} />;
  }
  return nodeProps.expanded ? <FolderOpenOutlined /> : <FolderOutlined />;
}

// Lazy, single-level workspace tree backed by dataSource.loadTree(path).
//
// The tree is loaded once per run (and on remount when the Files panel is reopened). It is
// intentionally NOT re-fetched on the live-poll tick: replacing the whole node array would wipe
// lazily-loaded children of expanded folders and desync from antd's internal loaded/expanded
// state, which made nested folders break on expand. Live file changes are reflected by the
// Changes list; the structural tree refreshes when reopened.
export default function CodeFileTree({ dataSource, onSelectFile }) {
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
  }, [dataSource]);

  const loadChildren = (treeNode) => {
    if (!treeNode || treeNode.rawKind !== 'dir') return Promise.resolve();
    return dataSource.loadTree(treeNode.rawPath)
      .then((data) => {
        const children = sortTreeNodes(data.nodes || []).map(toTreeNode);
        setRootNodes((prev) => attachChildren(prev, treeNode.key, children));
      })
      .catch(() => {
        // Mark the node as an empty (loaded) leaf-ish dir so antd doesn't retry endlessly.
        setRootNodes((prev) => attachChildren(prev, treeNode.key, []));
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
    <div className="code-file-tree" style={{ height: '100%', padding: 4 }}>
      <Tree
        showIcon
        blockNode
        showLine={{ showLeafIcon: false }}
        expandAction="click"
        icon={renderIcon}
        treeData={rootNodes}
        loadData={loadChildren}
        onSelect={(_keys, info) => {
          const node = info?.node;
          if (!node || node.rawKind === 'dir') return;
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
