/**
 * RunsSidePanel — содержимое вкладки «Запуски» в левой панели Debug.
 *
 * Не владеет state — все props из композитора.
 */

import { Badge, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import { isRunActive } from '@shared/lib/ACTIVE_RUN_STATUSES';

import { runStatusColor } from '../lib/flowDebuggerFormat';
// Селф-бочка, а не '../api': зонный линт запрещает ui→api, type-only через бочку фичи —
// sanctioned-исключение (05-decision.md §5.6).
import type { DebugRunEntry } from '@domains/runtime/flow-debug';
import { RunListElapsed } from './RunListElapsed';

const { Text } = Typography;

export type RunListItem = DebugRunEntry;

export interface RunsSidePanelProps {
  runs: RunListItem[];
  selectedRunId: string | null;
  projectNameById: Map<string, string>;
  onSelectRun: (runId: string) => void;
}

export function RunsSidePanel({
  runs,
  selectedRunId,
  projectNameById,
  onSelectRun,
}: RunsSidePanelProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <div className="run-console-debug-timeline-body" data-testid={TESTIDS.flowDebug.runsPanel}>
      {runs.length === 0 && <Text type="secondary">{t('flowDebug.emptyNoRuns')}</Text>}
      {runs.map((r) => {
        const runActive = isRunActive(String(r.status || ''));
        const runProjectName = r.project_id ? projectNameById.get(r.project_id) : null;
        const selected = r.run_id === selectedRunId;
        return (
          <button
            key={r.run_id}
            type="button"
            data-testid={TESTIDS.flowDebug.runsRow}
            className={`run-console-debug-exec-item${selected ? ' is-active debugger-run-item--selected' : ''}`}
            aria-pressed={selected}
            onClick={() => onSelectRun(r.run_id)}
          >
            <span className="run-console-debug-exec-dot debug-run-status-dot">
              <Badge status={runStatusColor(r.status)} />
            </span>
            <span className="run-console-debug-exec-main">
              <span className="run-console-debug-exec-node">
                #{r.run_id?.slice(-6)}
                {runProjectName ? ` · ${runProjectName}` : ''}
              </span>
              <span className="run-console-debug-exec-meta">
                <RunListElapsed createdAt={r.created_at} active={runActive} />
              </span>
            </span>
          </button>
        );
      })}
    </div>
  );
}
