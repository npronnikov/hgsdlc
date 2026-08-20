/**
 * NodeRetryPolicy — state-less секция NodeEditPanel: AI auto-retry policy
 * (attempts + on_errors multi-select).
 *
 * Все данные/хендлеры из `editor`. Никаких hooks.
 * Из NodeEditPanel.jsx (lines 621-686).
 */

import { InputNumber, Select, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { formatRetryableErrorCodeLabel } from '@shared/lib/retryableNodeErrorCodes';

import type { UseFlowEditorResult } from '../hooks/useFlowEditor';

const { Title, Text } = Typography;

export interface RetryErrorOption {
  value: string;
  label: string;
}

export function buildRetryErrorOptions(
  retryableNodeErrorCodes: unknown,
  selectedErrorCodes: unknown,
  unknownLabel = 'Unknown error',
): RetryErrorOption[] {
  const options: RetryErrorOption[] = [];
  const known = new Set<string>();
  const append = (code: unknown, label: string): void => {
    const normalized = String(code || '').trim();
    if (!normalized || known.has(normalized)) {
      return;
    }
    options.push({ value: normalized, label });
    known.add(normalized);
  };

  if (Array.isArray(retryableNodeErrorCodes)) {
    retryableNodeErrorCodes.forEach((code) => {
      const normalized = String(code || '').trim();
      append(normalized, formatRetryableErrorCodeLabel(normalized));
    });
  }
  if (Array.isArray(selectedErrorCodes)) {
    selectedErrorCodes.forEach((code) => append(code, unknownLabel));
  }
  return options;
}

export interface NodeRetryPolicyProps {
  editor: UseFlowEditorResult;
}

export function NodeRetryPolicy({ editor }: NodeRetryPolicyProps): JSX.Element | null {
  const { t } = useTranslation();
  const { selectedNode, selectedNodeKind, isReadOnly, retryableNodeErrorCodes, updateSelectedNode } = editor;

  if (selectedNodeKind !== 'ai') {
    return null;
  }

  const data = (selectedNode?.data ?? {}) as Record<string, unknown>;
  const retryPolicy = (data.retryPolicy ?? null) as { attempts?: number; onErrors?: string[] } | null;

  const selectedRetryErrors = Array.isArray(retryPolicy?.onErrors) ? retryPolicy!.onErrors : [];
  const retryErrorOptions = buildRetryErrorOptions(retryableNodeErrorCodes, selectedRetryErrors, t('flowEditor.unknownError'));
  const retryErrorLabelByCode = new Map(retryErrorOptions.map((option) => [option.value, option.label]));

  return (
    <div className="flow-section">
      <Title level={5}>{t('flowEditor.titleRetryPolicy')}</Title>
      <Text className="muted">{t('flowEditor.labelAutoRetry')}</Text>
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
          placeholder={t('flowEditor.phSelectErrors')}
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
            {t('flowEditor.selectedErrors', {
              list: (retryPolicy!.onErrors || [])
                .map((code) => retryErrorLabelByCode.get(code) || t('flowEditor.unknownError'))
                .join('; '),
            })}
          </Text>
        )}
      </div>
    </div>
  );
}
