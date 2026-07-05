import { useEffect, useMemo, useState } from 'react';
import CodeChangesWorkbench from '../code/CodeChangesWorkbench.jsx';
import { createRunCodeDataSource } from '../code/runCodeDataSource.js';

const TERMINAL_STATUSES = ['completed', 'failed', 'cancelled', 'crashed'];
const POLL_INTERVAL_MS = 4000;

/**
 * Run-level code editor tab. Shows the lazy workspace tree, changed-file list and per-file
 * diff against the run base SHA, live-refreshed via polling while the run is active. Files are
 * read-only except when the run is in `human_takeover` (Save/Revert enabled), since that's the
 * only state where a human is expected to be directly editing the workspace. Defaults to the
 * full file tree view rather than the changes list.
 */
export default function RunCodeEditor({ runId, runStatus, takeoverMode = null }) {
  const dataSource = useMemo(() => createRunCodeDataSource(runId), [runId]);
  const [refreshKey, setRefreshKey] = useState(0);

  useEffect(() => {
    if (TERMINAL_STATUSES.includes(runStatus)) {
      return undefined;
    }
    const timer = setInterval(() => setRefreshKey((key) => key + 1), POLL_INTERVAL_MS);
    return () => clearInterval(timer);
  }, [runStatus]);

  const editMode = runStatus === 'human_takeover' && takeoverMode === 'local'
    ? 'direct-save'
    : 'readonly';

  return (
    <div style={{ height: '100%', minHeight: 0 }}>
      <CodeChangesWorkbench
        dataSource={dataSource}
        refreshKey={refreshKey}
        showFullTree
        editMode={editMode}
        defaultPanel="tree"
      />
    </div>
  );
}
