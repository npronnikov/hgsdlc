import { useEffect, useRef, useState } from 'react';
import { Alert, Form, Select, Spin, Typography } from 'antd';
import type { FormInstance } from 'antd';
import { useTranslation } from 'react-i18next';
import { fetchScheduleGatePreflight, type ScheduleGatePreflightNode } from '../api';
import type { FlowOption, ScheduleRecord } from '../model';

export function ScheduleExternalGateBindings({ form, open, flows, editingSchedule }: {
  form: FormInstance;
  open: boolean;
  flows: FlowOption[];
  editingSchedule: ScheduleRecord | null;
}): JSX.Element | null {
  const { t } = useTranslation();
  const projectId = Form.useWatch('project_id', form) as string | undefined;
  const flowId = Form.useWatch('flow_id', form) as string | undefined;
  const flowName = flows.find(flow => flow.value === flowId)?.canonicalName;
  const [nodes, setNodes] = useState<ScheduleGatePreflightNode[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const sequence = useRef(0);

  useEffect(() => {
    const current = ++sequence.current;
    const controller = new AbortController();
    if (!open || !projectId || !flowName) {
      setNodes([]);
      setError('');
      setLoading(false);
      return () => controller.abort();
    }
    const restored = editingSchedule?.project_id === projectId
      && editingSchedule.flow_canonical_name === flowName
      ? editingSchedule.external_gate_bindings || {} : {};
    form.setFieldValue('external_gate_bindings', restored);
    setNodes([]);
    setLoading(true);
    setError('');
    void fetchScheduleGatePreflight(projectId, flowName, controller.signal).then(result => {
      if (controller.signal.aborted || current !== sequence.current) return;
      const next: Record<string, string> = {};
      for (const node of result) {
        const pinned = restored[node.node_id];
        if (pinned && node.active_adapters.some(adapter => adapter.id === pinned)) {
          next[node.node_id] = pinned;
        } else if (!pinned && node.active_adapters.length === 1) {
          next[node.node_id] = node.active_adapters[0]!.id;
        }
      }
      form.setFieldValue('external_gate_bindings', next);
      setNodes(result);
    }).catch(reason => {
      if (controller.signal.aborted || current !== sequence.current) return;
      setError(reason instanceof Error ? reason.message : String(reason));
    }).finally(() => {
      if (!controller.signal.aborted && current === sequence.current) setLoading(false);
    });
    return () => controller.abort();
  }, [projectId, flowName, open, editingSchedule, form]);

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
  </div>;
}
