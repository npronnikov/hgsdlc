/**
 * SkillFilesPanel — панель «Files» skill-редактора: дерево пакетных файлов +
 * модалки создания папки/файла. Порт 1:1 из Card className="skill-files-panel"
 * в SkillEditor.jsx.
 *
 * В v1 эта панель жила внутри side-panel.skill-side-stack НАД skill-fields-panel.
 * Вынесена в отдельный компонент, чтобы SkillEditorPage положил её в side-panel
 * над SkillBasicFields — так восстанавливается v1-раскладка (Files сверху, поля
 * снизу), вместо того чтобы Files-панель болталась отдельной колонкой рядом с
 * editor-panel.
 *
 * Состояние приходит через props (useSkillEditor).
 */

import { useMemo } from 'react';
import { Button, Card, Input, Modal, Space, Tree, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import {
  DeleteOutlined,
  FileAddOutlined,
  FileOutlined,
  FolderAddOutlined,
  FolderOpenOutlined,
} from '@ant-design/icons';
import { getBaseName, getParentPath } from '../hooks/useSkillEditor';
import type { SkillFile } from '../model/types';

const { Text, Title } = Typography;

export interface SkillFilesPanelProps {
  isEditing: boolean;
  packageFiles: SkillFile[];
  folderPaths: string[];
  selectedTreeKey: string;
  onSelectFile: (path: string) => void;
  onSelectedTreeKeyChange: (key: string) => void;
  onCreateFolderClick: () => void | { open: boolean; initialPath: string };
  onCreateFileClick: () => void | { open: boolean; initialPath: string };
  onRemoveSelectedNode: () => void;
  createFolderModalOpen: boolean;
  newFolderPath: string;
  onNewFolderPathChange: (v: string) => void;
  onCancelCreateFolder: () => void;
  onConfirmCreateFolder: (path: string) => void;
  createFileModalOpen: boolean;
  newFilePath: string;
  onNewFilePathChange: (v: string) => void;
  onCancelCreateFile: () => void;
  onConfirmCreateFile: (path: string) => void;
}

interface TreeNode {
  key: string;
  title: string;
  isLeaf: boolean;
  icon: JSX.Element;
  children?: TreeNode[];
}

export function SkillFilesPanel(props: SkillFilesPanelProps): JSX.Element {
  const {
    isEditing,
    packageFiles,
    folderPaths,
    selectedTreeKey,
    onSelectFile,
    onSelectedTreeKeyChange,
    onCreateFolderClick,
    onCreateFileClick,
    onRemoveSelectedNode,
    createFolderModalOpen,
    newFolderPath,
    onNewFolderPathChange,
    onCancelCreateFolder,
    onConfirmCreateFolder,
    createFileModalOpen,
    newFilePath,
    onNewFilePathChange,
    onCancelCreateFile,
    onConfirmCreateFile,
  } = props;
  const { t } = useTranslation();

  const fileTreeData = useMemo<TreeNode[]>(() => {
    const folderMap = new Map<string, TreeNode>();
    const roots: TreeNode[] = [];

    const ensureFolderNode = (path: string): TreeNode | null => {
      if (!path) return null;
      if (folderMap.has(path)) return folderMap.get(path) ?? null;
      const node: TreeNode = {
        key: `folder:${path}`,
        title: getBaseName(path),
        isLeaf: false,
        icon: <FolderOpenOutlined />,
        children: [],
      };
      folderMap.set(path, node);
      const parent = getParentPath(path);
      if (parent) {
        const parentNode = ensureFolderNode(parent);
        parentNode?.children?.push(node);
      } else {
        roots.push(node);
      }
      return node;
    };

    folderPaths.forEach((path) => ensureFolderNode(path));

    packageFiles.forEach((item) => {
      const node: TreeNode = {
        key: `file:${item.path}`,
        title: getBaseName(item.path),
        isLeaf: true,
        icon: <FileOutlined />,
      };
      const parent = getParentPath(item.path);
      if (parent) {
        const parentNode = ensureFolderNode(parent);
        parentNode?.children?.push(node);
      } else {
        roots.push(node);
      }
    });

    const sortNodes = (nodes: TreeNode[]): void => {
      nodes.sort((a, b) => {
        if (!!a.isLeaf !== !!b.isLeaf) {
          return a.isLeaf ? 1 : -1;
        }
        return String(a.title).localeCompare(String(b.title), undefined, { sensitivity: 'base' });
      });
      nodes.forEach((node) => {
        if (Array.isArray(node.children)) sortNodes(node.children);
      });
    };

    sortNodes(roots);
    return roots;
  }, [folderPaths, packageFiles]);

  return (
    <>
      <Card className="skill-files-panel">
        <div className="skill-files-card-header">
          <Title level={5} style={{ margin: 0 }}>{t('catalog.files')}</Title>
          <Space size={6}>
            <Button
              size="small"
              icon={<FolderAddOutlined />}
              onClick={onCreateFolderClick}
              disabled={!isEditing}
              title={t('catalog.createFolder')}
            />
            <Button
              size="small"
              icon={<FileAddOutlined />}
              onClick={onCreateFileClick}
              disabled={!isEditing}
              title={t('catalog.createFile')}
            />
            <Button
              size="small"
              icon={<DeleteOutlined />}
              onClick={onRemoveSelectedNode}
              disabled={!isEditing || selectedTreeKey === 'file:SKILL.md'}
              title={t('catalog.deleteSelectedNode')}
            />
          </Space>
        </div>
        <div className="skill-files-tree">
          <Tree
            showIcon
            blockNode
            defaultExpandAll
            treeData={fileTreeData}
            selectedKeys={selectedTreeKey ? [selectedTreeKey] : []}
            onSelect={(keys, info) => {
              const key = String(keys?.[0] ?? info?.node?.key ?? '');
              if (!key) return;
              onSelectedTreeKeyChange(key);
              if (key.startsWith('file:')) {
                onSelectFile(key.slice('file:'.length));
              }
            }}
          />
        </div>
      </Card>
      <Modal
        title={t('catalog.createFolder')}
        open={createFolderModalOpen}
        onCancel={onCancelCreateFolder}
        onOk={() => onConfirmCreateFolder(newFolderPath)}
        okText={t('common.create')}
        cancelText={t('common.cancel')}
      >
        <Text className="muted">{t('catalog.folderPathHint')}</Text>
        <Input
          className="dialog-input"
          value={newFolderPath}
          onChange={(event) => onNewFolderPathChange(event.target.value)}
          placeholder="references"
          autoFocus
        />
      </Modal>
      <Modal
        title={t('catalog.createFile')}
        open={createFileModalOpen}
        onCancel={onCancelCreateFile}
        onOk={() => onConfirmCreateFile(newFilePath)}
        okText={t('common.create')}
        cancelText={t('common.cancel')}
      >
        <Text className="muted">{t('catalog.filePathHint')}</Text>
        <Input
          className="dialog-input"
          value={newFilePath}
          onChange={(event) => onNewFilePathChange(event.target.value)}
          placeholder="references/my-note.md"
          autoFocus
        />
      </Modal>
    </>
  );
}
