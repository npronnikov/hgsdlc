/**
 * Перенос frontend/src/pages/HumanGate.jsx (17 строк) — тонкая обёртка (фасад) вокруг
 * GatePanel из @domains/runtime/gate. Читает runId/gateId из query-string и
 * возвращает на разрешённый экран запуска или очередь гейтов после решения.
 *
 * Контракт 1:1 с v1: в v1 это был HumanGatePanel из components/run/HumanGatePanel.jsx,
 * который в frontend превратился в GatePanel (витрина @domains/runtime/gate).
 * Data-testid страницы как отдельного контейнера в v1 не было (тесты используют
 * gate-* testid'ы из самого GatePanel) — здесь их тоже нет (R9 1:1).
 */

import { Alert } from 'antd';
import { useTranslation } from 'react-i18next';
import { useMatch, useNavigate, useSearchParams } from 'react-router-dom';
import { GateClarificationPanel, GatePanel } from '@domains/runtime/gate';
import { useAuth } from '@shared/index';
import { getGateReturnDestination } from '@shared/lib/runRoutes';

export function HumanGatePage(): JSX.Element {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { user } = useAuth();
  const clarificationRoute = useMatch('/gate-clarification');
  const [searchParams] = useSearchParams();
  const runId = searchParams.get('runId');
  const gateId = searchParams.get('gateId');
  const returnDestination = getGateReturnDestination(user, runId, searchParams.get('returnTo'));

  if (clarificationRoute) {
    return (
      <div className="cards-page">
        {gateId ? <GateClarificationPanel runId={runId} gateId={gateId} />
          : <Alert type="warning" showIcon message={t('gate.gateNotFound')} />}
      </div>
    );
  }

  return (
    <GatePanel
      runId={runId}
      gateId={gateId}
      returnAfterApplied={returnDestination.pathname === '/product-pipeline' || returnDestination.pathname === '/gates-inbox'}
      onResolved={() => navigate(returnDestination.path)}
    />
  );
}

export default HumanGatePage;
