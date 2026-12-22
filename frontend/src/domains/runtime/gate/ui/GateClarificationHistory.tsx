import { useState } from 'react';
import { Alert, Collapse, Spin, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { StatusTag } from '@shared/index';
import { useGateClarificationHistory } from '../hooks/useGateClarificationHistory';
import { GateClarificationPanel } from './GateClarificationPanel';

interface GateClarificationHistoryProps {
  runId: string;
  executionId: string;
  revision?: unknown;
  active?: boolean;
  onAnswered?: () => void;
}

export function GateClarificationHistory(props: GateClarificationHistoryProps): JSX.Element {
  return <ClarificationHistory key={JSON.stringify([props.runId, props.executionId])} {...props} />;
}

function ClarificationHistory({ runId, executionId, revision, active = true, onAnswered }: GateClarificationHistoryProps): JSX.Element {
  const { t } = useTranslation();
  const { gates, error } = useGateClarificationHistory(runId, executionId, revision, active);
  const [selected, setSelected] = useState<string>();

  if (error) return <Alert type="error" showIcon message={t('clarification.loadFailed')} description={error.message} />;
  if (!gates) return <Spin />;
  if (gates.length === 0) return <Typography.Text type="secondary">{t('clarification.noHistory')}</Typography.Text>;

  return (
    <Collapse
      accordion
      onChange={(keys) => setSelected(keys[0])}
      items={gates.map((gate, index) => ({
        key: gate.gate_id,
        label: t('clarification.historyItem', {
          number: gates.length - index,
          date: gate.opened_at ? new Date(gate.opened_at).toLocaleString() : '',
        }),
        extra: <StatusTag value={gate.status} />,
        children: <GateClarificationPanel gateId={gate.gate_id} runId={runId} active={active && selected === gate.gate_id}
          onAnswered={onAnswered} />,
      }))}
    />
  );
}
