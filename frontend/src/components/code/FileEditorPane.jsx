import { Button, Segmented, Space, Typography } from 'antd';
import DiffViewer from './DiffViewer.jsx';

const { Text } = Typography;

function languageFromPath(path) {
  if (!path) return undefined;
  const ext = path.split('.').pop().toLowerCase();
  const map = {
    java: 'java', js: 'javascript', jsx: 'javascript', ts: 'typescript', tsx: 'typescript',
    py: 'python', json: 'json', yaml: 'yaml', yml: 'yaml', xml: 'xml', html: 'html',
    css: 'css', scss: 'scss', md: 'markdown', sql: 'sql', sh: 'shell', go: 'go', rs: 'rust',
  };
  return map[ext];
}

/** Правый пейн код-поверхности: заголовок с diff-режимом и Save/Revert + просмотрщик/редактор. */
export default function FileEditorPane({
  selectedPath, viewMode, viewData, diffMode, onDiffModeChange,
  editMode = 'readonly', editedContent, isDirty = false,
  onEdit, onSave, onRevert, saving = false, saveError = '',
}) {
  const editable = editMode !== 'readonly';
  const showEditActions = editable && viewMode === 'file' && !!selectedPath;

  return (
    <div style={{ flex: 1, minWidth: 0, display: 'flex', flexDirection: 'column' }}>
      <div style={{ padding: '6px 10px', borderBottom: '1px solid var(--border)', display: 'flex', alignItems: 'center', gap: 12 }}>
        <Text className="mono" ellipsis style={{ flex: 1, fontSize: 12 }}>{selectedPath || '—'}</Text>
        {viewMode === 'diff' && selectedPath && (
          <Segmented
            size="small" value={diffMode} onChange={onDiffModeChange}
            options={[
              { label: 'Side by side', value: 'side-by-side' },
              { label: 'Inline', value: 'inline' },
              { label: 'Patch', value: 'patch' },
            ]}
          />
        )}
        {showEditActions && (
          <Space size={6}>
            {saveError && <Text type="danger" style={{ fontSize: 12 }}>{saveError}</Text>}
            <Button size="small" onClick={onRevert} disabled={!isDirty || saving}>Revert</Button>
            <Button size="small" type="primary" onClick={onSave} disabled={!isDirty} loading={saving}>Save</Button>
          </Space>
        )}
      </div>
      <div style={{ flex: 1, minHeight: 0 }}>
        {!selectedPath ? (
          <DiffViewer mode="file" content={null} emptyText="Select a file to view its changes" />
        ) : viewMode === 'file' ? (
          <DiffViewer
            mode="file"
            language={viewData?.language}
            content={editable ? (editedContent ?? '') : (viewData?.content ?? null)}
            readOnly={!editable}
            onChange={editable ? onEdit : undefined}
            binary={!!viewData?.is_binary}
            tooLarge={!!viewData?.too_large}
          />
        ) : (
          <DiffViewer
            mode="diff" diffMode={diffMode} language={languageFromPath(selectedPath)}
            patch={viewData?.patch} originalContent={viewData?.original_content}
            modifiedContent={viewData?.modified_content}
            binary={!!viewData?.is_binary} tooLarge={!!viewData?.too_large}
          />
        )}
      </div>
    </div>
  );
}
