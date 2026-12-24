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

import { isRunTerminal } from '@shared/lib/ACTIVE_RUN_STATUSES';
import { useRunEditAccess } from '../hooks/useRunEditAccess';
import { useEffect, useMemo, useRef, useState } from 'react';
import { CodeChangesWorkbench, createRunCodeDataSource } from '@domains/runtime/code';
import { TESTIDS } from '@shared/index';
import type { RunCodeEditorProps } from '../model';

const POLL_INTERVAL_MS = 30_000;

export function RunCodeEditor({
  runId,
  runStatus,
  takeoverMode = null,
  runConsole,
}: RunCodeEditorProps): JSX.Element {
  const dataSource = useMemo(
    () => createRunCodeDataSource(String(runId ?? '')),
    [runId],
  );
  const rootRef = useRef<HTMLDivElement>(null);
  const [refreshKey, setRefreshKey] = useState(0);
  const [visible, setVisible] = useState(() => document.visibilityState !== 'hidden');
  // Keep-alive табов: панель может жить скрытой (display:none). Поллинг и первичный
  // refresh гоняем только когда панель реально видима — иначе невидимая вкладка
  // кода опрашивала бы workspace до конца рана.
  const [paneVisible, setPaneVisible] = useState(true);
  useEffect(() => {
    const el = rootRef.current;
    if (!el || typeof IntersectionObserver === 'undefined') {
      return undefined;
    }
    const observer = new IntersectionObserver((entries) => {
      setPaneVisible(entries.some((entry) => entry.isIntersecting));
    });
    observer.observe(el);
    return () => observer.disconnect();
  }, []);
  useEffect(() => {
    const update = () => setVisible(document.visibilityState !== 'hidden');
    document.addEventListener('visibilitychange', update);
    update();
    return () => document.removeEventListener('visibilitychange', update);
  }, []);
  const inConsole = runConsole !== undefined;
  const shown = (runConsole?.active ?? true) && visible && paneVisible;
  const pollingEnabled = shown && runStatus === 'running';
  const finished = isRunTerminal(runStatus) || runStatus === 'publish_failed';
  // Flow Debugger catches up only when polling resumes. The console also refreshes
  // a finished Run when returning to its editor from another view.
  const [last, setLast] = useState({ shown, runStatus, version: 0 });
  if (last.shown !== shown || last.runStatus !== runStatus) {
    const refresh = pollingEnabled || (inConsole && shown && (!last.shown || finished));
    setLast({ shown, runStatus, version: last.version + Number(refresh) });
  }

  useEffect(() => {
    if (!pollingEnabled) {
      return undefined;
    }
    const timer = setInterval(() => setRefreshKey((key) => key + 1), POLL_INTERVAL_MS);
    return () => clearInterval(timer);
  }, [pollingEnabled]);

  const localTakeover = runStatus === 'human_takeover' && takeoverMode === 'local';
  const canEdit = useRunEditAccess(runId, runConsole?.gateId, !!runConsole?.active && localTakeover);
  const editMode = localTakeover && (!inConsole || canEdit)
    ? 'direct-save'
    : 'readonly';

  return (
    <div ref={rootRef} style={{ height: '100%', minHeight: 0 }} data-testid={TESTIDS.run.codeEditor}>
      <CodeChangesWorkbench
        dataSource={dataSource}
        refreshKey={refreshKey + last.version}
        reconcileKey={inConsole ? last.version : undefined}
        backgroundRefreshEnabled={pollingEnabled || (inConsole && shown && (finished || runStatus === 'human_takeover'))}
        showFullTree
        editMode={editMode}
        showReadOnlyDraft={inConsole}
        defaultPanel="tree"
      />
    </div>
  );
}

export default RunCodeEditor;
