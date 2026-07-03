import { useCallback, useMemo, useState } from 'react';
import { Segmented, Space, Tag, Typography } from 'antd';
import ChangedFilesList from './ChangedFilesList.jsx';
import CodeFileTree from './CodeFileTree.jsx';
import FileEditorPane from './FileEditorPane.jsx';
import { useCodeWorkbench } from './useCodeWorkbench.js';
import { diffBaseLabel } from '../../utils/codeReview.js';

const { Text } = Typography;

/**
 * Shared "code changes" surface: a file panel (changed files or full tree) on the left
 * and a Monaco diff / file viewer (optionally editable) on the right. Parameterized by a
 * `dataSource` adapter so the same component can back the run code editor and (potentially)
 * the human gate review. `editMode` controls whether the file viewer is editable and shows
 * Save/Revert ('readonly' | 'direct-save').
 */
export default function CodeChangesWorkbench({ dataSource, refreshKey = 0, showFullTree = true, editMode = 'readonly', forms = false }) {
  const [panel, setPanel] = useState('changes');
  const [diffMode, setDiffMode] = useState('side-by-side');
  const [leftWidth, setLeftWidth] = useState(320);

  const wb = useCodeWorkbench({ dataSource, refreshKey, editMode });

  const startResize = useCallback((event) => {
    event.preventDefault();
    const startX = event.clientX;
    const startWidth = leftWidth;
    const onMove = (moveEvent) => {
      const next = startWidth + (moveEvent.clientX - startX);
      setLeftWidth(Math.min(640, Math.max(180, next)));
    };
    const onUp = () => {
      window.removeEventListener('mousemove', onMove);
      window.removeEventListener('mouseup', onUp);
      document.body.style.cursor = ''; document.body.style.userSelect = '';
    };
    document.body.style.cursor = 'col-resize'; document.body.style.userSelect = 'none';
    window.addEventListener('mousemove', onMove);
    window.addEventListener('mouseup', onUp);
  }, [leftWidth]);

  const handleTreeSelect = useCallback(({ path, changeStatus }) => {
    if (changeStatus) wb.openDiff(path); else wb.openFile(path);
  }, [wb]);

  const panelOptions = useMemo(() => {
    const opts = [{ label: `Changes (${wb.summary.filesChanged})`, value: 'changes' }];
    if (showFullTree) opts.push({ label: 'Files', value: 'tree' });
    return opts;
  }, [wb.summary.filesChanged, showFullTree]);

  const baseLabel = diffBaseLabel(wb.summary.diffBase);

  return (
    <div style={{ display: 'flex', height: '100%', minHeight: 0 }}>
      <div style={{ width: leftWidth, flexShrink: 0, display: 'flex', flexDirection: 'column', minWidth: 0 }}>
        <div style={{ padding: 8, borderBottom: '1px solid var(--border)', display: 'flex', flexDirection: 'column', gap: 6 }}>
          <Segmented size="small" options={panelOptions} value={panel} onChange={setPanel} block />
          <Space size={6} wrap>
            {baseLabel && <Tag color="blue" style={{ marginInlineEnd: 0 }}>{baseLabel}</Tag>}
            <Text type="secondary" style={{ fontSize: 12 }}>+{wb.summary.added} −{wb.summary.removed}</Text>
            {wb.summary.truncated && <Tag color="orange">truncated</Tag>}
          </Space>
        </div>
        <div style={{ flex: 1, minHeight: 0 }}>
          {panel === 'changes' ? (
            <ChangedFilesList changes={wb.changes} selectedPath={wb.selectedPath} onSelect={wb.openDiff} />
          ) : (
            <CodeFileTree dataSource={dataSource} onSelectFile={handleTreeSelect} />
          )}
        </div>
      </div>

      <div
        role="separator" aria-orientation="vertical" onMouseDown={startResize} title="Drag to resize"
        style={{ width: 5, flexShrink: 0, cursor: 'col-resize', background: 'var(--border)' }}
      />

      <FileEditorPane
        selectedPath={wb.selectedPath} viewMode={wb.viewMode} viewData={wb.viewData}
        diffMode={diffMode} onDiffModeChange={setDiffMode}
        editMode={editMode} editedContent={wb.editedContent} isDirty={wb.isDirty}
        onEdit={wb.onEdit} onSave={wb.save} onRevert={wb.revert}
        saving={wb.saving} saveError={wb.saveError}
        dataSource={dataSource}
        hasChanges={wb.changes.some((c) => c.path === wb.selectedPath)}
        forms={forms}
      />
    </div>
  );
}
