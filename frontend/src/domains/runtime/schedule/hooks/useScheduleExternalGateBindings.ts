import { useEffect, useRef, useState } from 'react';
import { Form, type FormInstance } from 'antd';
import { fetchScheduleGatePreflight, type ScheduleGatePreflightNode } from '../api';
import type { FlowOption, ScheduleRecord } from '../model';

export function useScheduleExternalGateBindings({ form, open, flows, editingSchedule }: {
  form: FormInstance;
  open: boolean;
  flows: FlowOption[];
  editingSchedule: ScheduleRecord | null;
}) {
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

  return { projectId, flowName, nodes, loading, error };
}
