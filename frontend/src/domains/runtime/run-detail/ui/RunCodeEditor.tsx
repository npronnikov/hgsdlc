/**
 * RunCodeEditor — порт frontend/src/components/run/RunCodeEditor.jsx (42 строки).
 * 1:1 перенос.
 *
 * Run-level code editor tab. Показывает ленивое дерево workspace, список изменённых
 * файлов и per-file diff относительно base SHA run, live-refresh через поллинг, пока
 * run активен. Файлы только для чтения, кроме состояния `human_takeover` (Save/Revert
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

const TERMINAL_STATUSES = ['completed', 'failed', 'cancelled', 'crashed'];
const POLL_INTERVAL_MS = 4000;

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

  useEffect(() => {
    // Порт RunCodeEditor.jsx:19-25 — поллим, пока runStatus не терминальный.
    // В отличие от прошлой версии v2, НЕ гасим поллинг при null/undefined статусе
    // (run ещё грузится) — тогда live-refresh code-tab остаётся активным.
    if (runStatus != null && TERMINAL_STATUSES.includes(runStatus)) {
      return undefined;
    }
    const timer = setInterval(() => setRefreshKey((key) => key + 1), POLL_INTERVAL_MS);
    return () => clearInterval(timer);
  }, [runStatus]);

  const editMode = runStatus === 'human_takeover' && takeoverMode === 'local'
    ? 'direct-save'
    : 'readonly';

  return (
    <div style={{ height: '100%', minHeight: 0 }} data-testid={TESTIDS.run.codeEditor}>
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

export default RunCodeEditor;
