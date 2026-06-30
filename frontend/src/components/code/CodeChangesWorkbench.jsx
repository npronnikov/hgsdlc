import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Segmented, Space, Tag, Typography } from 'antd';
import ChangedFilesList from './ChangedFilesList.jsx';
import CodeFileTree from './CodeFileTree.jsx';
import DiffViewer from './DiffViewer.jsx';
import { diffBaseLabel } from '../../utils/codeReview.js';

const { Text } = Typography;

/**
 * Shared, read-only "code changes" surface: a file panel (changed files or full tree) on the left
 * and a Monaco diff / file viewer on the right. Parameterized by a `dataSource` adapter so the same
 * component can back the run code editor and (potentially) the human gate review.
 */
export default function CodeChangesWorkbench({ dataSource, refreshKey = 0, showFullTree = true }) {
  const [panel, setPanel] = useState('changes');
  const [changes, setChanges] = useState([]);
  const [summary, setSummary] = useState({ diffBase: '', filesChanged: 0, added: 0, removed: 0, truncated: false });
  const [selectedPath, setSelectedPath] = useState(null);
  const [viewMode, setViewMode] = useState('diff'); // 'diff' | 'file'
  const [diffMode, setDiffMode] = useState('side-by-side');
  const [viewData, setViewData] = useState(null);
  const [leftWidth, setLeftWidth] = useState(320);
  const requestRef = useRef(0);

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
      document.body.style.cursor = '';
      document.body.style.userSelect = '';
    };
    document.body.style.cursor = 'col-resize';
    document.body.style.userSelect = 'none';
    window.addEventListener('mousemove', onMove);
    window.addEventListener('mouseup', onUp);
  }, [leftWidth]);

  // Load the changed-file list on mount and whenever the parent bumps refreshKey.
  useEffect(() => {
    let cancelled = false;
    dataSource
      .loadChanges()
      .then((data) => {
        if (cancelled) return;
        setChanges(data.changes || []);
        setSummary({
          diffBase: data.diff_base || '',
          filesChanged: data.files_changed || 0,
          added: data.added || 0,
          removed: data.removed || 0,
          truncated: !!data.truncated,
        });
      })
      .catch(() => {
        if (!cancelled) setChanges([]);
      });
    return () => {
      cancelled = true;
    };
  }, [dataSource, refreshKey]);

  const openDiff = useCallback((path) => {
    setSelectedPath(path);
    setViewMode('diff');
    const reqId = ++requestRef.current;
    dataSource.loadDiff(path).then((data) => {
      if (reqId !== requestRef.current) return;
      setViewData(data);
    }).catch(() => {
      if (reqId === requestRef.current) setViewData(null);
    });
  }, [dataSource]);

  const openFile = useCallback((path) => {
    setSelectedPath(path);
    setViewMode('file');
    const reqId = ++requestRef.current;
    dataSource.loadFile(path).then((data) => {
      if (reqId !== requestRef.current) return;
      setViewData(data);
    }).catch(() => {
      if (reqId === requestRef.current) setViewData(null);
    });
  }, [dataSource]);

  // When the active file's diff is re-fetched on refresh, keep it fresh.
  useEffect(() => {
    if (!selectedPath) return;
    if (viewMode === 'diff') openDiff(selectedPath);
    else openFile(selectedPath);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [refreshKey]);

  const handleTreeSelect = useCallback(({ path, changeStatus }) => {
    if (changeStatus) openDiff(path);
    else openFile(path);
  }, [openDiff, openFile]);

  const panelOptions = useMemo(() => {
    const opts = [{ label: `Changes (${summary.filesChanged})`, value: 'changes' }];
    if (showFullTree) opts.push({ label: 'Files', value: 'tree' });
    return opts;
  }, [summary.filesChanged, showFullTree]);

  const baseLabel = diffBaseLabel(summary.diffBase);

  return (
    <div style={{ display: 'flex', height: '100%', minHeight: 0 }}>
      <div style={{ width: leftWidth, flexShrink: 0, display: 'flex', flexDirection: 'column', minWidth: 0 }}>
        <div style={{ padding: 8, borderBottom: '1px solid var(--border)', display: 'flex', flexDirection: 'column', gap: 6 }}>
          <Segmented size="small" options={panelOptions} value={panel} onChange={setPanel} block />
          <Space size={6} wrap>
            {baseLabel && <Tag color="blue" style={{ marginInlineEnd: 0 }}>{baseLabel}</Tag>}
            <Text type="secondary" style={{ fontSize: 12 }}>
              +{summary.added} −{summary.removed}
            </Text>
            {summary.truncated && <Tag color="orange">truncated</Tag>}
          </Space>
        </div>
        <div style={{ flex: 1, minHeight: 0 }}>
          {panel === 'changes' ? (
            <ChangedFilesList changes={changes} selectedPath={selectedPath} onSelect={openDiff} />
          ) : (
            <CodeFileTree dataSource={dataSource} onSelectFile={handleTreeSelect} />
          )}
        </div>
      </div>

      <div
        role="separator"
        aria-orientation="vertical"
        onMouseDown={startResize}
        title="Drag to resize"
        style={{ width: 5, flexShrink: 0, cursor: 'col-resize', background: 'var(--border)' }}
      />

      <div style={{ flex: 1, minWidth: 0, display: 'flex', flexDirection: 'column' }}>
        <div style={{ padding: '6px 10px', borderBottom: '1px solid var(--border)', display: 'flex', alignItems: 'center', gap: 12 }}>
          <Text className="mono" ellipsis style={{ flex: 1, fontSize: 12 }}>
            {selectedPath || '—'}
          </Text>
          {viewMode === 'diff' && selectedPath && (
            <Segmented
              size="small"
              value={diffMode}
              onChange={setDiffMode}
              options={[
                { label: 'Side by side', value: 'side-by-side' },
                { label: 'Inline', value: 'inline' },
                { label: 'Patch', value: 'patch' },
              ]}
            />
          )}
        </div>
        <div style={{ flex: 1, minHeight: 0 }}>
          {!selectedPath ? (
            <DiffViewer mode="file" content={null} emptyText="Select a file to view its changes" />
          ) : viewMode === 'file' ? (
            <DiffViewer
              mode="file"
              language={viewData?.language}
              content={viewData?.content ?? null}
              binary={!!viewData?.is_binary}
              tooLarge={!!viewData?.too_large}
            />
          ) : (
            <DiffViewer
              mode="diff"
              diffMode={diffMode}
              language={languageFromPath(selectedPath)}
              patch={viewData?.patch}
              originalContent={viewData?.original_content}
              modifiedContent={viewData?.modified_content}
              binary={!!viewData?.is_binary}
              tooLarge={!!viewData?.too_large}
            />
          )}
        </div>
      </div>
    </div>
  );
}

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
