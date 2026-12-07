import { useEffect, useMemo, useRef, useState } from 'react';
import { Empty, Tag, Tooltip, Tree } from 'antd';
import type { DataNode } from 'antd/es/tree';
import { FileOutlined, FolderOpenOutlined, FolderOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { TFunction } from 'i18next';
import { buildChangedTree } from '../model/changedFilesTree';
import type { ChangedTreeNode } from '../model/changedFilesTree';
import { changeStatusMeta, formatChangeStat } from '../model/codeReview';
import type { CodeChange, CodeRepositoryGroup } from '../model/types';

interface ChangedFilesTreeProps {
  changes?: CodeChange[] | null;
  repositoryGroups?: CodeRepositoryGroup[] | null;
  selectedPath?: string | null;
  onSelect?: (path: string) => void;
  dirtyPaths?: Set<string> | null;
  actionPaths?: Set<string> | null;
}

interface ChangedTreeDataNode extends DataNode {
  children?: ChangedTreeDataNode[];
  /** Workspace-путь изменения — только у листьев. */
  changePath?: string;
  isDir?: boolean;
}

interface SelectInfoLike {
  node?: { changePath?: string };
}

interface RenderIconProps {
  data?: ChangedTreeDataNode | null;
  expanded?: boolean;
}

function collectDirKeys(nodes: ChangedTreeDataNode[], out: React.Key[] = []): React.Key[] {
  for (const node of nodes) {
    if (node.isDir) {
      out.push(node.key);
      collectDirKeys(node.children || [], out);
    }
  }
  return out;
}

function findLeafKey(nodes: ChangedTreeDataNode[], changePath: string): React.Key | null {
  for (const node of nodes) {
    if (node.isDir) {
      const found = findLeafKey(node.children || [], changePath);
      if (found !== null) return found;
    } else if (node.changePath === changePath) {
      return node.key;
    }
  }
  return null;
}

function toDataNode(
  node: ChangedTreeNode,
  keyPrefix: string,
  t: TFunction,
  dirtyPaths?: Set<string> | null,
  actionPaths?: Set<string> | null,
): ChangedTreeDataNode {
  const key = `${keyPrefix}:${node.kind}:${node.path}`;
  if (node.kind === 'dir') {
    return {
      key,
      isDir: true,
      // Каталог — только путь: выбираются только листья-файлы.
      selectable: false,
      title: (
        <span className="code-tree-node-title" title={node.path} style={{ fontWeight: 500 }}>
          {node.name}
        </span>
      ),
      children: (node.children || []).map((child) => toDataNode(child, keyPrefix, t, dirtyPaths, actionPaths)),
    };
  }
  const change = node.change as CodeChange;
  const meta = changeStatusMeta(change.status, t);
  const stat = formatChangeStat(change, t);
  const dirty = !!dirtyPaths && dirtyPaths.has(change.path);
  const action = !!actionPaths && actionPaths.has(change.path);
  return {
    key,
    isLeaf: true,
    changePath: change.path,
    title: (
      <span
        className="code-tree-node-title"
        title={change.path}
        style={{
          color: meta?.color,
          fontWeight: action ? 600 : 400,
          textDecoration: change.status === 'deleted' ? 'line-through' : 'none',
        }}
      >
        {action && (
          <Tooltip title={t('code.waitsYourAction')}>
            <span
              data-testid="action-badge"
              style={{
                display: 'inline-block',
                width: 6,
                height: 6,
                borderRadius: '50%',
                background: '#52c41a',
                boxShadow: '0 0 0 2px rgba(82,196,26,0.25)',
                marginRight: 6,
              }}
            />
          </Tooltip>
        )}
        <Tooltip title={meta?.label}>
          <span style={{ fontWeight: 700, fontSize: 11, marginRight: 6 }}>{meta?.short}</span>
        </Tooltip>
        <span className="mono" style={{ fontSize: 13 }}>{node.name}</span>
        {change.produced && (
          <Tooltip title={t('code.producedArtifactHint')}>
            <Tag color="purple" style={{ marginInlineStart: 6, marginInlineEnd: 0, lineHeight: '16px' }}>
              {t('code.artifactTag')}
            </Tag>
          </Tooltip>
        )}
        {dirty && (
          <Tooltip title={t('code.dirtyEditsHint')}>
            <span
              data-testid="dirty-badge"
              style={{ display: 'inline-block', width: 8, height: 8, borderRadius: '50%', background: '#faad14', marginLeft: 6 }}
            />
          </Tooltip>
        )}
        {stat && (
          <span style={{ marginLeft: 6, fontSize: 11, color: 'var(--text-secondary, #8c8c8c)' }}>{stat}</span>
        )}
      </span>
    ),
  };
}

// Открытые/закрытые папки и файлы — как в CodeFileTree.
function renderIcon(nodeProps: RenderIconProps): JSX.Element {
  if (!nodeProps?.data?.isDir) {
    return <FileOutlined style={{ color: 'var(--text-secondary, #8c8c8c)' }} />;
  }
  return nodeProps.expanded ? <FolderOpenOutlined /> : <FolderOutlined />;
}

/**
 * Вид «дерево» панели изменённых файлов: иерархия строится синхронно из уже
 * приходящего плоского набора изменений (buildChangedTree) — без lazy-загрузки
 * и новых эндпоинтов. Показывает только изменённые файлы; каталоги сворачиваемые,
 * всё развёрнуто по умолчанию. Выбор листа вызывает onSelect(change.path) —
 * тот же контракт, что у ChangedFilesList.
 */
export default function ChangedFilesTree({
  changes,
  repositoryGroups,
  selectedPath,
  onSelect,
  dirtyPaths,
  actionPaths,
}: ChangedFilesTreeProps): JSX.Element {
  const { t } = useTranslation();
  const groups = useMemo<CodeRepositoryGroup[]>(
    () => (Array.isArray(repositoryGroups) && repositoryGroups.length > 0
      ? repositoryGroups
      : [{ alias: '', changes: changes || [] }]),
    [repositoryGroups, changes],
  );
  const built = useMemo(() => groups.map((group) => {
    const nodes = buildChangedTree(group.changes || [], group.alias || '').map((node) =>
      toDataNode(node, group.alias || '', t, dirtyPaths, actionPaths),
    );
    return { group, nodes, dirKeys: new Set(collectDirKeys(nodes)) };
  }), [groups, t, dirtyPaths, actionPaths]);
  const grouped = groups.length > 1 || Boolean(groups[0]?.alias);
  const allDirKeys = useMemo(() => built.flatMap(({ dirKeys }) => [...dirKeys]), [built]);
  // Всё развёрнуто по умолчанию; новые каталоги (при обновлении изменений)
  // разворачиваются один раз, ручные сворачивания пользователя сохраняются.
  const [expandedKeys, setExpandedKeys] = useState<React.Key[]>(allDirKeys);
  const seenKeysRef = useRef<Set<string>>(new Set(allDirKeys.map(String)));
  useEffect(() => {
    const fresh = allDirKeys.filter((key) => !seenKeysRef.current.has(String(key)));
    if (fresh.length === 0) return;
    for (const key of fresh) seenKeysRef.current.add(String(key));
    setExpandedKeys((prev) => [...prev, ...fresh]);
  }, [allDirKeys]);
  const selectedKeys = useMemo(() => {
    if (!selectedPath) return [];
    for (const { nodes } of built) {
      const key = findLeafKey(nodes, selectedPath);
      if (key !== null) return [key];
    }
    return [];
  }, [built, selectedPath]);
  if (!changes || changes.length === 0) {
    return (
      <div style={{ display: 'grid', placeItems: 'center', height: '100%' }}>
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('code.noChanges')} />
      </div>
    );
  }
  return (
    <div className="code-changed-files code-changed-tree" style={{ overflow: 'auto', height: '100%', padding: 4 }}>
      {built.map(({ group, nodes, dirKeys }) => (
        <div key={group.alias || 'changes'}>
          {grouped && (
            <div
              className="mono"
              style={{
                padding: '6px 8px 4px',
                fontSize: 11,
                color: 'var(--text-muted)',
                borderTop: '1px solid var(--border)',
                borderBottom: '1px solid var(--border)',
                background: 'var(--surface)',
              }}
            >
              {group.alias || t('code.workspaceFallback')}
            </div>
          )}
          <Tree
            showIcon
            blockNode
            showLine={{ showLeafIcon: false }}
            expandAction="click"
            icon={renderIcon as (props: unknown) => React.ReactNode}
            treeData={nodes as DataNode[]}
            expandedKeys={expandedKeys.filter((key) => dirKeys.has(key))}
            onExpand={(keys) => setExpandedKeys((prev) => [
              ...prev.filter((key) => !dirKeys.has(key)),
              ...keys,
            ])}
            selectedKeys={selectedKeys}
            onSelect={(_keys, info) => {
              const changePath = (info as unknown as SelectInfoLike)?.node?.changePath;
              if (changePath) onSelect?.(changePath);
            }}
          />
        </div>
      ))}
    </div>
  );
}
