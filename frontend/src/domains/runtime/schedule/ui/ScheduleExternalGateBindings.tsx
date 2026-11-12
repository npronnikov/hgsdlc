import { Alert, Form, Select, Spin, Typography } from 'antd';
import type { FormInstance } from 'antd';
import { useTranslation } from 'react-i18next';
import type { FlowOption, ScheduleRecord } from '../model';
import { useScheduleExternalGateBindings } from '../hooks/useScheduleExternalGateBindings';
import { ExternalGateEnvironmentFields } from '@shared/ui/ExternalGateEnvironmentFields';
import type { EnvField } from '@shared/lib/envVariables';

export function ScheduleExternalGateBindings({ form, open, flows, editingSchedule, existingEnvKeys, envFields }: {
  form: FormInstance;
  open: boolean;
  flows: FlowOption[];
  editingSchedule: ScheduleRecord | null;
  existingEnvKeys?: string[];
  envFields?: EnvField[];
}): JSX.Element | null {
  const { t } = useTranslation();
  const { projectId, flowName, nodes, loading, error } = useScheduleExternalGateBindings({
    form, open, flows, editingSchedule,
  });

  if (!open || !projectId || !flowName) return null;
  if (loading) return <Spin size="small" aria-label={t('schedule.externalGatesLoading')} />;
  if (error) return <Alert type="error" showIcon message={error} />;
  if (nodes.length === 0) return null;
  return <div data-testid="schedule-external-gate-bindings">
    <Typography.Title level={5}>{t('schedule.externalGatesTitle')}</Typography.Title>
    {nodes.map(node => {
      const pinned = editingSchedule?.project_id === projectId
        && editingSchedule.flow_canonical_name === flowName
        ? editingSchedule.external_gate_bindings?.[node.node_id] : undefined;
      const stalePinned = pinned && !node.active_adapters.some(adapter => adapter.id === pinned);
      return node.status === 'missing'
      ? <Alert key={node.node_id} type="error" showIcon
          message={t('schedule.externalGatesMissing', { nodeId: node.node_id, adapterType: node.adapter_type })} />
      : <Form.Item key={node.node_id} name={['external_gate_bindings', node.node_id]}
          label={`${node.node_id} · ${node.adapter_type}`}
          rules={[{ required: true, message: t('schedule.externalGatesChoose') }]}
          extra={stalePinned
            ? <Alert type="warning" showIcon message={t('schedule.externalGatesStalePinned', { adapterId: pinned })} />
            : node.status === 'ok' ? t('schedule.externalGatesSolePinned') : undefined}>
          <Select disabled={node.status === 'ok' && !stalePinned}
            options={node.active_adapters.map(adapter => ({ value: adapter.id, label: adapter.display_name }))}
            placeholder={t('schedule.externalGatesChoose')} />
        </Form.Item>;
    })}
    <ExternalGateEnvironmentFields nodes={nodes} existingKeys={existingEnvKeys} envFields={envFields} />
  </div>;
}
