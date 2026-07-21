/**
 * Перенос frontend/src/pages/HumanGate.jsx (17 строк) — тонкая обёртка (фасад) вокруг
 * GatePanel из @domains/runtime/gate. Читает runId/gateId из query-string, при
 * onResolved возвращает на /run-console.
 *
 * Контракт 1:1 с v1: в v1 это был HumanGatePanel из components/run/HumanGatePanel.jsx,
 * который в frontend2 превратился в GatePanel (витрина @domains/runtime/gate).
 * Data-testid страницы как отдельного контейнера в v1 не было (тесты используют
 * gate-* testid'ы из самого GatePanel) — здесь их тоже нет (R9 1:1).
 */

import { useNavigate, useSearchParams } from 'react-router-dom';
import { GatePanel } from '@domains/runtime/gate';

export function HumanGatePage(): JSX.Element {
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const runId = searchParams.get('runId');
  const gateId = searchParams.get('gateId');

  return (
    <GatePanel
      runId={runId}
      gateId={gateId}
      onResolved={() => navigate(`/run-console?runId=${runId}`)}
    />
  );
}

export default HumanGatePage;
