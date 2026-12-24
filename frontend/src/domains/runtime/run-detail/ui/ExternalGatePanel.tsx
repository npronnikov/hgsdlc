/**
 * ExternalGatePanel — живой статус внешнего гейта в run detail: состояние попытки,
 * deadline, ссылка на внешнюю систему и журнал HTTP-обменов.
 */

import { CopyOutput } from './CopyOutput';
import { useCallback, useLayoutEffect, useState } from 'react';
import { CopyOutlined } from '@ant-design/icons';
import { App, Button, Descriptions, Modal, Space, Table, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';

import { apiRequest } from '@shared/index';
import { formatDateTimeRu } from '@shared/lib/format';
import { TESTIDS } from '@shared/testids/testids';
import { useRunSectionRefresh } from '@shared/lib/useRunSectionRefresh';

export interface StepSummaryFailure {
  class_name?: string;
  test_name?: string;
  message?: string;
}

export interface StepSummary {
  step_id?: string;
  status?: string;
  route?: string;
  actions?: string[];
  reason?: {
    code?: string;
    message?: string;
    resolution_source?: string;
    jenkins_result?: string;
    build_number?: number;
    build_url?: string;
    report_url?: string;
    tests?: {
      passed?: number;
      failed?: number;
      skipped?: number;
      failures?: StepSummaryFailure[];
      failures_truncated?: boolean;
    };
    console_excerpt?: string;
    console_truncated?: boolean;
    deadline_at?: string;
    poll_count?: number;
    [key: string]: unknown;
  };
}

interface ExternalGateExecutionView {
  id: string;
  node_id: string;
  adapter_id: string;
  adapter_display_name?: string;
  provider_type: string;
  completion_mode: string;
  status: string;
  deadline_at: string;
  external_phase: string | null;
  external_locator: string | null;
  poll_count: number;
  route: string | null;
  error_code: string | null;
  step_summary?: StepSummary | null;
}

interface ExternalGateExchangeView {
  id: string;
  sequence_no: number;
  direction: string;
  exchange_type: string;
  duplicate_count: number;
  request_method: string;
  request_url: string;
  request_body: string | null;
  response_code: number | null;
  response_body: string | null;
  observation: string | null;
  error_code: string | null;
  duration_ms: number | null;
  created_at: string;
}

interface ExternalGatePanelProps {
  runId: string | null | undefined;
  nodeExecutionId: string;
  active: boolean;
  visible?: boolean;
  canOperate?: boolean;
  copyLog?: boolean;
  onReadError?: (error: unknown) => void;
}

function formatExchangeBody(body: string): string {
  try {
    return JSON.stringify(JSON.parse(body), null, 2);
  } catch {
    return body;
  }
}

export function ExternalGatePanel({ runId, nodeExecutionId, active, visible = true, canOperate, copyLog = false, onReadError }: ExternalGatePanelProps): JSX.Element | null {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const [execution, setExecution] = useState<ExternalGateExecutionView | null>(null);
  const [exchanges, setExchanges] = useState<ExternalGateExchangeView[]>([]);
  const [retrying, setRetrying] = useState(false);
  const [selectedBody, setSelectedBody] = useState<{ kind: 'request' | 'response'; body: string } | null>(null);

  const clearRead = useCallback(() => {
    setExecution(null);
    setExchanges([]);
    setSelectedBody(null);
  }, []);
  useLayoutEffect(clearRead, [runId, nodeExecutionId, visible, clearRead]);

  const reload = useRunSectionRefresh(async (signal): Promise<void> => {
    if (!runId || !nodeExecutionId) return;
    let current: ExternalGateExecutionView | null;
    try {
      const data = await apiRequest<ExternalGateExecutionView[]>(
        `/runs/${runId}/external-gates?nodeExecutionId=${encodeURIComponent(nodeExecutionId)}`,
        { signal },
      );
      if (signal.aborted) return;
      current = Array.isArray(data) ? data[0] ?? null : null;
    } catch (error) {
      if (!signal.aborted) {
        clearRead();
        onReadError?.(error);
        throw error;
      }
      return;
    }
    setExecution(current);
    if (!current) {
      setExchanges([]);
      setSelectedBody(null);
      return;
    }
    try {
      const journal = await apiRequest<ExternalGateExchangeView[]>(
        `/external-gates/executions/${current.id}/exchanges`, { signal },
      );
      if (!signal.aborted) setExchanges(Array.isArray(journal) ? journal : []);
    } catch (error) {
      if (!signal.aborted) {
        setExchanges([]);
        setSelectedBody(null);
        onReadError?.(error);
        if ([401, 403].includes((error as { status?: number }).status ?? 0)) clearRead();
        throw error;
      }
    }
  }, {
    runId, section: 'externalGate', resourceKey: JSON.stringify([nodeExecutionId, active]),
    intervalMs: 10000, enabled: visible && Boolean(runId && nodeExecutionId), repeat: active, onInvalidate: clearRead,
  });

  const retryDispatch = useCallback(async (executionId: string): Promise<void> => {
    setRetrying(true);
    try {
      await apiRequest(`/external-gates/executions/${executionId}/retry-dispatch`, { method: 'POST' });
      message.success(t('runDetail.externalGateRetried'));
      await reload();
    } catch (error) {
      message.error(error instanceof Error ? error.message : String(error));
    } finally {
      setRetrying(false);
    }
  }, [message, reload, t]);

  const copyBody = useCallback(async (body: string): Promise<void> => {
    try {
      await navigator.clipboard.writeText(body);
      message.success(t('common.copied'));
    } catch {
      message.error(t('runDetail.externalGateBodyCopyFailed'));
    }
  }, [message, t]);

  if (!execution) {
    return null;
  }

  const { Text } = Typography;
  const tests = execution.step_summary?.reason?.tests;
  return (
    <div data-testid={TESTIDS.runDetail.externalGatePanel}>
      {canOperate && execution.status === 'delivery_unknown' && (
        <div style={{ marginBottom: 8 }}>
          <Button
            size="small"
            loading={retrying}
            onClick={() => void retryDispatch(execution.id)}
            data-testid={TESTIDS.runDetail.externalGateRetry}
          >
            {t('runDetail.externalGateRetry')}
          </Button>
        </div>
      )}
      <Descriptions
        size="small"
        column={1}
        bordered
        items={[
          { key: 'status', label: t('runDetail.externalGateStatus'), children: <Tag>{execution.status}</Tag> },
          { key: 'adapter', label: t('runDetail.externalGateAdapter'), children: execution.adapter_display_name || execution.adapter_id },
          { key: 'mode', label: t('runDetail.externalGateMode'), children: execution.completion_mode },
          {
            key: 'deadline',
            label: t('runDetail.externalGateDeadline'),
            children: new Date(execution.deadline_at).toLocaleString(),
          },
          ...(execution.external_locator
            ? [{
                key: 'locator',
                label: t('runDetail.externalGateLocator'),
                children: (
                  <a href={execution.external_locator} target="_blank" rel="noreferrer">
                    {execution.external_locator}
                  </a>
                ),
              }]
            : []),
          { key: 'polls', label: t('runDetail.externalGatePollCount'), children: execution.poll_count },
          ...(tests
            ? [{
                key: 'tests',
                label: t('runDetail.externalGateSummaryTests'),
                children: (
                  <Space size={4}>
                    <Tag color="success">{t('runDetail.externalGateSummaryPassed', { count: tests.passed ?? 0 })}</Tag>
                    <Tag color="error">{t('runDetail.externalGateSummaryFailed', { count: tests.failed ?? 0 })}</Tag>
                    <Tag>{t('runDetail.externalGateSummarySkipped', { count: tests.skipped ?? 0 })}</Tag>
                  </Space>
                ),
              }]
            : []),
          ...(execution.route
            ? [{ key: 'route', label: t('runDetail.externalGateRoute'), children: <Tag color="blue">{execution.route}</Tag> }]
            : []),
          ...(execution.error_code
            ? [{ key: 'error', label: t('runDetail.externalGateError'), children: <Text type="danger">{execution.error_code}</Text> }]
            : []),
        ]}
      />
      {copyLog && <CopyOutput disabled={!exchanges.length} text={async () => JSON.stringify(exchanges, null, 2)} label={t('simpleRun.copyExternal')} />}
      <Table
        size="small"
        style={{ marginTop: 12 }}
        rowKey="id"
        pagination={false}
        dataSource={exchanges}
        columns={[
          { title: '#', dataIndex: 'sequence_no', width: 44 },
          { title: t('runDetail.externalGateColDir'), dataIndex: 'direction', width: 90 },
          {
            title: t('runDetail.externalGateColType'),
            dataIndex: 'exchange_type',
            render: (value: string) => (
              <span title={value.length > 9 ? value : undefined}>
                {value.length > 9 ? `${value.slice(0, 9)}...` : value}
              </span>
            ),
          },
          {
            title: t('runDetail.externalGateColRecordedAt'),
            dataIndex: 'created_at',
            width: 170,
            render: (value: string) => <span className="mono">{formatDateTimeRu(value)}</span>,
          },
          {
            title: t('runDetail.externalGateColCode'),
            dataIndex: 'response_code',
            width: 70,
            render: (code: number | null) => (code == null ? '—' : code),
          },
          {
            title: t('runDetail.externalGateColObservation'),
            dataIndex: 'observation',
            render: (observation: string | null) => (observation ? <Tag>{observation}</Tag> : '—'),
          },
          {
            title: 'URL',
            dataIndex: 'request_url',
            ellipsis: true,
            render: (url: string) => <Text className="mono" style={{ fontSize: 11 }}>{url}</Text>,
          },
          {
            title: t('runDetail.externalGateColBodies'),
            key: 'bodies',
            render: (_, exchange: ExternalGateExchangeView) => exchange.request_body || exchange.response_body
              ? <Space size={4}>
                  {exchange.request_body && (
                    <Button type="link" size="small" onClick={() => setSelectedBody({ kind: 'request', body: exchange.request_body ?? '' })}>
                      {t('runDetail.externalGateShowRequest')}
                    </Button>
                  )}
                  {exchange.response_body && (
                    <Button type="link" size="small" onClick={() => setSelectedBody({ kind: 'response', body: exchange.response_body ?? '' })}>
                      {t('runDetail.externalGateShowResponse')}
                    </Button>
                  )}
                </Space>
              : '—',
          },
        ]}
      />
      <Modal
        destroyOnHidden
        open={selectedBody !== null}
        style={{ top: 24 }}
        title={t(selectedBody?.kind === 'request' ? 'runDetail.externalGateRequestBody' : 'runDetail.externalGateResponseBody')}
        onCancel={() => setSelectedBody(null)}
        footer={<Button onClick={() => setSelectedBody(null)}>{t('common.close')}</Button>}
      >
        <div className="external-gate-body-viewer">
          <pre className="code-block" style={{ margin: 0, width: '100%', boxSizing: 'border-box', maxHeight: 'min(480px, 50vh)', overflow: 'auto' }}>
            {selectedBody ? formatExchangeBody(selectedBody.body) : null}
          </pre>
          <Button
            aria-label={t(selectedBody?.kind === 'request' ? 'runDetail.externalGateCopyRequestBody' : 'runDetail.externalGateCopyResponseBody')}
            className="external-gate-body-copy"
            icon={<CopyOutlined />}
            onClick={() => void copyBody(selectedBody?.body ?? '')}
            size="small"
            title={t(selectedBody?.kind === 'request' ? 'runDetail.externalGateCopyRequestBody' : 'runDetail.externalGateCopyResponseBody')}
            type="text"
          />
        </div>
      </Modal>
    </div>
  );
}
