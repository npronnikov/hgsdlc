/**
 * SkillContentEditor — Monaco-style source+preview редактора SKILL.md + дерево файлов.
 * Порт дословный из левого Card className="editor-panel" и правого Card className="skill-files-panel"
 * в SkillEditor.jsx.
 *
 * ВАЖНО: frontend2 ещё не подключил @monaco-editor/react. Чтобы сохранить поведение исходной страницы
 * (Source слева + Preview справа, scroll-sync) без новой зависимости — здесь используется textarea
 * с теми же className/structure. className/structure/DOM 1:1 с source где возможно; переключение на
 * Monaco тривиально — достаточно заменить <textarea> на <Editor> в editor-pane-body.
 *
 * Состояние приходит через props (useSkillEditor).
 */

import { useMemo } from 'react';
import { Button, Card, Input, Modal, Space, Tree, Typography } from 'antd';
import {
  DeleteOutlined,
  FileAddOutlined,
  FileOutlined,
  FolderAddOutlined,
  FolderOpenOutlined,
} from '@ant-design/icons';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import {
  getBaseName,
  getParentPath,
} from '../hooks/useSkillEditor';
import { parseEditorPreview, wrapFrontmatterBlock } from '../model/skillFrontmatter';
import type { SkillFile } from '../model/types';

const { Text, Title } = Typography;

export interface SkillContentEditorProps {
  isEditing: boolean;
  // file state
  packageFiles: SkillFile[];
  folderPaths: string[];
  selectedFilePath: string;
  selectedTreeKey: string;
  editorValue: string;
  // file ops
  onSelectFile: (path: string) => void;
  onEditorValueChange: (value: string) => void;
  onSelectedTreeKeyChange: (key: string) => void;
  onCreateFolderClick: () => void | { open: boolean; initialPath: string };
  onCreateFileClick: () => void | { open: boolean; initialPath: string };
  onRemoveSelectedNode: () => void;
  // modals state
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

export function SkillContentEditor(props: SkillContentEditorProps): JSX.Element {
  const {
    isEditing,
    packageFiles,
    folderPaths,
    selectedFilePath,
    selectedTreeKey,
    editorValue,
    onSelectFile,
    onEditorValueChange,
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

  const previewContent = useMemo(() => parseEditorPreview(editorValue), [editorValue]);
  const frontmatterBlock = useMemo(
    () => wrapFrontmatterBlock(previewContent.frontmatter),
    [previewContent.frontmatter],
  );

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

  const sourceBlock = (
    <div className="editor-pane">
      <Text strong>Source</Text>
      <div className="editor-pane-body">
        <Input.TextArea
          value={editorValue}
          onChange={(event) => onEditorValueChange(event.target.value)}
          autoSize={{ minRows: 25 }}
          style={{
            width: '100%',
            height: '100%',
            fontFamily: "'Monaco', 'Menlo', 'Ubuntu Mono', 'Consolas', 'source-code-pro', monospace",
            fontSize: 14,
            lineHeight: '25px',
          }}
        />
      </div>
    </div>
  );

  const previewBody = (
    <div className="editor-pane">
      <Text strong>Preview</Text>
      <div className="editor-pane-body markdown-preview">
        {selectedFilePath === 'SKILL.md' && frontmatterBlock && (
          <pre className="frontmatter-block">{frontmatterBlock}</pre>
        )}
        {selectedFilePath === 'SKILL.md' ? (
          <ReactMarkdown remarkPlugins={[remarkGfm]}>
            {previewContent.body || ''}
          </ReactMarkdown>
        ) : (
          <pre className="frontmatter-block">{editorValue || ''}</pre>
        )}
      </div>
    </div>
  );

  return (
    <>
      <Card className="editor-panel">
        {isEditing ? (
          <div className="editor-split">
            {sourceBlock}
            {previewBody}
          </div>
        ) : (
          <div className="editor-pane">
            <Text className="muted">Preview</Text>
            <div className="editor-pane-body markdown-preview">
              {selectedFilePath === 'SKILL.md' && frontmatterBlock && (
                <pre className="frontmatter-block">{frontmatterBlock}</pre>
              )}
              {selectedFilePath === 'SKILL.md' ? (
                <ReactMarkdown remarkPlugins={[remarkGfm]}>
                  {previewContent.body || ''}
                </ReactMarkdown>
              ) : (
                <pre className="frontmatter-block">{editorValue || ''}</pre>
              )}
            </div>
          </div>
        )}
      </Card>
      <Card className="skill-files-panel">
        <div className="skill-files-card-header">
          <Title level={5} style={{ margin: 0 }}>Files</Title>
          <Space size={6}>
            <Button
              size="small"
              icon={<FolderAddOutlined />}
              onClick={onCreateFolderClick}
              disabled={!isEditing}
              title="Create folder"
            />
            <Button
              size="small"
              icon={<FileAddOutlined />}
              onClick={onCreateFileClick}
              disabled={!isEditing}
              title="Create file"
            />
            <Button
              size="small"
              icon={<DeleteOutlined />}
              onClick={onRemoveSelectedNode}
              disabled={!isEditing || selectedTreeKey === 'file:SKILL.md'}
              title="Delete selected file or folder"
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
        title="Create folder"
        open={createFolderModalOpen}
        onCancel={onCancelCreateFolder}
        onOk={() => onConfirmCreateFolder(newFolderPath)}
        okText="Create"
        cancelText="Cancel"
      >
        <Text className="muted">Folder path (any valid folder name or nested path)</Text>
        <Input
          className="dialog-input"
          value={newFolderPath}
          onChange={(event) => onNewFolderPathChange(event.target.value)}
          placeholder="references"
          autoFocus
        />
      </Modal>
      <Modal
        title="Create file"
        open={createFileModalOpen}
        onCancel={onCancelCreateFile}
        onOk={() => onConfirmCreateFile(newFilePath)}
        okText="Create"
        cancelText="Cancel"
      >
        <Text className="muted">File path (must be inside a folder, `SKILL.md` stays at root)</Text>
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
