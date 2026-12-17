/**
 * RequestsPage — список publication requests с approve/reject/retry.
 * Порт дословный из frontend/src/pages/Requests.jsx.
 *
 * Структура DOM / className / тексты сохранены 1:1. State — в useRequests; здесь только рендер.
 * Route access uses the server publication capability.
 * но мы дублируем проверку canModerate для случая прямого захода — Alert type="warning".
 */

import { Alert, Button, Card, Input, Modal, Select, Space, Table, Tag, Tooltip, Typography } from 'antd';
import { useState } from 'react';
import type { ColumnsType } from 'antd/es/table';
import { useTranslation } from 'react-i18next';
import {
  CheckOutlined,
  CloseOutlined,
  RedoOutlined,
  ReloadOutlined,
  SearchOutlined,
} from '@ant-design/icons';
import { HeaderActionsPortal } from '@app/shell';
import { StatusTag } from '@shared/index';
import { useRequests } from '../hooks/useRequests';
import { STATUS_OPTIONS, type PublicationRequestRow } from '../hooks';

const { Text } = Typography;

function formatTs(value: string): string {
  if (!value) return '—';
  try {
    return new Date(value).toLocaleString();
  } catch {
    return value;
  }
}

export function RequestsPage(): JSX.Element {
  const vm = useRequests();
  const { t } = useTranslation();
  const [recoveryTarget, setRecoveryTarget] = useState<PublicationRequestRow | null>(null);
  const [recoveryUrl, setRecoveryUrl] = useState('');

  if (!vm.canModerate) {
    return (
      <div className="cards-page requests-page">
        <Alert
          type="warning"
          showIcon
          message={t('catalog.accessDenied')}
          description={t('catalog.accessDeniedDesc')}
        />
      </div>
    );
  }

  const columns: ColumnsType<PublicationRequestRow> = [
    {
      title: t('catalog.colRequest'),
      key: 'request',
      render: (_: unknown, row) => (
        <div className="requests-entity-cell">
          <div className="requests-entity-main">{row.canonicalName || `${row.entityId}@${row.version}`}</div>
          <div className="requests-entity-meta">
            <Tag className="requests-type-tag">{String(row.entityType || 'entity').toUpperCase()}</Tag>
            <span className="mono">v{row.version}</span>
            <span className="mono">{t('catalog.byAuthor', { author: row.author || t('common.unknown') })}</span>
          </div>
        </div>
      ),
    },
    {
      title: t('catalog.colPublication'),
      key: 'status',
      width: 180,
      render: (_: unknown, row) => <StatusTag value={row.status || 'draft'} />,
    },
    {
      title: t('catalog.colApprovals'),
      key: 'approvals',
      width: 130,
      render: (_: unknown, row) => (
        <div className="requests-approval-pill">
          <span>{row.approvalCount}</span>
          <span className="requests-divider">/</span>
          <span>{row.requiredApprovals}</span>
        </div>
      ),
    },
    {
      title: t('catalog.colUpdated'),
      dataIndex: 'updatedAt',
      key: 'updated_at',
      width: 190,
      render: (value: string) => <span className="mono">{formatTs(value)}</span>,
    },
    {
      title: t('catalog.colAction'),
      key: 'action',
      width: 220,
      render: (_: unknown, row) => {
        if (row.status === 'pending_approval') {
          return (
            <Space>
              <Button size="small" type="default" danger onClick={() => vm.openRejectDialog(row)} icon={<CloseOutlined />}>{t('common.reject')}</Button>
              <Button size="small" type="default" onClick={() => { void vm.approve(row); }} icon={<CheckOutlined />}>{t('common.approve')}</Button>
            </Space>
          );
        }
        if ((row.status === 'failed' || row.status === 'approved') && row.jobStep !== 'pr_commit_mismatch') {
          const uncertain = row.jobId && (row.jobStep === 'push_branch' || row.jobStep === 'create_pr');
          return (
            <Space direction="vertical">
              <Button size="small" onClick={() => { void vm.retry(row); }} icon={<RedoOutlined />}>
                {t(uncertain ? 'catalog.reconcilePublication' : 'common.retry')}
              </Button>
              {uncertain && <Button size="small" onClick={() => { setRecoveryUrl(''); setRecoveryTarget(row); }}>{t('catalog.attachPublicationPr')}</Button>}
              {uncertain && row.jobStep === 'create_pr' && <Button size="small" onClick={() => {
                Modal.confirm({ title: t('catalog.resumePublicationPr'), content: t('catalog.resumePublicationPrConfirm'),
                  onOk: () => vm.recover(row, null, true) });
              }}>{t('catalog.resumePublicationPr')}</Button>}
            </Space>
          );
        }
        return <Text type="secondary">—</Text>;
      },
    },
  ];

  return (
    <div className="cards-page requests-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls requests-header">
          <Space wrap>
            <Input
              allowClear
              value={vm.searchText}
              onChange={(event) => vm.setSearchText(event.target.value)}
              placeholder={t('catalog.searchRequests')}
              prefix={<SearchOutlined />}
              style={{ width: 280 }}
            />
            <Select
              allowClear
              style={{ width: 220 }}
              value={vm.statusFilter}
              onChange={(value) => vm.setStatusFilter(value || null)}
              options={STATUS_OPTIONS.map((option) => ({
                value: option.value,
                label: t(option.labelKey),
              }))}
              placeholder={t('catalog.filterByStatus')}
              optionLabelProp="label"
              optionFilterProp="label"
            />
            <Button onClick={() => { void vm.reload(); }} loading={vm.loading} icon={<ReloadOutlined />}>{t('common.refresh')}</Button>
          </Space>
        </div>
      </HeaderActionsPortal>

      <div className="requests-summary-grid">
        <Card className="requests-summary-card" hoverable size="small">
          <div className="card-label">{t('catalog.summaryTotal')}</div>
          <div className="requests-summary-value">{vm.stats.total}</div>
        </Card>
        <Card className="requests-summary-card requests-summary-card-pending" hoverable size="small">
          <div className="card-label">{t('catalog.summaryNeedApproval')}</div>
          <div className="requests-summary-value">{vm.stats.pendingApproval}</div>
        </Card>
        <Card className="requests-summary-card requests-summary-card-progress" hoverable size="small">
          <div className="card-label">{t('catalog.summaryPublishing')}</div>
          <div className="requests-summary-value">{vm.stats.publishing}</div>
        </Card>
        <Card className="requests-summary-card requests-summary-card-failed" hoverable size="small">
          <div className="card-label">{t('catalog.summaryFailed')}</div>
          <div className="requests-summary-value">{vm.stats.failed}</div>
        </Card>
        <Card className="requests-summary-card requests-summary-card-success" hoverable size="small">
          <div className="card-label">{t('catalog.summaryPublished')}</div>
          <div className="requests-summary-value">{vm.stats.published}</div>
        </Card>
      </div>

      <Card className="requests-table-card">
        <Table
          rowKey="id"
          loading={vm.loading}
          columns={columns}
          dataSource={vm.rows}
          pagination={{ pageSize: 15, showSizeChanger: false }}
          rowClassName={(row) => `requests-row requests-row-${row.status || 'unknown'}`}
          expandable={{
            expandedRowRender: (row) => {
              const errorText = row.lastError || row.jobError;
              const hasPrData = Boolean(row.prUrl || row.prNumber || row.branchName);
              return (
                <div className="requests-expanded">
                  <div className="requests-expanded-grid">
                    <div className="requests-expanded-item">
                      <span className="requests-expanded-label">{t('catalog.pipelineStatus')}</span>
                      <span>{row.jobStatus ? <StatusTag value={row.jobStatus} /> : <Text type="secondary">{t('catalog.noJob')}</Text>}</span>
                    </div>
                    <div className="requests-expanded-item">
                      <span className="requests-expanded-label">{t('catalog.pipelineStep')}</span>
                      <span className="mono">{row.jobStep || '—'}</span>
                    </div>
                    <div className="requests-expanded-item">
                      <span className="requests-expanded-label">{t('catalog.attempt')}</span>
                      <span className="mono">{row.attemptNo ?? 0}</span>
                    </div>
                    <div className="requests-expanded-item">
                      <span className="requests-expanded-label">{t('catalog.commit')}</span>
                      <span className="mono">{row.commitSha || '—'}</span>
                    </div>
                    {hasPrData && (
                      <div className="requests-expanded-item">
                        <span className="requests-expanded-label">{t('catalog.branch')}</span>
                        <span className="mono" title={row.branchName || ''}>{row.branchName || '—'}</span>
                      </div>
                    )}
                    {hasPrData && (
                      <div className="requests-expanded-item">
                        <span className="requests-expanded-label">{t('catalog.pullRequest')}</span>
                        <span>
                          {row.prUrl ? (
                            <a href={row.prUrl} target="_blank" rel="noreferrer">{t('catalog.prLink', { number: row.prNumber || t('catalog.openState') })}</a>
                          ) : (
                            <Text type="secondary">{t('catalog.noPr')}</Text>
                          )}
                        </span>
                      </div>
                    )}
                    <div className="requests-expanded-item">
                      <span className="requests-expanded-label">{t('catalog.createdAt')}</span>
                      <span className="mono">{formatTs(row.createdAt)}</span>
                    </div>
                    <div className="requests-expanded-item">
                      <span className="requests-expanded-label">{t('catalog.updatedAt')}</span>
                      <span className="mono">{formatTs(row.updatedAt)}</span>
                    </div>
                  </div>

                  {errorText && (
                    <div className="requests-expanded-error">
                      <span className="requests-expanded-label">{t('catalog.lastError')}</span>
                      <Tooltip title={errorText}>
                        <div className="requests-error-text">{String(errorText)}</div>
                      </Tooltip>
                    </div>
                  )}
                </div>
              );
            },
          }}
        />
      </Card>
      <Modal open={recoveryTarget !== null} title={t('catalog.attachPublicationPr')}
        okButtonProps={{ disabled: !recoveryUrl.trim() }} onCancel={() => setRecoveryTarget(null)}
        onOk={async () => {
          if (recoveryTarget) await vm.recover(recoveryTarget, recoveryUrl.trim(), false);
          setRecoveryTarget(null);
        }}>
        <Input aria-label={t('catalog.attachPublicationPr')} placeholder="https://…" value={recoveryUrl}
          onChange={(event) => setRecoveryUrl(event.target.value)} />
      </Modal>
      <Modal
        title={t('catalog.rejectTitle')}
        open={vm.rejectModalOpen}
        onCancel={vm.closeRejectDialog}
        onOk={() => { void vm.confirmReject(); }}
        okText={t('common.reject')}
        cancelText={t('common.cancel')}
        okButtonProps={{ danger: true, disabled: !vm.rejectTarget }}
      >
        <div className="requests-expanded-reason">
          <span className="requests-expanded-label">{t('catalog.reason')}</span>
          <Input.TextArea
            autoFocus
            rows={4}
            placeholder={t('catalog.rejectReasonPlaceholder')}
            value={vm.rejectReason}
            onChange={(event) => vm.setRejectReason(event.target.value)}
          />
        </div>
      </Modal>
    </div>
  );
}
