import { useEffect, useState } from 'react';
import { Empty, Tag, Tooltip, Tree } from 'antd';
import type { DataNode } from 'antd/es/tree';
import { FileOutlined, FolderOpenOutlined, FolderOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { TFunction } from 'i18next';
import { changeStatusMeta, sortTreeNodes } from '../model/codeReview';
import type { CodeTreeNode, CodeTreeData, DataSourceAdapter } from '../model/types';

interface CodeTreeNodeMeta extends CodeTreeNode {
  change_status?: string | null;
}

interface CodeTreeDataNode extends DataNode {
  rawKind?: string;
  rawPath?: string;
  rawChangeStatus?: string | null;
  children?: CodeTreeDataNode[];
}

interface LoadNodeLike {
  rawKind?: string;
  rawPath?: string;
  key?: React.Key;
}

interface SelectInfoLike {
  node?: LoadNodeLike & { rawKind?: string; rawPath?: string; rawChangeStatus?: string | null };
}

interface TreeSelectFile {
  path: string;
  changeStatus?: string | null;
}

interface CodeFileTreeProps {
  dataSource: DataSourceAdapter;
  onSelectFile: (selection: TreeSelectFile) => void;
}

function toTreeNode(node: CodeTreeNodeMeta, t: TFunction): CodeTreeDataNode {
  const meta = changeStatusMeta(node.change_status, t);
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
          <Tooltip title={t('code.producedArtifactHint')}>
            <Tag color="purple" style={{ marginInlineStart: 6, marginInlineEnd: 0, lineHeight: '16px' }}>
              {t('code.artifactTag')}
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

interface RenderIconProps {
  data?: { rawKind?: string } | null;
  expanded?: boolean;
}

// Open/closed folder and file icons, resolved per node by the Tree.
function renderIcon(nodeProps: RenderIconProps): JSX.Element {
  const isDir = nodeProps?.data?.rawKind === 'dir';
  if (!isDir) {
    return <FileOutlined style={{ color: 'var(--text-secondary, #8c8c8c)' }} />;
  }
  return nodeProps.expanded ? <FolderOpenOutlined /> : <FolderOutlined />;
}

// Immutably attaches lazily-loaded children to the matching node.
function attachChildren(
  nodes: CodeTreeDataNode[],
  key: React.Key,
  children: CodeTreeDataNode[],
): CodeTreeDataNode[] {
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

// Lazy, single-level workspace tree backed by dataSource.loadTree(path).
//
// The tree is loaded once per run (and on remount when the Files panel is reopened). It is
// intentionally NOT re-fetched on the live-poll tick: replacing the whole node array would wipe
// lazily-loaded children of expanded folders and desync from antd's internal loaded/expanded
// state, which made nested folders break on expand. Live file changes are reflected by the
// Changes list; the structural tree refreshes when reopened.
export default function CodeFileTree({
  dataSource,
  onSelectFile,
}: CodeFileTreeProps): JSX.Element {
  const { t } = useTranslation();
  const [rootNodes, setRootNodes] = useState<CodeTreeDataNode[]>([]);
  const [ready, setReady] = useState(true);

  useEffect(() => {
    let cancelled = false;
    const loadTree = dataSource.loadTree;
    if (!loadTree) {
      setRootNodes([]);
      return;
    }
    loadTree('')
      .then((data: CodeTreeData) => {
        if (cancelled) return;
        setReady(data.workspace_ready !== false);
        setRootNodes(sortTreeNodes(data.nodes || []).map((node) => toTreeNode(node, t)));
      })
      .catch(() => {
        if (!cancelled) setRootNodes([]);
      });
    return () => {
      cancelled = true;
    };
  }, [dataSource, t]);

  const loadChildren = (treeNode: LoadNodeLike | null): Promise<void> => {
    if (!treeNode || treeNode.rawKind !== 'dir') return Promise.resolve();
    const loadTree = dataSource.loadTree;
    if (!loadTree) return Promise.resolve();
    return loadTree(treeNode.rawPath || '')
      .then((data: CodeTreeData) => {
        const children = sortTreeNodes(data.nodes || []).map((node) => toTreeNode(node, t));
        setRootNodes((prev) => attachChildren(prev, treeNode.key as React.Key, children));
      })
      .catch(() => {
        // Mark the node as an empty (loaded) leaf-ish dir so antd doesn't retry endlessly.
        setRootNodes((prev) => attachChildren(prev, treeNode.key as React.Key, []));
      });
  };

  if (!ready) {
    return (
      <div style={{ display: 'grid', placeItems: 'center', height: '100%' }}>
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('code.workspaceNotReady')} />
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
        icon={renderIcon as (props: unknown) => React.ReactNode}
        treeData={rootNodes as DataNode[]}
        loadData={loadChildren as (node: unknown) => Promise<void>}
        onSelect={(_keys, info) => {
          const node = (info as unknown as SelectInfoLike)?.node;
          if (!node || node.rawKind === 'dir') return;
          onSelectFile({ path: node.rawPath || '', changeStatus: node.rawChangeStatus });
        }}
      />
    </div>
  );
}
