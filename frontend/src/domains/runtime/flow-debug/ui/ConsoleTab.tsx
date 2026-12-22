/**
 * ConsoleTab — вкладка "Code" центральной колонки композитора FlowDebugger. Порт
 * строк 1282-1290 v1 (рендер RunCodeEditor для centerTab === 'code').
 *
 * В v1 timeline жил отдельной панелью в правой колонке, всегда видимой рядом
 * с центральной. В новой таб-архитектуре (см. инструкцию Шага G.ч.2) Console
 * объединяет RunCodeEditor + executions + ExecutionTimeline — это и есть
 * "console"-контекст. DOM/className внутри центральной карточки 1:1 с v1.
 *
 * Не владеет state: все props — из композитора.
 */

import { RunCodeEditor } from '@domains/runtime/run-detail';

import type { PolledRunLike as RunLike } from '@domains/runtime/run-detail';

export interface ConsoleTabProps {
  selectedRunId: string | null;
  run: RunLike | null;
}

export function ConsoleTab({ selectedRunId, run }: ConsoleTabProps): JSX.Element {
  if (!selectedRunId) {
    return <></>;
  }
  return (
    <div style={{ height: '100%', display: 'flex', flexDirection: 'column', overflow: 'hidden' }}>
      <RunCodeEditor
        runId={selectedRunId}
        runStatus={run?.status ?? null}
        gateId={run?.current_gate?.gate_id}
        takeoverMode={
          (run?.current_gate?.payload?.takeover_mode as string | undefined) ?? null
        }
      />
    </div>
  );
}
