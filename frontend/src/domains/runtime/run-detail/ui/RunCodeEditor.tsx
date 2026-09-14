/**
 * RunCodeEditor — порт frontend/src/components/run/RunCodeEditor.jsx (42 строки).
 * 1:1 перенос.
 *
 * Run-level code editor tab. Показывает ленивое дерево workspace, список изменённых
 * файлов и per-file diff относительно base SHA run, live-refresh через поллинг во время
 * `running`. Файлы только для чтения, кроме состояния `human_takeover` (Save/Revert
 * активны), так как это единственный режим, где человек ожидаемо редактирует workspace
 * напрямую. По умолчанию — полный file tree, а не список изменений.
 *
 * Источник данных — `createRunCodeDataSource` из `@domains/runtime/code`, верстак —
 * `CodeChangesWorkbench` оттуда же.
 */

import { useEffect, useMemo, useState } from 'react';
import { CodeChangesWorkbench, createRunCodeDataSource } from '@domains/runtime/code';
import { TESTIDS } from '@shared/index';
import type { RunCodeEditorProps } from '../model';

const POLL_INTERVAL_MS = 10_000;

export function RunCodeEditor({
  runId,
  runStatus,
  takeoverMode = null,
}: RunCodeEditorProps): JSX.Element {
  const dataSource = useMemo(
    () => createRunCodeDataSource(String(runId ?? '')),
    [runId],
  );
  const [refreshKey, setRefreshKey] = useState(0);
  const [visible, setVisible] = useState(() => document.visibilityState !== 'hidden');
  useEffect(() => {
    const update = () => setVisible(document.visibilityState !== 'hidden');
    document.addEventListener('visibilitychange', update);
    update();
    return () => document.removeEventListener('visibilitychange', update);
  }, []);
  const pollingEnabled = runStatus === 'running' && visible;

  useEffect(() => {
    if (!pollingEnabled) {
      return undefined;
    }
    const timer = setInterval(() => setRefreshKey((key) => key + 1), POLL_INTERVAL_MS);
    return () => clearInterval(timer);
  }, [pollingEnabled]);

  const editMode = runStatus === 'human_takeover' && takeoverMode === 'local'
    ? 'direct-save'
    : 'readonly';

  return (
    <div style={{ height: '100%', minHeight: 0 }} data-testid={TESTIDS.run.codeEditor}>
      <CodeChangesWorkbench
        dataSource={dataSource}
        refreshKey={refreshKey}
        backgroundRefreshEnabled={pollingEnabled}
        showFullTree
        editMode={editMode}
        defaultPanel="tree"
      />
    </div>
  );
}

export default RunCodeEditor;
