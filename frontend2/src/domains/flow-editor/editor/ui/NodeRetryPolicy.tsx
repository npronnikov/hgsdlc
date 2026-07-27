/**
 * NodeRetryPolicy — state-less секция NodeEditPanel: AI auto-retry policy
 * (attempts + on_errors multi-select).
 *
 * Все данные/хендлеры из `editor`. Никаких hooks.
 * Из NodeEditPanel.jsx (lines 621-686).
 */

import { InputNumber, Select, Typography } from 'antd';

import type { UseFlowEditorResult } from '../hooks/useFlowEditor';

const { Title, Text } = Typography;

const AI_RETRY_ERROR_OPTIONS = [
  { value: 'AGENT_EXECUTION_FAILED', label: 'Agent execution failed' },
  { value: 'AGENT_SESSION_RESUME_FAILED', label: 'Agent session resume failed' },
  { value: 'ACP_REQUEST_FAILED', label: 'ACP request failed' },
  { value: 'NODE_VALIDATION_FAILED', label: 'Node output validation failed' },
];
const retryErrorLabelByCode = new Map(AI_RETRY_ERROR_OPTIONS.map((option) => [option.value, option.label]));

export interface NodeRetryPolicyProps {
  editor: UseFlowEditorResult;
}

export function NodeRetryPolicy({ editor }: NodeRetryPolicyProps): JSX.Element | null {
  const { selectedNode, selectedNodeKind, isReadOnly, updateSelectedNode } = editor;

  if (selectedNodeKind !== 'ai') {
    return null;
  }

  const data = (selectedNode?.data ?? {}) as Record<string, unknown>;
  const retryPolicy = (data.retryPolicy ?? null) as { attempts?: number; onErrors?: string[] } | null;

  const retryErrorOptions = (() => {
    const selected = Array.isArray(retryPolicy?.onErrors) ? retryPolicy!.onErrors : [];
    const base = [...AI_RETRY_ERROR_OPTIONS];
    const known = new Set(base.map((item) => item.value));
    selected.forEach((code) => {
      const normalized = String(code || '').trim();
      if (!normalized || known.has(normalized)) {
        return;
      }
      base.push({
        value: normalized,
        label: 'Unknown error',
      });
      known.add(normalized);
    });
    return base;
  })();

  return (
    <div className="flow-section">
      <Title level={5}>Retry policy</Title>
      <Text className="muted">Auto-retry on selected errors</Text>
      <div className="field-control" style={{ marginTop: 8 }}>
        <Text className="muted mono">attempts</Text>
        <InputNumber
          min={1}
          precision={0}
          value={retryPolicy?.attempts ?? null}
          disabled={isReadOnly}
          placeholder="2"
          style={{ width: '100%' }}
          onChange={(value) => {
            if (value === null || value === undefined || Number.isNaN(value)) {
              updateSelectedNode({ retryPolicy: null });
              return;
            }
            const current = retryPolicy || { onErrors: [] };
            updateSelectedNode({
              retryPolicy: {
                ...current,
                attempts: Number.parseInt(String(value), 10),
                onErrors: Array.isArray(current.onErrors) ? current.onErrors : [],
              },
            });
          }}
        />
      </div>
      <div className="field-control" style={{ marginTop: 8 }}>
        <Text className="muted mono">on_errors</Text>
        <Select
          mode="multiple"
          value={retryPolicy?.onErrors || []}
          options={retryErrorOptions}
          optionFilterProp="label"
          optionLabelProp="label"
          disabled={isReadOnly}
          placeholder="Select errors"
          onChange={(value: string[]) => {
            const normalized = (value || [])
              .map((item) => String(item || '').trim())
              .filter((item) => item.length > 0);
            const current = retryPolicy || {};
            if (normalized.length === 0 && !current.attempts) {
              updateSelectedNode({ retryPolicy: null });
              return;
            }
            updateSelectedNode({
              retryPolicy: {
                attempts: Number.parseInt(String(current.attempts), 10) || 1,
                onErrors: normalized,
              },
            });
          }}
        />
        {(retryPolicy?.onErrors || []).length > 0 && (
          <Text type="secondary" style={{ display: 'block', marginTop: 6 }}>
            {`Selected: ${(retryPolicy!.onErrors || [])
              .map((code) => retryErrorLabelByCode.get(code) || 'Unknown error')
              .join('; ')}`}
          </Text>
        )}
      </div>
    </div>
  );
}
