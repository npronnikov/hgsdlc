import { useEffect, useRef, useState } from 'react';
import { Alert, Form, Select, Spin, Typography } from 'antd';
import type { FormInstance } from 'antd';
import { fetchScheduleGatePreflight, type ScheduleGatePreflightNode } from '../api';
import type { FlowOption, ScheduleRecord } from '../model';

export function ScheduleExternalGateBindings({ form, open, flows, editingSchedule }: {
  form: FormInstance;
  open: boolean;
  flows: FlowOption[];
  editingSchedule: ScheduleRecord | null;
}): JSX.Element | null {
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
        } else if (node.active_adapters.length === 1) {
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
  if (loading) return <Spin size="small" aria-label="Loading external gates" />;
  if (error) return <Alert type="error" showIcon message={error} />;
  if (nodes.length === 0) return null;
  return <div data-testid="schedule-external-gate-bindings">
    <Typography.Title level={5}>External Gates</Typography.Title>
    {nodes.map(node => node.status === 'missing'
      ? <Alert key={node.node_id} type="error" showIcon
          message={`${node.node_id}: no ACTIVE ${node.adapter_type} adapter in this project`} />
      : <Form.Item key={node.node_id} name={['external_gate_bindings', node.node_id]}
          label={`${node.node_id} · ${node.adapter_type}`}
          rules={[{ required: true, message: 'Choose an adapter' }]}
          extra={node.status === 'ok' ? 'The only ACTIVE adapter is pinned to this schedule.' : undefined}>
          <Select disabled={node.status === 'ok'}
            options={node.active_adapters.map(adapter => ({ value: adapter.id, label: adapter.display_name }))}
            placeholder="Choose an adapter" />
        </Form.Item>)}
  </div>;
}
